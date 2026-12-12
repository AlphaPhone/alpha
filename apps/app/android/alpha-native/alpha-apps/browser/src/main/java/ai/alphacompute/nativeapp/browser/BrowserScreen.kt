package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.graphics.Bitmap
import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.net.URI

internal val BROWSER_ASK_ALPHA_DOCK_CLEARANCE = 104.dp

private data class BrowserOgPalette(
    val isDark: Boolean,
    val background: Color,
    val foreground: Color,
    val secondary: Color,
    val popover: Color,
    val mutedForeground: Color,
    val border: Color,
    val alpha: Color,
    val alphaForeground: Color,
    val destructive: Color,
)

@Composable
private fun rememberBrowserOgPalette(): BrowserOgPalette {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    return remember(isDark) {
        if (isDark) {
            BrowserOgPalette(
                isDark = true,
                background = Color(0xFF000000),
                foreground = Color(0xFFFFFFFF),
                secondary = Color(0xFF1A1A1A),
                popover = Color(0xFF141414),
                mutedForeground = Color(0xFF9A9A9A),
                border = Color(0xFF262626),
                alpha = Color(0xFF0000FF),
                alphaForeground = Color(0xFFFFFFFF),
                destructive = Color(0xFFFF6B60),
            )
        } else {
            BrowserOgPalette(
                isDark = false,
                background = Color(0xFFFFFFFF),
                foreground = Color(0xFF000000),
                secondary = Color(0xFFF3F3F3),
                popover = Color(0xFFFFFFFF),
                mutedForeground = Color(0xFF666666),
                border = Color(0xFFE6E6E6),
                alpha = Color(0xFF0000FF),
                alphaForeground = Color(0xFFFFFFFF),
                destructive = Color(0xFFC5221F),
            )
        }
    }
}

private data class AddressParts(
    val host: String,
    val path: String,
)

private fun splitAddressParts(url: String): AddressParts {
    if (url.isBlank()) return AddressParts("", "")
    val parsed = runCatching { URI(url) }.getOrNull()
    val host = parsed?.host?.removePrefix("www.")?.takeIf { it.isNotBlank() }
        ?: BrowserUrlEngine.displayHost(url)
    if (host.isBlank()) return AddressParts(url, "")
    val rawPath = parsed?.rawPath.orEmpty()
    val rawQuery = parsed?.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
    val suffix = when {
        rawPath.isEmpty() && rawQuery.isEmpty() -> "/"
        else -> "$rawPath$rawQuery"
    }
    return AddressParts(host = host, path = suffix)
}

@Composable
fun BrowserScreen(
    uiState: BrowserUiState,
    webViewPool: BrowserWebViewPool,
    thumbnails: Map<String, Bitmap> = emptyMap(),
    faviconsByHost: Map<String, Bitmap> = emptyMap(),
    onEnsureFavicon: (String) -> Unit = {},
    onOmniboxChange: (String) -> Unit,
    onOmniboxFocusChange: (Boolean) -> Unit,
    onSubmitOmnibox: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onToggleBookmark: () -> Unit,
    onAskAlphaPage: (BrowserTab?) -> Unit,
    onSharePage: (BrowserTab?) -> Unit,
    onOpenPasswords: () -> Unit,
    onOpenDownloads: () -> Unit,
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
    onRetryLibrary: (BrowserUiState) -> Unit,
    onLibraryDrawn: (BrowserUiState) -> Unit,
    onReplaceBookmarks: (BrowserUiState) -> Unit,
    onLibrarySearchChange: (String) -> Unit,
    onToggleDesktopMode: () -> Unit,
    onSetSearchEngine: (BrowserSearchEngine) -> Unit,
    onOpenFindInPage: () -> Unit,
    onUpdateFindQuery: (String) -> Unit,
    onFindNext: (Boolean) -> Unit,
    onCloseFindInPage: () -> Unit,
    onDismissBanner: () -> Unit,
    onCoverChanged: (Any, Boolean) -> Unit,
) {
    val palette = rememberBrowserOgPalette()
    val activeTab = uiState.activeTab
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > WindowInsets.navigationBars.getBottom(density)
    val dockClearance = if (imeVisible) 0.dp else BROWSER_ASK_ALPHA_DOCK_CLEARANCE

    if (uiState.activeSheet == BrowserSheet.TABS) {
        val coverToken = remember { Any() }
        DisposableEffect(coverToken) {
            onCoverChanged(coverToken, true)
            onDispose { onCoverChanged(coverToken, false) }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding(),
        ) {
            if (uiState.isEditingOmnibox) {
                BrowserAddressEditBar(
                    palette = palette,
                    value = uiState.omniboxText,
                    onValueChange = onOmniboxChange,
                    onSubmit = onSubmitOmnibox,
                    onCancel = { onOmniboxFocusChange(false) },
                )
            } else {
                BrowserTopBar(
                    palette = palette,
                    activeTab = activeTab,
                    tabCount = uiState.tabs.size,
                    onEditAddress = { onOmniboxFocusChange(true) },
                    onStopLoading = if (activeTab?.isLoading == true) onReloadOrStop else null,
                    onBack = onBack,
                    onForward = onForward,
                    onOpenTabs = { onOpenSheet(BrowserSheet.TABS) },
                    onToggleMenu = {
                        if (uiState.activeSheet == BrowserSheet.MENU) {
                            onDismissSheet()
                        } else {
                            onOpenSheet(BrowserSheet.MENU)
                        }
                    },
                )
            }

            if (activeTab?.isLoading == true && activeTab.progress in 1..99) {
                LinearProgressIndicator(
                    progress = { activeTab.progress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp),
                    color = palette.alpha,
                    trackColor = palette.secondary,
                )
            } else {
                HorizontalDivider(thickness = 0.5.dp, color = palette.border)
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(palette.background),
            ) {
                if (activeTab == null || activeTab.isBlank) {
                    BrowserNewTabContent(
                        palette = palette,
                        isPrivate = activeTab?.isPrivate == true,
                        bookmarks = uiState.bookmarks,
                        history = uiState.history,
                        faviconsByHost = faviconsByHost,
                        onEnsureFavicon = onEnsureFavicon,
                        dockClearance = dockClearance,
                        onSubmitQuery = { query ->
                            onOmniboxChange(query)
                            onSubmitOmnibox()
                        },
                        onOpenUrl = onOpenUrl,
                    )
                } else {
                    AndroidView(
                        factory = { ctx -> FrameLayout(ctx) },
                        update = { container -> webViewPool.attachTabToContainer(container, activeTab, uiState.findState) },
                        modifier = Modifier.fillMaxSize(),
                    )

                    if (activeTab.errorMessage != null) {
                        PageErrorOverlay(
                            palette = palette,
                            url = activeTab.url,
                            message = activeTab.errorMessage,
                            onRetry = onReloadOrStop,
                        )
                    }
                }

                if (uiState.isEditingOmnibox) {
                    BrowserAddressSuggestions(
                        palette = palette,
                        query = uiState.omniboxText,
                        isPrivate = activeTab?.isPrivate == true,
                        bookmarks = uiState.bookmarks,
                        history = uiState.history,
                        dockClearance = dockClearance,
                        onOpenUrl = onOpenUrl,
                    )
                }

                if (uiState.findState.active) {
                    FindInPageOverlayBar(
                        palette = palette,
                        findState = uiState.findState,
                        onQueryChange = onUpdateFindQuery,
                        onPrev = { onFindNext(false) },
                        onNext = { onFindNext(true) },
                        onClose = onCloseFindInPage,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }

                if (uiState.statusBanner != null && uiState.activeSheet != BrowserSheet.MENU) {
                    StatusNoticePill(
                        palette = palette,
                        message = uiState.statusBanner,
                        onDismiss = onDismissBanner,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }

        if (uiState.activeSheet == BrowserSheet.MENU) {
            val reviewedPage = remember { activeTab }
            BrowserOverflowMenuOverlay(
                palette = palette,
                uiState = uiState,
                activeTab = activeTab,
                onDismiss = onDismissSheet,
                onReloadOrStop = {
                    onDismissSheet()
                    onReloadOrStop()
                },
                onNewTab = {
                    onDismissSheet()
                    onNewTab(false)
                },
                onPrivateTab = {
                    onDismissSheet()
                    onNewTab(true)
                },
                onToggleBookmark = {
                    onToggleBookmark()
                    onDismissSheet()
                },
                onOpenLibrary = { onOpenSheet(uiState.librarySection) },
                onOpenFindInPage = onOpenFindInPage,
                onSharePage = {
                    onDismissSheet()
                    onSharePage(reviewedPage)
                },
                onOpenPasswords = {
                    onDismissSheet()
                    onOpenPasswords()
                },
                onAskPage = {
                    onDismissSheet()
                    onAskAlphaPage(reviewedPage)
                },
            )
        }

        if (uiState.activeSheet == BrowserSheet.TABS) {
            BrowserTabsOverlay(
                palette = palette,
                uiState = uiState,
                thumbnails = thumbnails,
                faviconsByHost = faviconsByHost,
                onEnsureFavicon = onEnsureFavicon,
                dockClearance = dockClearance,
                onBack = onDismissSheet,
                onSelectTab = onSelectTab,
                onCloseTab = onCloseTab,
                onNewTab = { onNewTab(false) },
                onNewPrivateTab = { onNewTab(true) },
                onCloseAllPrivate = onCloseAllPrivate,
            )
        }

        if (uiState.activeSheet == BrowserSheet.BOOKMARKS || uiState.activeSheet == BrowserSheet.HISTORY) {
            BrowserLibraryOverlay(
                palette = palette,
                section = uiState.activeSheet,
                status = uiState.libraryStatus,
                notice = uiState.statusBanner,
                onRetry = { onRetryLibrary(uiState) },
                onDrawn = { onLibraryDrawn(uiState) },
                onReplace = { onReplaceBookmarks(uiState) },
                bookmarks = uiState.bookmarks,
                history = uiState.history,
                faviconsByHost = faviconsByHost,
                onEnsureFavicon = onEnsureFavicon,
                dockClearance = dockClearance,
                onSectionChange = onOpenSheet,
                onBack = onDismissSheet,
                onDownloads = onOpenDownloads,
                onOpenUrl = onOpenUrl,
                onDeleteBookmark = onDeleteBookmark,
                onDeleteHistory = onDeleteHistory,
                onClearAllHistory = onClearAllData,
                onCoverChanged = onCoverChanged,
            )
        }
    }
}

@Composable
private fun BrowserTopBar(
    palette: BrowserOgPalette,
    activeTab: BrowserTab?,
    tabCount: Int,
    onEditAddress: () -> Unit,
    onStopLoading: (() -> Unit)?,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onOpenTabs: () -> Unit,
    onToggleMenu: () -> Unit,
) {
    val isPrivate = activeTab?.isPrivate == true
    val hasPage = activeTab != null && !activeTab.isBlank
    val parts = remember(activeTab?.url) { splitAddressParts(activeTab?.url.orEmpty()) }
    val canGoBack = activeTab?.canGoBack == true
    val canGoForward = activeTab?.canGoForward == true

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .background(palette.background)
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .clip(CircleShape)
                .background(palette.secondary)
                .clickable(onClick = onEditAddress)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isPrivate) {
                Icon(
                    imageVector = BrowserOgIcons.PrivateMask,
                    contentDescription = "Private tab",
                    tint = palette.foreground,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
            } else if (hasPage) {
                Icon(
                    imageVector = if (activeTab.isSecure) BrowserOgIcons.Lock else BrowserOgIcons.LockOpen,
                    contentDescription = if (activeTab.isSecure) "Secure connection" else "Not secure",
                    tint = palette.mutedForeground,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(7.dp))
            }

            if (hasPage && parts.host.isNotBlank()) {
                Text(
                    text = parts.host,
                    color = palette.foreground,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (parts.path.isNotEmpty()) {
                    Text(
                        text = parts.path,
                        color = if (parts.path == "/") palette.foreground else palette.mutedForeground,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            } else {
                Text(
                    text = if (isPrivate) "Private search or address" else "Search or address",
                    color = palette.mutedForeground,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        if (onStopLoading != null) {
            IconButton(
                onClick = onStopLoading,
                modifier = Modifier.size(width = 38.dp, height = 44.dp),
            ) {
                Icon(
                    imageVector = BrowserOgIcons.Close,
                    contentDescription = "Stop loading",
                    tint = palette.foreground,
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        IconButton(
            onClick = onBack,
            enabled = canGoBack,
            modifier = Modifier.size(width = 40.dp, height = 44.dp),
        ) {
            Icon(
                imageVector = BrowserOgIcons.ChevronLeft,
                contentDescription = "Previous page",
                tint = if (canGoBack) palette.foreground else palette.foreground.copy(alpha = 0.28f),
                modifier = Modifier.size(20.dp),
            )
        }

        IconButton(
            onClick = onForward,
            enabled = canGoForward,
            modifier = Modifier.size(width = 40.dp, height = 44.dp),
        ) {
            Icon(
                imageVector = BrowserOgIcons.ChevronRight,
                contentDescription = "Next page",
                tint = if (canGoForward) palette.foreground else palette.foreground.copy(alpha = 0.28f),
                modifier = Modifier.size(20.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(width = 42.dp, height = 44.dp)
                .clip(CircleShape)
                .semantics { contentDescription = "Tabs, $tabCount open" }
                .clickable(onClick = onOpenTabs),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .border(
                        width = 1.6.dp,
                        color = palette.foreground,
                        shape = RoundedCornerShape(7.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = tabCount.coerceAtMost(99).toString(),
                    color = palette.foreground,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }

        IconButton(
            onClick = onToggleMenu,
            modifier = Modifier.size(width = 42.dp, height = 44.dp),
        ) {
            Icon(
                imageVector = BrowserOgIcons.Ellipsis,
                contentDescription = "Menu",
                tint = palette.foreground,
                modifier = Modifier.size(21.dp),
            )
        }
    }
}

@Composable
private fun BrowserAddressEditBar(
    palette: BrowserOgPalette,
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .background(palette.background)
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(44.dp)
                .clip(CircleShape)
                .background(palette.secondary)
                .border(1.5.dp, palette.alpha, CircleShape)
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = BrowserOgIcons.Search,
                contentDescription = null,
                tint = palette.mutedForeground,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = "Search or type address",
                        color = palette.mutedForeground,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.foreground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    cursorBrush = SolidColor(palette.alpha),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(
                        onGo = {
                            focusManager.clearFocus()
                            onSubmit()
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
            if (value.isNotEmpty()) {
                IconButton(
                    onClick = { onValueChange("") },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = BrowserOgIcons.Close,
                        contentDescription = "Clear address",
                        tint = palette.mutedForeground,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }

        IconButton(
            onClick = {
                focusManager.clearFocus()
                onCancel()
            },
            modifier = Modifier.size(44.dp),
        ) {
            Icon(
                imageVector = BrowserOgIcons.Close,
                contentDescription = "Cancel editing",
                tint = palette.foreground,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun BrowserAddressSuggestions(
    palette: BrowserOgPalette,
    query: String,
    isPrivate: Boolean,
    bookmarks: List<BookmarkEntry>,
    history: List<HistoryEntry>,
    dockClearance: androidx.compose.ui.unit.Dp,
    onOpenUrl: (String) -> Unit,
) {
    val suggestions = remember(query, isPrivate, bookmarks, history) {
        val needle = query.trim().lowercase()
        val seen = LinkedHashSet<String>()
        buildList {
            for (bm in bookmarks) {
                if (needle.isEmpty() || bm.url.lowercase().contains(needle) || bm.title.lowercase().contains(needle)) {
                    if (seen.add(bm.url)) add(Triple(true, bm.title.ifBlank { BrowserUrlEngine.displayHost(bm.url) }, bm.url))
                }
                if (size >= 8) break
            }
            if (!isPrivate && size < 8) {
                for (entry in history) {
                    if (needle.isEmpty() || entry.url.lowercase().contains(needle) || entry.title.lowercase().contains(needle)) {
                        if (seen.add(entry.url)) add(Triple(false, entry.title.ifBlank { BrowserUrlEngine.displayHost(entry.url) }, entry.url))
                    }
                    if (size >= 8) break
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
        contentPadding = PaddingValues(top = 6.dp, bottom = dockClearance + 16.dp),
    ) {
        if (isPrivate) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = BrowserOgIcons.PrivateMask,
                        contentDescription = null,
                        tint = palette.mutedForeground,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Private tab. History and cookies are not kept.",
                        color = palette.mutedForeground,
                        fontSize = 13.5.sp,
                    )
                }
            }
        }
        items(suggestions, key = { "${it.first}:${it.third}" }) { (isBookmark, title, url) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 58.dp)
                    .clickable { onOpenUrl(url) }
                    .padding(horizontal = 22.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(
                    imageVector = if (isBookmark) BrowserOgIcons.StarOutline else BrowserOgIcons.Clock,
                    contentDescription = null,
                    tint = palette.mutedForeground,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = palette.foreground,
                        fontSize = 15.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = url.removePrefix("https://").removePrefix("http://"),
                        color = palette.mutedForeground,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private data class BrowserOverflowItem(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@Composable
private fun BrowserOverflowMenuOverlay(
    palette: BrowserOgPalette,
    uiState: BrowserUiState,
    activeTab: BrowserTab?,
    onDismiss: () -> Unit,
    onReloadOrStop: () -> Unit,
    onNewTab: () -> Unit,
    onPrivateTab: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenFindInPage: () -> Unit,
    onSharePage: () -> Unit,
    onOpenPasswords: () -> Unit,
    onAskPage: () -> Unit,
) {
    val hasPage = activeTab != null && !activeTab.isBlank
    val isPrivate = activeTab?.isPrivate == true
    val isLoading = activeTab?.isLoading == true
    val isBookmarked = uiState.isCurrentPageBookmarked

    val items = buildList {
        add(
            BrowserOverflowItem(
                label = if (isLoading) "Stop" else "Reload",
                icon = if (isLoading) BrowserOgIcons.Close else BrowserOgIcons.RotateCw,
                enabled = hasPage,
                onClick = onReloadOrStop,
            ),
        )
        add(BrowserOverflowItem(label = "New tab", icon = BrowserOgIcons.Plus, onClick = onNewTab))
        add(BrowserOverflowItem(label = "Private tab", icon = BrowserOgIcons.PrivateMask, onClick = onPrivateTab))
        add(
            BrowserOverflowItem(
                label = if (isBookmarked) "Bookmarked" else "Bookmark",
                icon = if (isBookmarked) BrowserOgIcons.StarFilled else BrowserOgIcons.StarOutline,
                enabled = activeTab?.shareable == true && !isPrivate,
                onClick = onToggleBookmark,
            ),
        )
        add(BrowserOverflowItem(label = "Library", icon = BrowserOgIcons.Clock, onClick = onOpenLibrary))
        add(BrowserOverflowItem(label = "Find in page", icon = BrowserOgIcons.Search, onClick = onOpenFindInPage))
        add(
            BrowserOverflowItem(
                label = "Share",
                icon = BrowserOgIcons.Share2,
                enabled = activeTab?.shareable == true,
                onClick = onSharePage,
            ),
        )
        add(BrowserOverflowItem(label = "Passwords", icon = BrowserOgIcons.Lock, onClick = onOpenPasswords))
        add(
            BrowserOverflowItem(
                label = if (isPrivate) "Review excerpt" else "Ask",
                icon = BrowserOgIcons.AlphaStarburst,
                enabled = activeTab?.canReviewForChat == true,
                onClick = onAskPage,
            ),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "Close menu",
                    onClick = onDismiss,
                ),
        )

        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 52.dp, end = 10.dp)
                .width(236.dp),
            shape = RoundedCornerShape(24.dp),
            color = palette.popover,
            shadowElevation = if (palette.isDark) 16.dp else 10.dp,
            border = BorderStroke(0.5.dp, palette.border),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(6.dp),
            ) {
                uiState.statusBanner?.let { message ->
                    Text(
                        text = message,
                        color = palette.foreground,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                for (item in items) {
                    val alpha = if (item.enabled) 1f else 0.38f
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = item.enabled, onClick = item.onClick)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = palette.foreground.copy(alpha = alpha),
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = item.label,
                            color = palette.foreground.copy(alpha = alpha),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SiteFavicon(
    urlOrHost: String,
    faviconsByHost: Map<String, Bitmap>,
    onEnsureFavicon: (String) -> Unit,
    palette: BrowserOgPalette,
    size: androidx.compose.ui.unit.Dp,
    fallbackSize: androidx.compose.ui.unit.Dp = size,
    cornerRadius: androidx.compose.ui.unit.Dp = 4.dp,
) {
    val hostKey = remember(urlOrHost) { BrowserFaviconCodec.normalizeHost(urlOrHost) }
    val bitmap = if (hostKey != null) faviconsByHost[hostKey] else null
    LaunchedEffect(urlOrHost, bitmap == null) {
        if (urlOrHost.isNotBlank() && bitmap == null) {
            onEnsureFavicon(urlOrHost)
        }
    }
    if (bitmap != null) {
        val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
        Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(cornerRadius)),
        )
    } else {
        Icon(
            imageVector = BrowserOgIcons.Globe,
            contentDescription = null,
            tint = palette.mutedForeground,
            modifier = Modifier.size(fallbackSize),
        )
    }
}

@Composable
private fun BrowserNewTabContent(
    palette: BrowserOgPalette,
    isPrivate: Boolean,
    bookmarks: List<BookmarkEntry>,
    history: List<HistoryEntry>,
    faviconsByHost: Map<String, Bitmap>,
    onEnsureFavicon: (String) -> Unit,
    dockClearance: androidx.compose.ui.unit.Dp,
    onSubmitQuery: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val recentSites = remember(isPrivate, bookmarks, history) {
        if (isPrivate) {
            emptyList()
        } else {
            val byHost = LinkedHashMap<String, String>()
            for (bm in bookmarks) {
                val host = BrowserUrlEngine.displayHost(bm.url)
                if (host.isNotBlank() && host !in byHost) byHost[host] = bm.url
                if (byHost.size >= 8) break
            }
            if (byHost.size < 8) {
                for (entry in history) {
                    val host = BrowserUrlEngine.displayHost(entry.url)
                    if (host.isNotBlank() && host !in byHost) byHost[host] = entry.url
                    if (byHost.size >= 8) break
                }
            }
            byHost.entries.map { it.key to it.value }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 112.dp, bottom = dockClearance + 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        GoogleWordmark(
            monochrome = isPrivate,
            foreground = palette.foreground,
            alphaBlue = palette.alpha,
        )

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .height(54.dp),
            shape = CircleShape,
            color = if (palette.isDark) palette.secondary else palette.background,
            border = BorderStroke(1.dp, palette.border),
            shadowElevation = if (palette.isDark) 0.dp else 2.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 18.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = BrowserOgIcons.Search,
                    contentDescription = null,
                    tint = palette.mutedForeground,
                    modifier = Modifier.size(18.dp),
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search Google or type a URL",
                            color = palette.mutedForeground,
                            fontSize = 15.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = palette.foreground,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        cursorBrush = SolidColor(palette.alpha),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Search,
                        ),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                if (query.isNotBlank()) {
                                    focusManager.clearFocus()
                                    onSubmitQuery(query)
                                }
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { query = "" },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            imageVector = BrowserOgIcons.Close,
                            contentDescription = "Clear search",
                            tint = palette.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (query.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(palette.alpha)
                            .clickable {
                                focusManager.clearFocus()
                                onSubmitQuery(query)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = BrowserOgIcons.ArrowRight,
                            contentDescription = "Search",
                            tint = palette.alphaForeground,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        if (isPrivate) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = BrowserOgIcons.PrivateMask,
                    contentDescription = null,
                    tint = palette.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Private tabs do not save history or cookies.",
                    color = palette.mutedForeground,
                    fontSize = 13.5.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (recentSites.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                recentSites.chunked(4).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowItems.forEach { (host, url) ->
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onOpenUrl(url) }
                                    .padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(CircleShape)
                                        .background(palette.secondary)
                                        .border(0.5.dp, palette.border, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    SiteFavicon(
                                        urlOrHost = url,
                                        faviconsByHost = faviconsByHost,
                                        onEnsureFavicon = onEnsureFavicon,
                                        palette = palette,
                                        size = 26.dp,
                                        fallbackSize = 22.dp,
                                        cornerRadius = 6.dp,
                                    )
                                }
                                Text(
                                    text = host,
                                    color = palette.mutedForeground,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        repeat(4 - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

private val GoogleLetterPaths = listOf(
    "M35.53 69.36C16.17 69.36 0 53.68 0 34.68 0 15.68 16.17 0 35.53 0c10.69 0 18.31 4.19 24.03 9.65l-6.75 6.75c-4.1-3.85-9.65-6.84-17.28-6.84-14.08 0-25.09 11.35-25.09 25.12s11.01 25.12 25.09 25.12c9.13 0 14.34-3.67 17.67-7 2.73-2.73 4.52-6.66 5.21-12.04H35.53v-9.47h32.26c.34 1.71.51 3.76.51 5.98 0 7.17-1.96 16.05-8.28 22.37-6.15 6.4-14 9.72-24.49 9.72z",
    "M115.75 47.18c0 12.77-9.99 22.18-22.25 22.18s-22.25-9.41-22.25-22.18C71.25 34.32 81.24 25 93.5 25s22.25 9.32 22.25 22.18zm-9.74 0c0-7.98-5.79-13.44-12.51-13.44S80.99 39.2 80.99 47.18c0 7.9 5.79 13.44 12.51 13.44s12.51-5.55 12.51-13.44z",
    "M163.75 47.18c0 12.77-9.99 22.18-22.25 22.18s-22.25-9.41-22.25-22.18c0-12.85 9.99-22.18 22.25-22.18s22.25 9.32 22.25 22.18zm-9.74 0c0-7.98-5.79-13.44-12.51-13.44s-12.51 5.46-12.51 13.44c0 7.9 5.79 13.44 12.51 13.44s12.51-5.55 12.51-13.44z",
    "M209.75 26.34v39.82c0 16.38-9.66 23.07-21.08 23.07-10.75 0-17.22-7.19-19.66-13.07l8.48-3.53c1.51 3.61 5.21 7.87 11.17 7.87 7.31 0 11.84-4.51 11.84-13v-3.19h-.34c-2.18 2.69-6.38 5.04-11.68 5.04-11.09 0-21.25-9.66-21.25-22.09 0-12.52 10.16-22.26 21.25-22.26 5.29 0 9.49 2.35 11.68 4.96h.34v-3.61h9.25zm-8.56 20.92c0-7.81-5.21-13.52-11.84-13.52-6.72 0-12.35 5.71-12.35 13.52 0 7.73 5.63 13.36 12.35 13.36 6.63 0 11.84-5.63 11.84-13.36z",
    "M225 3v65h-9.5V3h9.5z",
    "M262.02 54.48l7.56 5.04c-2.44 3.61-8.32 9.83-18.48 9.83-12.6 0-22.01-9.74-22.01-22.18 0-13.19 9.49-22.18 20.92-22.18 11.51 0 17.14 9.16 18.98 14.11l1.01 2.52-29.65 12.28c2.27 4.45 5.8 6.72 10.75 6.72 4.96 0 8.4-2.44 10.92-6.14zm-23.27-7.98l19.82-8.23c-1.09-2.77-4.37-4.7-8.23-4.7-4.95 0-11.84 4.37-11.59 12.93z",
)

@Composable
private fun GoogleWordmark(
    monochrome: Boolean,
    foreground: Color,
    alphaBlue: Color,
    width: androidx.compose.ui.unit.Dp = 136.dp,
    height: androidx.compose.ui.unit.Dp = 46.dp,
) {
    val parsedPaths = remember {
        GoogleLetterPaths.map { PathParser().parsePathString(it).toPath() }
    }
    val letterColors = remember(monochrome, foreground, alphaBlue) {
        if (monochrome) {
            List(6) { foreground }
        } else {
            listOf(
                alphaBlue,
                Color(0xFFD93025),
                Color(0xFFE8A200),
                alphaBlue,
                Color(0xFF188038),
                Color(0xFFD93025),
            )
        }
    }
    Canvas(
        modifier = Modifier
            .width(width)
            .height(height),
    ) {
        val sx = size.width / 272f
        val sy = size.height / 92f
        scale(scaleX = sx, scaleY = sy, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            parsedPaths.forEachIndexed { idx, path ->
                drawPath(path = path, color = letterColors[idx])
            }
        }
    }
}

@Composable
private fun BrowserTabsOverlay(
    palette: BrowserOgPalette,
    uiState: BrowserUiState,
    thumbnails: Map<String, Bitmap>,
    faviconsByHost: Map<String, Bitmap>,
    onEnsureFavicon: (String) -> Unit,
    dockClearance: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit,
    onCloseAllPrivate: () -> Unit,
) {
    val countLabel = if (uiState.tabs.size == 1) "1 tab" else "${uiState.tabs.size} tabs"
    val hasPrivateTabs = uiState.privateTabs.isNotEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = BrowserOgIcons.ChevronLeft,
                    contentDescription = "Back to page",
                    tint = palette.foreground,
                    modifier = Modifier.size(22.dp),
                )
            }

            Text(
                text = countLabel,
                color = palette.foreground,
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight.SemiBold,
                fontSize = 19.sp,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            Box(
                modifier = Modifier
                    .height(38.dp)
                    .clip(CircleShape)
                    .background(palette.secondary)
                    .clickable(onClick = onNewPrivateTab)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Private",
                    color = palette.foreground,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            IconButton(
                onClick = onNewTab,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = BrowserOgIcons.Plus,
                    contentDescription = "New tab",
                    tint = palette.foreground,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        if (hasPrivateTabs) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onCloseAllPrivate) {
                    Text(
                        text = "Close all private tabs",
                        color = palette.mutedForeground,
                        fontSize = 13.sp,
                    )
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = dockClearance + 20.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(uiState.tabs, key = { it.id }) { tab ->
                val isCurrent = tab.id == uiState.activeTabId
                val title = tab.title.ifBlank { if (tab.isPrivate) "Private tab" else "New tab" }
                val where = tab.displayHost.ifBlank { if (tab.isPrivate) "Private" else "Start page" }
                val previewBitmap = if (tab.isPrivate || tab.isBlank) null else thumbnails[tab.id]

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(palette.secondary)
                        .border(
                            width = if (isCurrent) 2.dp else 0.5.dp,
                            color = if (isCurrent) palette.alpha else palette.border,
                            shape = RoundedCornerShape(22.dp),
                        )
                        .clickable { onSelectTab(tab.id) }
                        .padding(6.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(152.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (tab.isPrivate) {
                                        if (palette.isDark) Color(0xFF0D0D0D) else Color(0xFF1F1F1F)
                                    } else {
                                        palette.background
                                    },
                                )
                                .border(0.5.dp, palette.border, RoundedCornerShape(16.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                tab.isPrivate -> {
                                    Icon(
                                        imageVector = BrowserOgIcons.PrivateMask,
                                        contentDescription = null,
                                        tint = Color(0xFFFFFFFF).copy(alpha = 0.72f),
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                                previewBitmap != null -> {
                                    val imageBitmap = remember(previewBitmap) { previewBitmap.asImageBitmap() }
                                    Image(
                                        bitmap = imageBitmap,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        alignment = Alignment.TopCenter,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                tab.isBlank -> {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    ) {
                                        GoogleWordmark(
                                            monochrome = false,
                                            foreground = palette.foreground,
                                            alphaBlue = palette.alpha,
                                            width = 58.dp,
                                            height = 20.dp,
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(22.dp)
                                                .clip(CircleShape)
                                                .background(palette.secondary)
                                                .border(0.5.dp, palette.border, CircleShape),
                                        )
                                    }
                                }
                                else -> {
                                    SiteFavicon(
                                        urlOrHost = tab.url,
                                        faviconsByHost = faviconsByHost,
                                        onEnsureFavicon = onEnsureFavicon,
                                        palette = palette,
                                        size = 30.dp,
                                        fallbackSize = 26.dp,
                                        cornerRadius = 8.dp,
                                    )
                                }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                when {
                                    tab.isPrivate -> {
                                        Icon(
                                            imageVector = BrowserOgIcons.PrivateMask,
                                            contentDescription = null,
                                            tint = palette.mutedForeground,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    tab.isBlank -> {
                                        Icon(
                                            imageVector = BrowserOgIcons.Search,
                                            contentDescription = null,
                                            tint = palette.mutedForeground,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    else -> {
                                        SiteFavicon(
                                            urlOrHost = tab.url,
                                            faviconsByHost = faviconsByHost,
                                            onEnsureFavicon = onEnsureFavicon,
                                            palette = palette,
                                            size = 15.dp,
                                            fallbackSize = 14.dp,
                                            cornerRadius = 3.dp,
                                        )
                                    }
                                }
                                Text(
                                    text = title,
                                    color = palette.foreground,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = where,
                                color = palette.mutedForeground,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(palette.background.copy(alpha = 0.82f))
                            .border(0.5.dp, palette.border, CircleShape)
                            .clickable { onCloseTab(tab.id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = BrowserOgIcons.Close,
                            contentDescription = "Close tab",
                            tint = palette.foreground,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserLibraryOverlay(
    palette: BrowserOgPalette,
    section: BrowserSheet,
    status: BrowserLibraryStatus,
    notice: String?,
    onRetry: () -> Unit,
    onReplace: () -> Unit,
    onDrawn: () -> Unit,
    bookmarks: List<BookmarkEntry>,
    history: List<HistoryEntry>,
    faviconsByHost: Map<String, Bitmap>,
    onEnsureFavicon: (String) -> Unit,
    dockClearance: androidx.compose.ui.unit.Dp,
    onSectionChange: (BrowserSheet) -> Unit,
    onBack: () -> Unit,
    onDownloads: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onClearAllHistory: () -> Unit,
    onCoverChanged: (Any, Boolean) -> Unit,
) {
    var clearOpen by remember(section) { mutableStateOf(false) }
    val isHistory = section == BrowserSheet.HISTORY
    if (isHistory && clearOpen) {
        val token = remember { Any() }
        DisposableEffect(token) {
            onCoverChanged(token, true)
            onDispose { onCoverChanged(token, false) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .drawWithContent {
                drawContent()
                if (status == BrowserLibraryStatus.READY) onDrawn()
            }
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = BrowserOgIcons.ChevronLeft,
                    contentDescription = "Back to page",
                    tint = palette.foreground,
                    modifier = Modifier.size(22.dp),
                )
            }

            Row(
                modifier = Modifier
                    .selectableGroup()
                    .clip(RoundedCornerShape(15.dp))
                    .background(palette.secondary)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                LibrarySegmentTab(
                    label = "Bookmarks",
                    selected = !isHistory,
                    palette = palette,
                    onClick = { onSectionChange(BrowserSheet.BOOKMARKS) },
                )
                LibrarySegmentTab(
                    label = "History",
                    selected = isHistory,
                    palette = palette,
                    onClick = { onSectionChange(BrowserSheet.HISTORY) },
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            if (isHistory && history.isNotEmpty() && status == BrowserLibraryStatus.READY) {
                IconButton(
                    onClick = { clearOpen = !clearOpen },
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = BrowserOgIcons.Trash2,
                        contentDescription = "Clear history",
                        tint = palette.foreground,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onDownloads)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = BrowserOgIcons.Download,
                contentDescription = null,
                tint = palette.foreground,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "Downloads",
                color = palette.foreground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        if (status != BrowserLibraryStatus.READY) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = when (status) {
                        BrowserLibraryStatus.RETRYING -> "Reading Library…"
                        BrowserLibraryStatus.DAMAGED -> if (isHistory) {
                            "Check unreadable bookmarks in the Bookmarks tab."
                        } else {
                            "The saved bookmark list is damaged. You can replace it with an empty list."
                        }
                        else -> "Could not read the library. Saved entries have not been changed."
                    },
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = palette.foreground,
                    textAlign = TextAlign.Center,
                )
                if (status == BrowserLibraryStatus.FAILED) {
                    Button(onClick = onRetry) { Text("Retry") }
                } else if (status == BrowserLibraryStatus.DAMAGED && !isHistory) {
                    Button(onClick = onReplace) { Text("Review replacement") }
                }
            }
            return@Column
        }

        notice?.let {
            Text(
                text = it,
                color = palette.foreground,
                modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (isHistory && clearOpen) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.secondary)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Close normal tabs and clear their history, cache and cookies? Bookmarks and private tabs will stay.",
                    color = palette.foreground,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            clearOpen = false
                            onClearAllHistory()
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.foreground,
                            contentColor = palette.background,
                        ),
                    ) {
                        Text("Clear history", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    TextButton(onClick = { clearOpen = false }) {
                        Text("Cancel", color = palette.mutedForeground, fontSize = 14.sp)
                    }
                }
            }
        }

        val rows: List<Triple<String, String, () -> Unit>> = if (isHistory) {
            history.map { entry ->
                Triple(entry.title, entry.url) { onDeleteHistory(entry.id) }
            }
        } else {
            bookmarks.map { entry ->
                Triple(entry.title, entry.url) { onDeleteBookmark(entry.url) }
            }
        }

        if (rows.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(bottom = dockClearance),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (isHistory) BrowserOgIcons.Clock else BrowserOgIcons.StarOutline,
                        contentDescription = null,
                        tint = palette.mutedForeground,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = if (isHistory) "No history" else "No bookmarks",
                        color = palette.mutedForeground,
                        fontSize = 15.5.sp,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(top = 6.dp, bottom = dockClearance + 20.dp),
            ) {
                items(rows, key = { "${isHistory}:${it.second}:${it.first}" }) { (rawTitle, url, onDelete) ->
                    val host = BrowserUrlEngine.displayHost(url).ifBlank { url }
                    val title = rawTitle.ifBlank { host }
                    val where = url.removePrefix("https://").removePrefix("http://")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 58.dp)
                            .clickable { onOpenUrl(url) }
                            .padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(palette.secondary)
                                .border(0.5.dp, palette.border, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            SiteFavicon(
                                urlOrHost = url,
                                faviconsByHost = faviconsByHost,
                                onEnsureFavicon = onEnsureFavicon,
                                palette = palette,
                                size = 20.dp,
                                fallbackSize = 18.dp,
                                cornerRadius = 4.dp,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                color = palette.foreground,
                                fontSize = 15.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = where,
                                color = palette.mutedForeground,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = BrowserOgIcons.Close,
                                contentDescription = if (isHistory) "Remove from history" else "Remove bookmark",
                                tint = palette.mutedForeground,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibrarySegmentTab(
    label: String,
    selected: Boolean,
    palette: BrowserOgPalette,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (selected) palette.alpha else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) palette.alphaForeground else palette.foreground,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun FindInPageOverlayBar(
    palette: BrowserOgPalette,
    findState: FindInPageState,
    onQueryChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = RoundedCornerShape(26.dp),
        color = palette.popover,
        border = BorderStroke(0.5.dp, palette.border),
        shadowElevation = if (palette.isDark) 12.dp else 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (findState.query.isEmpty()) {
                    Text(
                        text = "Find in page",
                        color = palette.mutedForeground,
                        fontSize = 15.5.sp,
                    )
                }
                BasicTextField(
                    value = findState.query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.foreground,
                        fontSize = 15.5.sp,
                    ),
                    cursorBrush = SolidColor(palette.alpha),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Find in page" },
                )
            }
            if (findState.query.isNotBlank() && !findState.searching) {
                Text(
                    text = "${findState.activeMatchOrdinal}/${findState.numberOfMatches}",
                    color = palette.mutedForeground,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
            IconButton(onClick = onPrev, enabled = findState.numberOfMatches > 0, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = BrowserOgIcons.ChevronUp,
                    contentDescription = "Previous match",
                    tint = palette.foreground,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onNext, enabled = findState.numberOfMatches > 0, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = BrowserOgIcons.ChevronDown,
                    contentDescription = "Next match",
                    tint = palette.foreground,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = BrowserOgIcons.Close,
                    contentDescription = "Close find in page",
                    tint = palette.foreground,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun StatusNoticePill(
    palette: BrowserOgPalette,
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onDismiss,
        modifier = modifier,
        shape = CircleShape,
        color = palette.popover,
        border = BorderStroke(0.5.dp, palette.border),
        shadowElevation = if (palette.isDark) 12.dp else 6.dp,
    ) {
        Text(
            text = message,
            color = palette.foreground,
            fontSize = 14.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun PageErrorOverlay(
    palette: BrowserOgPalette,
    url: String,
    message: String,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "Page unavailable",
            color = palette.foreground,
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            letterSpacing = (-0.2).sp,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = message,
            color = palette.mutedForeground,
            fontSize = 15.sp,
            lineHeight = 22.sp,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = url,
            color = palette.mutedForeground,
            fontSize = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(22.dp))
        Button(
            onClick = onRetry,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = palette.alpha,
                contentColor = palette.alphaForeground,
            ),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        ) {
            Text(
                text = "Reload",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

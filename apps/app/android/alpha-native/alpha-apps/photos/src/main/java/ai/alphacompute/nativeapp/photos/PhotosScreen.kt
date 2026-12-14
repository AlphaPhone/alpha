package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

internal val PHOTOS_ASK_ALPHA_DOCK_CLEARANCE = 96.dp

internal val LocalPhotoPlacements = staticCompositionLocalOf<PhotoPlacements?> { null }

@Composable
private fun Modifier.photoTarget(
    target: PhotoTarget,
    playback: (() -> Boolean)? = null,
    current: () -> Boolean = { true },
): Modifier {
    val placements = LocalPhotoPlacements.current ?: return this
    val latest by rememberUpdatedState(playback)
    val check = rememberUpdatedState(current)
    val mount = remember(placements, target) {
        if (playback == null) PhotoMount() else PhotoMount { latest?.invoke() == true }
    }
    val inset = if (target is PhotoTarget.Album || target is PhotoTarget.Item || target is PhotoTarget.Position) {
        with(LocalDensity.current) { PHOTOS_ASK_ALPHA_DOCK_CLEARANCE.toPx() }
    } else 0f
    DisposableEffect(mount) {
        onDispose { placements.report(target, mount, null) }
    }
    return onGloballyPositioned { placements.report(target, mount, it, inset) { check.value() } }
}

@Composable
private fun Modifier.photoButton(label: String): Modifier = photoTarget(PhotoTarget.Button(label))

private val PhotosErrorRed = Color(0xFFE5484D)
private val ViewerBlack = Color(0xFF000000)
private val ViewerSheetDark = Color(0xFF141414)
private val ViewerDividerDark = Color(0xFF262626)
private val ViewerForeground = Color(0xFFFFFFFF)
private val ViewerMuted = Color(0xFF9A9A9A)

private data class PhotosOgPalette(
    val bg: Color,
    val fg: Color,
    val secondary: Color,
    val muted: Color,
    val border: Color,
    val menuBg: Color,
    val accent: Color,
)

@Composable
private fun rememberPhotosPalette(): PhotosOgPalette {
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    return remember(isDark) {
        if (isDark) {
            PhotosOgPalette(
                bg = Color(0xFF000000),
                fg = Color(0xFFFFFFFF),
                secondary = Color(0xFF161616),
                muted = Color(0xFF9A9A9A),
                border = Color(0xFF262626),
                menuBg = Color(0xFF161616),
                accent = Color(0xFFA8C7FA),
            )
        } else {
            PhotosOgPalette(
                bg = Color(0xFFFFFFFF),
                fg = Color(0xFF000000),
                secondary = Color(0xFFF3F3F3),
                muted = Color(0xFF666666),
                border = Color(0xFFE5E5E5),
                menuBg = Color(0xFFFFFFFF),
                accent = Color(0xFF0000FF),
            )
        }
    }
}

private val PhotosEditorialTitleStyle = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = FontWeight.SemiBold,
    fontSize = 19.sp,
    lineHeight = 24.sp,
    letterSpacing = (-0.2).sp,
)

private val PhotosDetailTitleStyle = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = FontWeight.SemiBold,
    fontSize = 19.sp,
    lineHeight = 24.sp,
    letterSpacing = (-0.2).sp,
)

@Composable
fun PhotosScreen(
    uiState: PhotosUiState,
    thumbnailCache: PhotoThumbnailCache,
    pendingConfirmDeleteItem: PhotoItem?,
    onSelectTab: (PhotosTab) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onCloseAlbum: () -> Unit,
    onToolsChange: (Boolean) -> Unit,
    onSearchExpanded: (Boolean) -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectItem: (PhotoItem) -> Unit,
    onCloseViewer: () -> Unit,
    onStepViewer: (Int) -> Unit,
    onShare: (PhotoItem) -> Unit,
    onAskAlpha: (PhotoItem, Bitmap) -> Unit,
    onOpenInfo: (PhotoItem) -> Unit,
    onCloseInfo: () -> Unit,
    onRequestDelete: (PhotoItem) -> Unit,
    onConfirmLegacyDelete: (PhotoItem) -> Unit,
    onDismissLegacyDelete: () -> Unit,
    onOpenCamera: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRetryLibrary: () -> Unit,
    onDismissStatus: () -> Unit,
) {
    val palette = rememberPhotosPalette()

    LaunchedEffect(uiState.statusMessage) {
        if (uiState.statusMessage != null) {
            delay(2_200L)
            onDismissStatus()
        }
    }

    val activeViewer = uiState.activeViewerItem
    if (activeViewer != null) {
        key(activeViewer) {
            PhotoViewerScreen(
                item = activeViewer,
                libraryItem = uiState.libraryViewerItem === activeViewer,
                allVisible = if (uiState.libraryViewerItem === activeViewer) uiState.visibleItems else emptyList(),
                thumbnailCache = thumbnailCache,
                isInfoOpen = uiState.isInfoSheetOpen,
                exif = uiState.activeExif,
                isLoadingExif = uiState.isLoadingExif,
                statusMessage = uiState.statusMessage,
                onClose = onCloseViewer,
                onStep = onStepViewer,
                onShare = { onShare(activeViewer) },
                onAskAlpha = { image -> onAskAlpha(activeViewer, image) },
                onOpenInfo = { onOpenInfo(activeViewer) },
                onCloseInfo = onCloseInfo,
                onDelete = { onRequestDelete(activeViewer) },
            )
        }
    } else {
        PhotosGallerySurface(
            uiState = uiState,
            palette = palette,
            thumbnailCache = thumbnailCache,
            onSelectTab = onSelectTab,
            onOpenAlbum = onOpenAlbum,
            onCloseAlbum = onCloseAlbum,
            onToolsChange = onToolsChange,
            onSearchExpanded = onSearchExpanded,
            onSearchChange = onSearchChange,
            onSelectItem = onSelectItem,
            onOpenCamera = onOpenCamera,
            onRequestPermissions = onRequestPermissions,
            onOpenAppSettings = onOpenAppSettings,
            onRetryLibrary = onRetryLibrary,
        )
    }

    if (pendingConfirmDeleteItem != null) {
        AlertDialog(
            onDismissRequest = onDismissLegacyDelete,
            containerColor = palette.menuBg,
            titleContentColor = palette.fg,
            textContentColor = palette.muted,
            title = {
                Text(
                    text = "Delete item?",
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    letterSpacing = (-0.2).sp,
                )
            },
            text = {
                Text("Remove ${pendingConfirmDeleteItem.displayName} from your device library?")
            },
            confirmButton = {
                TextButton(onClick = { onConfirmLegacyDelete(pendingConfirmDeleteItem) }) {
                    Text("Delete", color = PhotosErrorRed, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissLegacyDelete) {
                    Text("Cancel", color = palette.fg)
                }
            },
        )
    }
}

@Composable
private fun PhotosGallerySurface(
    uiState: PhotosUiState,
    palette: PhotosOgPalette,
    thumbnailCache: PhotoThumbnailCache,
    onSelectTab: (PhotosTab) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onCloseAlbum: () -> Unit,
    onToolsChange: (Boolean) -> Unit,
    onSearchExpanded: (Boolean) -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectItem: (PhotoItem) -> Unit,
    onOpenCamera: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRetryLibrary: () -> Unit,
) {
    val showSearchField = uiState.showSearchField
    val isDenied = uiState.permissionState == PhotosPermissionState.DENIED
    val isDetail = uiState.selectedAlbumId != null

    val headerTitle = when {
        uiState.isPickMode -> "Select a photo"
        uiState.selectedAlbumName != null -> uiState.selectedAlbumName.orEmpty()
        uiState.selectedTab == PhotosTab.ALBUMS && !isDenied -> "Albums"
        uiState.selectedTab == PhotosTab.VIDEOS && !isDenied -> "Videos"
        else -> "Photos"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding(),
    ) {
        if (uiState.permissionState == PhotosPermissionState.LOCKED) {
            PhotosOgEmptyState(Icons.Rounded.Image, "Unlock the phone, then reopen Photos", palette)
            return
        }
        val showInlineTabsInTopRow = !isDenied && !uiState.isPickMode && !isDetail
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = when {
                        isDetail -> 4.dp
                        showInlineTabsInTopRow -> 16.dp
                        else -> 20.dp
                    },
                    end = 8.dp,
                    top = 8.dp,
                    bottom = if (showInlineTabsInTopRow) 10.dp else 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (showInlineTabsInTopRow) 6.dp else 0.dp),
        ) {
            if (isDetail) {
                IconButton(
                    onClick = onCloseAlbum,
                    modifier = Modifier.photoButton(PHOTOS_BACK_ALBUM_LABEL).size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronLeft,
                        contentDescription = PHOTOS_BACK_ALBUM_LABEL,
                        tint = palette.fg,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            if (showInlineTabsInTopRow) {
                PhotosOgSegmentedTabs(
                    selectedTab = uiState.selectedTab,
                    palette = palette,
                    onSelectTab = onSelectTab,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Text(
                    text = headerTitle,
                    style = if (isDetail) PhotosDetailTitleStyle else PhotosEditorialTitleStyle,
                    color = palette.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            if (!uiState.isPickMode) {
                Box {
                    IconButton(
                        onClick = { onToolsChange(true) },
                        modifier = Modifier.photoButton(PHOTOS_TOOLS_LABEL).size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = PHOTOS_TOOLS_LABEL,
                            tint = palette.fg,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = uiState.toolsOpen,
                        onDismissRequest = { onToolsChange(false) },
                        containerColor = palette.menuBg,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, palette.border),
                    ) {
                        if (!isDenied) {
                            val action = if (showSearchField) "Hide search" else "Search"
                            DropdownMenuItem(
                                modifier = Modifier.photoButton(action),
                                text = {
                                    Text(
                                        text = action,
                                        color = palette.fg,
                                        fontSize = 15.sp,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = palette.fg,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                onClick = { onSearchExpanded(!showSearchField) },
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = PHOTOS_OPEN_CAMERA_LABEL,
                                    color = palette.fg,
                                    fontSize = 15.sp,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.PhotoCamera,
                                    contentDescription = null,
                                    tint = palette.fg,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            onClick = {
                                onToolsChange(false)
                                onOpenCamera()
                            },
                        )
                        if (uiState.permissionState != PhotosPermissionState.FULL) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (uiState.permissionState == PhotosPermissionState.PARTIAL) "Allow all photos" else "Open settings",
                                        color = palette.fg,
                                        fontSize = 15.sp,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Settings,
                                        contentDescription = null,
                                        tint = palette.fg,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                onClick = {
                                    onToolsChange(false)
                                    onOpenAppSettings()
                                },
                            )
                        }
                    }
                }
            }
        }

        if (showSearchField && !isDenied) {
            PhotosOgSearchPill(
                query = uiState.searchQuery,
                placeholder = PHOTOS_SEARCH_LABEL,
                palette = palette,
                onQueryChange = onSearchChange,
                onClose = { onSearchExpanded(false) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp),
            )
        }

        if (isDenied) {
            val settings = uiState.access == PhotosAccess.SETTINGS
            PhotosAccessPromptRow(
                label = if (settings) "Open settings" else "Allow access",
                contentDesc = if (settings) "Open settings" else PHOTOS_GRANT_ACCESS_LABEL,
                palette = palette,
                onClick = if (settings) onOpenAppSettings else onRequestPermissions,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 4.dp, bottom = 8.dp),
            )
            PhotosOgEmptyState(
                icon = Icons.Rounded.Image,
                title = "Photos access needed",
                palette = palette,
            )
            return
        }

        if (uiState.libraryLoad == PhotosLibraryLoad.FAILED) {
            PhotosAccessPromptRow(
                label = "Try again",
                contentDesc = "Try again",
                palette = palette,
                onClick = onRetryLibrary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            PhotosOgEmptyState(Icons.Rounded.Image, "Couldn’t load", palette)
            return
        }

        if (uiState.permissionState == PhotosPermissionState.PARTIAL && !isDetail) {
            val reselect = uiState.access == PhotosAccess.RESELECT
            val label = if (reselect) "Choose items or allow all" else "Allow all photos"
            PhotosAccessPromptRow(
                label = label,
                contentDesc = label,
                palette = palette,
                onClick = if (reselect) onRequestPermissions else onOpenAppSettings,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp),
            )
        }

        uiState.statusMessage?.let { status ->
            Surface(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
                shape = CircleShape,
                color = palette.secondary,
            ) {
                Text(
                    text = status,
                    color = palette.fg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }

        val emptyTitle = when (uiState.emptyReason) {
            PhotosEmptyReason.SEARCH -> "No matches"
            PhotosEmptyReason.LIMITED -> "Only selected items are visible"
            PhotosEmptyReason.ALBUMS -> "No albums"
            PhotosEmptyReason.VIDEOS -> "No videos"
            PhotosEmptyReason.LIBRARY -> "No photos"
            null -> "Loading…"
        }
        when {
            uiState.libraryLoad == PhotosLibraryLoad.PENDING && uiState.items.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(bottom = PHOTOS_ASK_ALPHA_DOCK_CLEARANCE),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = palette.fg,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            uiState.selectedTab == PhotosTab.ALBUMS && !isDetail -> {
                AlbumsGrid(
                    albums = uiState.albums,
                    emptyTitle = emptyTitle,
                    palette = palette,
                    thumbnailCache = thumbnailCache,
                    onOpenAlbum = onOpenAlbum,
                )
            }
            else -> {
                PhotoGrid(
                    items = uiState.visibleItems,
                    grouped = !isDetail,
                    palette = palette,
                    thumbnailCache = thumbnailCache,
                    onSelectItem = onSelectItem,
                    emptyTitle = emptyTitle,
                    emptyIcon = if (uiState.searchQuery.isNotBlank()) Icons.Rounded.Search else Icons.Rounded.Image,
                )
            }
        }
    }
}

@Composable
private fun PhotosOgSegmentedTabs(
    selectedTab: PhotosTab,
    palette: PhotosOgPalette,
    onSelectTab: (PhotosTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(15.dp),
        color = palette.secondary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tab in PhotosTab.entries) {
                val active = tab == selectedTab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (active) palette.fg else Color.Transparent)
                        .photoButton(tab.label)
                        .clickable { onSelectTab(tab) }
                        .semantics {
                            selected = active
                            role = Role.Tab
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
                        color = if (active) palette.bg else palette.muted,
                        fontSize = 14.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotosAccessPromptRow(
    label: String,
    contentDesc: String,
    palette: PhotosOgPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .height(50.dp)
            .semantics {
                contentDescription = contentDesc
                role = Role.Button
            },
        shape = RoundedCornerShape(16.dp),
        color = palette.secondary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Image,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(21.dp),
            )
            Text(
                text = label,
                color = palette.fg,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = palette.muted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun PhotosOgSearchPill(
    query: String,
    placeholder: String,
    palette: PhotosOgPalette,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    var laidOutText by remember { mutableStateOf<String?>(null) }
    Surface(
        modifier = modifier.heightIn(min = 48.dp),
        shape = CircleShape,
        color = palette.secondary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = palette.muted,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = palette.muted,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    onTextLayout = { laidOutText = it.layoutInput.text.text },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.fg,
                        fontSize = 15.sp,
                        fontFamily = FontFamily.SansSerif,
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth()
                        .semantics { contentDescription = placeholder }
                        .then(if (laidOutText == query) Modifier.photoTarget(PhotoTarget.Field(query)) else Modifier),
                )
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.photoButton(CLEAR_SEARCH_LABEL).size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = CLEAR_SEARCH_LABEL,
                    tint = palette.muted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun PhotosOgEmptyState(
    icon: ImageVector,
    title: String,
    palette: PhotosOgPalette,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(bottom = PHOTOS_ASK_ALPHA_DOCK_CLEARANCE)
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(bottom = 56.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.muted,
                modifier = Modifier.size(34.dp),
            )
            Text(
                text = title,
                color = palette.muted,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PhotoGrid(
    items: List<PhotoItem>,
    grouped: Boolean,
    palette: PhotosOgPalette,
    thumbnailCache: PhotoThumbnailCache,
    onSelectItem: (PhotoItem) -> Unit,
    emptyTitle: String,
    emptyIcon: ImageVector,
) {
    if (items.isEmpty()) {
        PhotosOgEmptyState(
            icon = emptyIcon,
            title = emptyTitle,
            palette = palette,
        )
        return
    }
    val groups = remember(items, grouped) {
        if (grouped) PhotosOrganizer.groupByDate(items) else listOf(PhotosDateGroup("", items))
    }

    val grid = rememberLazyGridState()
    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Fixed(3),
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(bottom = PHOTOS_ASK_ALPHA_DOCK_CLEARANCE + 16.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        var start = 0
        var headers = 0
        for (group in groups) {
            val offset = start
            start += group.items.size
            if (group.label.isNotEmpty()) {
                headers++
                item(
                    key = "header_${group.label}",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = group.label,
                            color = palette.fg,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = group.items.size.toString(),
                            color = palette.muted,
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }
                }
            }
            val gridOffset = offset + headers
            itemsIndexed(
                items = group.items,
                key = { _, item -> item.uriString },
            ) { index, item ->
                key(item) {
                    PhotoGridTile(
                        position = offset + index + 1,
                        current = { grid.showsItem(item.uriString, gridOffset + index) },
                        item = item,
                        palette = palette,
                        thumbnailCache = thumbnailCache,
                        onClick = { onSelectItem(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoGridTile(
    position: Int,
    current: () -> Boolean,
    item: PhotoItem,
    palette: PhotosOgPalette,
    thumbnailCache: PhotoThumbnailCache,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(
        initialValue = thumbnailCache.getCached(item, 360),
        key1 = item.uriString,
    ) {
        if (value == null) {
            value = thumbnailCache.loadThumbnail(context, item, 360)
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(palette.secondary)
            .then(if (bitmap != null) Modifier.photoTarget(PhotoTarget.Item(position, item.uriString), current = current) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = item.displayName },
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (item.kind == MediaKind.VIDEO) Icons.Rounded.Videocam else Icons.Rounded.Image,
                    contentDescription = null,
                    tint = palette.muted.copy(alpha = 0.55f),
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        if (item.kind == MediaKind.VIDEO) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp),
            ) {
                Text(
                    text = PhotosOrganizer.formatDuration(item.durationMs),
                    color = Color.White,
                    style = TextStyle(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun AlbumsGrid(
    albums: List<PhotoAlbum>,
    emptyTitle: String,
    palette: PhotosOgPalette,
    thumbnailCache: PhotoThumbnailCache,
    onOpenAlbum: (String) -> Unit,
) {
    if (albums.isEmpty()) {
        PhotosOgEmptyState(
            icon = Icons.Rounded.FolderOpen,
            title = emptyTitle,
            palette = palette,
        )
        return
    }
    val grid = rememberLazyGridState()
    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Fixed(2),
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 4.dp,
            bottom = PHOTOS_ASK_ALPHA_DOCK_CLEARANCE + 16.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        itemsIndexed(albums, key = { _, album -> album.bucketId }) { index, album ->
            key(album.coverItem) {
                AlbumTile(
                    position = index + 1,
                    current = { grid.showsItem(album.bucketId, index) },
                    album = album,
                    palette = palette,
                    thumbnailCache = thumbnailCache,
                    onClick = { onOpenAlbum(album.bucketId) },
                )
            }
        }
    }
}

@Composable
private fun AlbumTile(
    position: Int,
    current: () -> Boolean,
    album: PhotoAlbum,
    palette: PhotosOgPalette,
    thumbnailCache: PhotoThumbnailCache,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val cover by produceState<Bitmap?>(
        initialValue = thumbnailCache.getCached(album.coverItem, 480),
        key1 = album.coverItem.uriString,
    ) {
        if (value == null) {
            value = thumbnailCache.loadThumbnail(context, album.coverItem, 480)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .photoTarget(PhotoTarget.Album(position, album.bucketId), current = current)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.secondary),
        ) {
            if (cover != null) {
                Image(
                    bitmap = cover!!.asImageBitmap(),
                    contentDescription = album.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = palette.muted,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
        }
        Column(modifier = Modifier.padding(horizontal = 2.dp)) {
            Text(
                text = album.name,
                color = palette.fg,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (album.itemCount == 1) "1 item" else "${album.itemCount} items",
                color = palette.muted,
                style = TextStyle(
                    fontSize = 13.sp,
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhotoViewerScreen(
    item: PhotoItem,
    libraryItem: Boolean,
    allVisible: List<PhotoItem>,
    thumbnailCache: PhotoThumbnailCache,
    isInfoOpen: Boolean,
    exif: PhotoExifMetadata?,
    isLoadingExif: Boolean,
    statusMessage: String?,
    onClose: () -> Unit,
    onStep: (Int) -> Unit,
    onShare: () -> Unit,
    onAskAlpha: (Bitmap) -> Unit,
    onOpenInfo: () -> Unit,
    onCloseInfo: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val currentIndex = allVisible.indexOfFirst { it.uriString == item.uriString }
    val hasPrev = currentIndex > 0
    val hasNext = currentIndex >= 0 && currentIndex < allVisible.lastIndex

    var scale by remember(item.uriString) { mutableFloatStateOf(1f) }
    var offset by remember(item.uriString) { mutableStateOf(Offset.Zero) }
    var chromeVisible by remember(item.uriString) { mutableStateOf(true) }

    var loadFailed by remember(item) { mutableStateOf(false) }
    var videoDecoded by remember(item) { mutableStateOf(false) }
    val fullBitmap by produceState<Bitmap?>(
        initialValue = thumbnailCache.getCached(item, 2048),
        key1 = item,
    ) {
        if (item.kind == MediaKind.IMAGE) {
            val decoded = thumbnailCache.loadFullImage(context, item, 2048)
            if (decoded != null) value = decoded else loadFailed = true
        }
    }
    val decoded = if (item.kind == MediaKind.VIDEO) videoDecoded else fullBitmap != null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ViewerBlack),
    ) {
        if (item.kind == MediaKind.VIDEO) {
            NativeVideoPlayer(
                item = item,
                onDecoded = { videoDecoded = it },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics {
                        contentDescription = item.displayName
                        if (decoded) customActions = listOf(
                            CustomAccessibilityAction(if (chromeVisible) "Hide controls" else "Show controls") {
                                chromeVisible = !chromeVisible
                                true
                            },
                            CustomAccessibilityAction(if (scale > 1f) "Reset zoom" else "Zoom in") {
                                scale = if (scale > 1f) 1f else 2.5f
                                offset = Offset.Zero
                                true
                            },
                        )
                    }
                    .pointerInput(item, decoded) {
                        if (!decoded) return@pointerInput
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 8f)
                            scale = nextScale
                            if (nextScale <= 1.01f) {
                                offset = Offset.Zero
                            } else {
                                val maxX = (size.width * (nextScale - 1f)) / 2f
                                val maxY = (size.height * (nextScale - 1f)) / 2f
                                offset = Offset(
                                    x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                                    y = (offset.y + pan.y).coerceIn(-maxY, maxY),
                                )
                            }
                        }
                    }
                    .pointerInput(item, decoded) {
                        if (!decoded) return@pointerInput
                        detectTapGestures(
                            onTap = { chromeVisible = !chromeVisible },
                            onDoubleTap = {
                                if (scale > 1.2f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                    offset = Offset.Zero
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (fullBitmap != null) {
                    Image(
                        bitmap = fullBitmap!!.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .photoTarget(PhotoTarget.Decoded(item))
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ),
                    )
                } else if (loadFailed) {
                    Text("Could not open this image.", color = ViewerForeground)
                } else {
                    CircularProgressIndicator(
                        color = ViewerForeground,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (hasPrev) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 12.dp)
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(ViewerBlack.copy(alpha = 0.55f))
                            .then(if (chromeVisible) Modifier.photoButton(PHOTOS_PREVIOUS_LABEL) else Modifier)
                            .clickable { onStep(-1) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = PHOTOS_PREVIOUS_LABEL,
                            tint = ViewerForeground,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                if (hasNext) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 12.dp)
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(ViewerBlack.copy(alpha = 0.55f))
                            .then(if (chromeVisible) Modifier.photoButton(PHOTOS_NEXT_LABEL) else Modifier)
                            .clickable { onStep(1) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = PHOTOS_NEXT_LABEL,
                            tint = ViewerForeground,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(ViewerBlack.copy(alpha = 0.72f), Color.Transparent),
                            ),
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose, modifier = if (chromeVisible) Modifier.photoButton(item.closeLabel) else Modifier) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = item.closeLabel,
                            tint = ViewerForeground,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.displayName,
                            color = ViewerForeground,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subtitle = buildString {
                            append(PhotosOrganizer.formatDateTime(item.dateTakenMs))
                            if (currentIndex >= 0 && allVisible.size > 1) {
                                append("  |  ${currentIndex + 1} / ${allVisible.size}")
                            }
                        }
                        Text(
                            text = subtitle,
                            color = ViewerMuted,
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (libraryItem) IconButton(
                        onClick = onOpenInfo,
                        enabled = decoded,
                        modifier = if (chromeVisible && decoded) Modifier.photoButton(item.infoLabel) else Modifier,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = item.infoLabel,
                            tint = ViewerForeground,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                if (libraryItem && decoded) Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Transparent,
                                0.35f to ViewerBlack.copy(alpha = 0.62f),
                                1.0f to ViewerBlack.copy(alpha = 0.94f),
                            ),
                        )
                        .navigationBarsPadding()
                        .padding(top = 24.dp, bottom = PHOTOS_ASK_ALPHA_DOCK_CLEARANCE)
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.kind == MediaKind.IMAGE) fullBitmap?.let { image ->
                        ViewerActionIcon(
                            icon = Icons.Rounded.AutoAwesome,
                            label = "Ask Alpha",
                            modifier = Modifier.weight(1f),
                            onClick = { if (chromeVisible) onAskAlpha(image) },
                        )
                    }
                    ViewerActionIcon(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.Share,
                        label = PHOTOS_SHARE_LABEL,
                        onClick = onShare,
                    )
                    ViewerActionIcon(
                        icon = Icons.Rounded.Info,
                        label = "Info",
                        modifier = Modifier.weight(1f).then(if (chromeVisible) Modifier.photoButton("Info") else Modifier),
                        onClick = onOpenInfo,
                    )
                    ViewerActionIcon(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.DeleteOutline,
                        label = PHOTOS_DELETE_LABEL,
                        onClick = onDelete,
                    )
                }
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Surface(
                shape = CircleShape,
                color = ViewerSheetDark.copy(alpha = 0.92f),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 68.dp),
            ) {
                Text(
                    text = statusMessage,
                    color = ViewerForeground,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }

    if (isInfoOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onCloseInfo,
            sheetState = sheetState,
            containerColor = ViewerSheetDark,
            contentColor = ViewerForeground,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            PhotoInfoSheetContent(
                onClose = onCloseInfo,
                item = item,
                exif = exif,
                isLoading = isLoadingExif,
            )
        }
    }
}

@Composable
private fun ViewerActionIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = ViewerForeground,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            color = ViewerForeground.copy(alpha = 0.80f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun NativeVideoPlayer(
    item: PhotoItem,
    onDecoded: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uriString = item.uriString
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var playbackFailed by remember(uriString) { mutableStateOf(false) }
    var videoViewRef by remember(uriString) { mutableStateOf<VideoView?>(null) }
    var mediaPlayerRef by remember(uriString) { mutableStateOf<MediaPlayer?>(null) }
    var seeks by remember(uriString) { mutableStateOf<VideoSeeks?>(null) }
    var isPlaying by remember(uriString) { mutableStateOf(false) }
    var isMuted by remember(uriString) { mutableStateOf(false) }
    var positionMs by remember(uriString) { mutableIntStateOf(0) }
    var durationMs by remember(uriString) { mutableIntStateOf(0) }

    LaunchedEffect(uriString, isPlaying) {
        while (isPlaying) {
            val view = videoViewRef
            if (view != null) {
                positionMs = runCatching { view.currentPosition }.getOrDefault(positionMs)
                durationMs = runCatching { view.duration }.getOrDefault(durationMs).coerceAtLeast(durationMs)
            }
            delay(250L)
        }
    }

    DisposableEffect(uriString, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                seeks?.retire()
                runCatching { videoViewRef?.pause() }
                isPlaying = false
            }
            if (event == Lifecycle.Event.ON_RESUME && !isPlaying) {
                runCatching { mediaPlayerRef?.currentPosition }.getOrNull()?.let { positionMs = it }
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            seeks = null
            runCatching { mediaPlayerRef?.setOnSeekCompleteListener(null) }
            videoViewRef?.apply {
                setOnPreparedListener(null)
                setOnCompletionListener(null)
                setOnErrorListener(null)
                runCatching { stopPlayback() }
            }
            videoViewRef = null
            mediaPlayerRef = null
        }
    }

    if (playbackFailed) {
        Box(modifier.background(ViewerBlack), contentAlignment = Alignment.Center) {
            Text("Could not play this video.", color = ViewerForeground)
        }
        return
    }

    val ready = seeks
    Box(modifier = modifier.background(ViewerBlack)) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    fun fail() {
                        seeks = null
                        mediaPlayerRef = null
                        playbackFailed = true
                        isPlaying = false
                        onDecoded(false)
                    }
                    setOnPreparedListener { mp ->
                        if (videoViewRef !== this || playbackFailed) return@setOnPreparedListener
                        seeks = null
                        isPlaying = false
                        onDecoded(false)
                        mediaPlayerRef = mp
                        val duration = runCatching { mp.duration }.getOrDefault(0)
                        if (duration <= 0) {
                            fail()
                            return@setOnPreparedListener
                        }
                        durationMs = duration
                        val session = VideoSeeks(
                            uri = uriString,
                            durationMs = duration,
                            pausedPosition = {
                                if (mediaPlayerRef !== mp || videoViewRef !== this || isPlaying || playbackFailed ||
                                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !isAttachedToWindow
                                ) null else runCatching {
                                    if (mp.isPlaying || mp.duration != duration) null else mp.currentPosition
                                }.getOrNull()
                            },
                            write = { ms -> mp.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) },
                            show = { positionMs = it },
                        )
                        mp.setOnSeekCompleteListener { player ->
                            if (player !== mp || mediaPlayerRef !== mp || videoViewRef !== this) return@setOnSeekCompleteListener
                            if (seeks === session) {
                                session.completed()
                            } else if (seeks == null) {
                                val first = runCatching {
                                    check(!mp.isPlaying && mp.videoWidth > 0 && mp.videoHeight > 0)
                                    mp.currentPosition.takeIf { it in 0..duration }
                                }.getOrNull()
                                if (first == null) {
                                    fail()
                                } else {
                                    positionMs = first
                                    seeks = session
                                    onDecoded(true)
                                }
                            }
                        }
                        runCatching {
                            pause()
                            mp.isLooping = false
                            val volume = if (isMuted) 0f else 1f
                            mp.setVolume(volume, volume)
                            mp.seekTo(0L, MediaPlayer.SEEK_CLOSEST)
                        }.onFailure { fail() }
                    }
                    setOnErrorListener { player, _, _ ->
                        if (videoViewRef === this && (mediaPlayerRef == null || mediaPlayerRef === player)) fail()
                        true
                    }
                    setOnCompletionListener { player ->
                        if (mediaPlayerRef !== player || videoViewRef !== this) return@setOnCompletionListener
                        seeks?.retire()
                        isPlaying = false
                        positionMs = durationMs
                    }
                    videoViewRef = this
                    setVideoURI(uriString.toUri())
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center)
                .then(if (ready == null) Modifier else Modifier.photoTarget(PhotoTarget.Decoded(item, ready)) {
                    val view = videoViewRef
                    seeks === ready && view != null && view.isAttachedToWindow && view.holder.surface.isValid &&
                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                        runCatching { mediaPlayerRef?.isPlaying == isPlaying }.getOrDefault(false)
                }),
        )

        if (ready == null) {
            CircularProgressIndicator(color = ViewerForeground, modifier = Modifier.align(Alignment.Center).size(28.dp))
        }

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = PHOTOS_ASK_ALPHA_DOCK_CLEARANCE + 76.dp),
            shape = CircleShape,
            color = ViewerSheetDark.copy(alpha = 0.88f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val playing = isPlaying
                val playbackLabel = if (playing) "Pause" else "Play"
                val togglePlayback: () -> Boolean = toggle@{
                    val view = videoViewRef ?: return@toggle false
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@toggle false
                    if (ready == null || seeks !== ready || playing != isPlaying || playing != view.isPlaying) return@toggle false
                    ready.retire()
                    if (playing) {
                        view.pause()
                        positionMs = view.currentPosition
                    } else {
                        if (positionMs >= durationMs && durationMs > 0) {
                            seeks?.seek(0)
                        }
                        view.start()
                    }
                    isPlaying = view.isPlaying
                    isPlaying != playing
                }
                IconButton(
                    onClick = { togglePlayback() },
                    enabled = ready != null,
                    modifier = if (ready == null) Modifier
                        else Modifier.photoTarget(PhotoTarget.Playback(ready, playbackLabel), togglePlayback) { isPlaying == playing },
                ) {
                    Icon(
                        imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = playbackLabel,
                        tint = ViewerForeground,
                    )
                }

                Text(
                    text = PhotosOrganizer.formatDuration(positionMs.toLong()),
                    color = ViewerMuted,
                    style = TextStyle(fontSize = 12.sp, fontFeatureSettings = "tnum"),
                )

                val thumb = if (playing) null else seeks?.target(positionMs)
                Slider(
                    value = if (durationMs > 0) positionMs.toFloat() / durationMs.toFloat() else 0f,
                    enabled = seeks != null && durationMs > 0,
                    onValueChange = { fraction -> seeks?.seek((fraction * durationMs).toInt()) },
                    colors = SliderDefaults.colors(
                        thumbColor = ViewerForeground,
                        activeTrackColor = ViewerForeground,
                        inactiveTrackColor = ViewerDividerDark,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = PHOTOS_POSITION_LABEL }
                        .then(if (thumb == null) Modifier else Modifier.photoTarget(thumb))
                        .padding(horizontal = 8.dp),
                )

                Text(
                    text = PhotosOrganizer.formatDuration(durationMs.toLong()),
                    color = ViewerMuted,
                    style = TextStyle(fontSize = 12.sp, fontFeatureSettings = "tnum"),
                )

                val muted = isMuted
                val muteLabel = if (muted) "Unmute" else "Mute"
                val toggleMute: () -> Boolean = toggle@{
                    val player = mediaPlayerRef ?: return@toggle false
                    if (ready == null || seeks !== ready || muted != isMuted ||
                        !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    ) return@toggle false
                    val volume = if (muted) 1f else 0f
                    if (runCatching { player.setVolume(volume, volume) }.isFailure) return@toggle false
                    isMuted = !muted
                    true
                }
                IconButton(
                    onClick = { toggleMute() },
                    enabled = ready != null,
                    modifier = if (ready == null) Modifier
                        else Modifier.photoTarget(PhotoTarget.Playback(ready, muteLabel), toggleMute) { isMuted == muted },
                ) {
                    Icon(
                        imageVector = if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = muteLabel,
                        tint = ViewerForeground,
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoInfoSheetContent(
    onClose: () -> Unit,
    item: PhotoItem,
    exif: PhotoExifMetadata?,
    isLoading: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Details",
                style = PhotosDetailTitleStyle,
                color = ViewerForeground,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClose, modifier = Modifier.photoButton(item.closeInfoLabel)) {
                Icon(Icons.Rounded.Close, contentDescription = item.closeInfoLabel)
            }
        }
        HorizontalDivider(color = ViewerDividerDark)

        MetadataRow("File", item.displayName)
        MetadataRow("Date", exif?.dateTimeOriginal ?: PhotosOrganizer.formatDateTime(item.dateTakenMs))
        MetadataRow("Album", item.bucketName)
        MetadataRow("Type", item.mimeType)
        MetadataRow("Size", PhotosOrganizer.formatFileSize(item.sizeBytes))

        if (item.kind == MediaKind.VIDEO && item.durationMs > 0L) {
            MetadataRow("Duration", PhotosOrganizer.formatDuration(item.durationMs))
        }
        val dimensions = exif?.dimensionsLabel
            ?: if (item.width > 0 && item.height > 0) "${item.width} x ${item.height}" else null
        if (dimensions != null) {
            val mp = exif?.megapixelsLabel
            MetadataRow("Dimensions", if (mp != null) "$dimensions ($mp)" else dimensions)
        }
        if (item.relativePath.isNotBlank()) {
            MetadataRow("Location", item.relativePath)
        }

        if (isLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(vertical = 8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = ViewerForeground,
                )
                Text("Reading details...", color = ViewerMuted, fontSize = 13.sp)
            }
        } else if (exif != null) {
            exif.cameraSummary?.let { MetadataRow("Camera", it) }
            val exposureParts = listOfNotNull(exif.aperture, exif.shutterSpeed, exif.iso, exif.focalLength)
            if (exposureParts.isNotEmpty()) {
                MetadataRow("Exposure", exposureParts.joinToString("  |  "))
            }
            exif.gpsSummary?.let { MetadataRow("GPS", it) }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun MetadataRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = ViewerMuted,
        )
        Text(
            text = value,
            style = TextStyle(
                fontSize = 15.sp,
                color = ViewerForeground,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

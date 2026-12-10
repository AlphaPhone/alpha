package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import android.graphics.Bitmap
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

private val AlphaBlueFill = Color(0xFF0000FF)
private val AlphaBlueAccent = Color(0xFFFFFFFF)
private val ViewerBlack = Color(0xFF000000)
private val ViewerObsidian = Color(0xFF0B0B0B)
private val ViewerPanel = Color(0xFF141414)
private val ViewerBorder = Color(0xFF262626)
private val ViewerForeground = Color(0xFFFFFFFF)
private val ViewerMuted = Color(0xFF8F8F8F)

@Composable
fun PhotosScreen(
    uiState: PhotosUiState,
    thumbnailCache: PhotoThumbnailCache,
    pendingConfirmDeleteItem: PhotoItem?,
    onSelectTab: (PhotosTab) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onCloseAlbum: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectItem: (PhotoItem) -> Unit,
    onCloseViewer: () -> Unit,
    onStepViewer: (Int) -> Unit,
    onShare: (PhotoItem) -> Unit,
    onAskAlpha: (PhotoItem) -> Unit,
    onOpenInfo: (PhotoItem) -> Unit,
    onCloseInfo: () -> Unit,
    onRequestDelete: (PhotoItem) -> Unit,
    onConfirmLegacyDelete: (PhotoItem) -> Unit,
    onDismissLegacyDelete: () -> Unit,
    onOpenCamera: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismissStatus: () -> Unit,
) {
    LaunchedEffect(uiState.statusMessage) {
        if (uiState.statusMessage != null) {
            delay(2_200L)
            onDismissStatus()
        }
    }

    val activeViewer = uiState.activeViewerItem
    if (activeViewer != null) {
        PhotoViewerScreen(
            item = activeViewer,
            allVisible = uiState.visibleItems,
            thumbnailCache = thumbnailCache,
            isInfoOpen = uiState.isInfoSheetOpen,
            exif = uiState.activeExif,
            isLoadingExif = uiState.isLoadingExif,
            statusMessage = uiState.statusMessage,
            onClose = onCloseViewer,
            onStep = onStepViewer,
            onShare = { onShare(activeViewer) },
            onAskAlpha = { onAskAlpha(activeViewer) },
            onOpenInfo = { onOpenInfo(activeViewer) },
            onCloseInfo = onCloseInfo,
            onDelete = { onRequestDelete(activeViewer) },
        )
    } else if (uiState.permissionState == PhotosPermissionState.DENIED) {
        PhotosPermissionView(
            permanentlyDenied = uiState.permissionPermanentlyDenied,
            onRequestPermissions = onRequestPermissions,
            onOpenAppSettings = onOpenAppSettings,
        )
    } else {
        PhotosGalleryScaffold(
            uiState = uiState,
            thumbnailCache = thumbnailCache,
            onSelectTab = onSelectTab,
            onOpenAlbum = onOpenAlbum,
            onCloseAlbum = onCloseAlbum,
            onSearchChange = onSearchChange,
            onSelectItem = onSelectItem,
            onOpenCamera = onOpenCamera,
            onRequestPermissions = onRequestPermissions,
        )
    }

    if (pendingConfirmDeleteItem != null) {
        AlertDialog(
            onDismissRequest = onDismissLegacyDelete,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text("Delete item?") },
            text = { Text("Remove ${pendingConfirmDeleteItem.displayName} from your device library?") },
            confirmButton = {
                TextButton(onClick = { onConfirmLegacyDelete(pendingConfirmDeleteItem) }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissLegacyDelete) {
                    Text("Cancel")
                }
            },
        )
    }
}

internal val PHOTOS_ASK_ALPHA_DOCK_CLEARANCE = 96.dp

@Composable
private fun PhotosGalleryScaffold(
    uiState: PhotosUiState,
    thumbnailCache: PhotoThumbnailCache,
    onSelectTab: (PhotosTab) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onCloseAlbum: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectItem: (PhotoItem) -> Unit,
    onOpenCamera: () -> Unit,
    onRequestPermissions: () -> Unit,
) {
    val surfaceColor = MaterialTheme.colorScheme.background
    val cardColor = MaterialTheme.colorScheme.surfaceContainerLow
    val borderColor = MaterialTheme.colorScheme.outlineVariant

    Scaffold(
        containerColor = surfaceColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (!uiState.isPickMode) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(surfaceColor)
                        .navigationBarsPadding()
                        .padding(bottom = PHOTOS_ASK_ALPHA_DOCK_CLEARANCE),
                ) {
                    HorizontalDivider(color = borderColor, thickness = 1.dp)
                    NavigationBar(
                        containerColor = cardColor,
                        tonalElevation = 0.dp,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                    ) {
                        for (tab in PhotosTab.entries) {
                            val selected = uiState.selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { onSelectTab(tab) },
                                icon = {
                                    Icon(
                                        imageVector = when (tab) {
                                            PhotosTab.ALL -> Icons.Rounded.PhotoLibrary
                                            PhotosTab.ALBUMS -> Icons.Rounded.FolderCopy
                                            PhotosTab.VIDEOS -> Icons.Rounded.Videocam
                                        },
                                        contentDescription = tab.label,
                                    )
                                },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    if (uiState.selectedAlbumId != null) {
                        IconButton(onClick = onCloseAlbum) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = PHOTOS_BACK_ALBUM_LABEL,
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Text(
                        text = when {
                            uiState.isPickMode -> "Select a photo"
                            uiState.selectedAlbumName != null -> uiState.selectedAlbumName.orEmpty()
                            uiState.selectedTab == PhotosTab.ALBUMS -> "Albums"
                            uiState.selectedTab == PhotosTab.VIDEOS -> "Videos"
                            else -> "Photos"
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!uiState.isPickMode) {
                    Surface(
                        onClick = onOpenCamera,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, borderColor),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PhotoCamera,
                                contentDescription = PHOTOS_OPEN_CAMERA_LABEL,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            MaterialPillSearchBar(
                query = uiState.searchQuery,
                onQueryChange = onSearchChange,
                placeholder = PHOTOS_SEARCH_LABEL,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            if (uiState.permissionState == PhotosPermissionState.PARTIAL) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, borderColor),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Showing selected photos only",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRequestPermissions) {
                            Text("Manage", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            uiState.statusMessage?.let { status ->
                Surface(
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, borderColor),
                ) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            when {
                uiState.isLoadingLibrary && uiState.items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                uiState.selectedTab == PhotosTab.ALBUMS && uiState.selectedAlbumId == null -> {
                    AlbumsGrid(
                        albums = uiState.albums,
                        thumbnailCache = thumbnailCache,
                        onOpenAlbum = onOpenAlbum,
                    )
                }
                else -> {
                    PhotoGrid(
                        items = uiState.visibleItems,
                        thumbnailCache = thumbnailCache,
                        onSelectItem = onSelectItem,
                        emptyTitle = if (uiState.selectedTab == PhotosTab.VIDEOS) "No videos found" else "No photos yet",
                        emptyBody = if (uiState.searchQuery.isNotBlank()) {
                            "Try a different filename or album search."
                        } else {
                            "Capture with Camera or save images to see them here."
                        },
                        onOpenCamera = onOpenCamera,
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoGrid(
    items: List<PhotoItem>,
    thumbnailCache: PhotoThumbnailCache,
    onSelectItem: (PhotoItem) -> Unit,
    emptyTitle: String,
    emptyBody: String,
    onOpenCamera: () -> Unit,
) {
    if (items.isEmpty()) {
        PhotosEmptyState(
            title = emptyTitle,
            body = emptyBody,
            onOpenCamera = onOpenCamera,
        )
        return
    }
    val groups = remember(items) { PhotosOrganizer.groupByDate(items) }

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 104.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (group in groups) {
            item(
                key = "header_${group.label}",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Text(
                    text = group.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
            items(
                items = group.items,
                key = { it.uriString },
            ) { item ->
                PhotoGridTile(
                    item = item,
                    thumbnailCache = thumbnailCache,
                    onClick = { onSelectItem(item) },
                )
            }
        }
    }
}

@Composable
private fun PhotoGridTile(
    item: PhotoItem,
    thumbnailCache: PhotoThumbnailCache,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(
        initialValue = thumbnailCache.getCached(item.uriString, 360),
        key1 = item.uriString,
    ) {
        if (value == null) {
            value = thumbnailCache.loadThumbnail(context, item.uriString, 360)
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onClick),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = item.displayName,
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
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(26.dp),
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
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = PhotosOrganizer.formatDuration(item.durationMs),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumsGrid(
    albums: List<PhotoAlbum>,
    thumbnailCache: PhotoThumbnailCache,
    onOpenAlbum: (String) -> Unit,
) {
    if (albums.isEmpty()) {
        PhotosEmptyState(
            title = "No albums found",
            body = "Photos and videos grouped by folder will appear here.",
            onOpenCamera = null,
        )
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 104.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(albums, key = { it.bucketId }) { album ->
            AlbumCard(
                album = album,
                thumbnailCache = thumbnailCache,
                onClick = { onOpenAlbum(album.bucketId) },
            )
        }
    }
}

@Composable
private fun AlbumCard(
    album: PhotoAlbum,
    thumbnailCache: PhotoThumbnailCache,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val cover by produceState<Bitmap?>(
        initialValue = thumbnailCache.getCached(album.coverItem.uriString, 480),
        key1 = album.coverItem.uriString,
    ) {
        if (value == null) {
            value = thumbnailCache.loadThumbnail(context, album.coverItem.uriString, 480)
        }
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.1f)
                    .background(MaterialTheme.colorScheme.surfaceContainer),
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
                            imageVector = Icons.Rounded.FolderCopy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
            }
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    text = album.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (album.itemCount == 1) "1 item" else "${album.itemCount} items",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhotoViewerScreen(
    item: PhotoItem,
    allVisible: List<PhotoItem>,
    thumbnailCache: PhotoThumbnailCache,
    isInfoOpen: Boolean,
    exif: PhotoExifMetadata?,
    isLoadingExif: Boolean,
    statusMessage: String?,
    onClose: () -> Unit,
    onStep: (Int) -> Unit,
    onShare: () -> Unit,
    onAskAlpha: () -> Unit,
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

    val fullBitmap by produceState<Bitmap?>(
        initialValue = thumbnailCache.getCached(item.uriString, 2048)
            ?: thumbnailCache.getCached(item.uriString, 360),
        key1 = item.uriString,
    ) {
        if (item.kind == MediaKind.IMAGE) {
            value = thumbnailCache.loadFullImage(context, item.uriString, 2048)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ViewerBlack),
    ) {
        if (item.kind == MediaKind.VIDEO) {
            NativeVideoPlayer(
                uriString = item.uriString,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(item.uriString) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 5f)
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
                    .pointerInput(item.uriString) {
                        detectTapGestures(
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
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ),
                    )
                } else {
                    CircularProgressIndicator(color = AlphaBlueAccent)
                }
            }
        }

        if (hasPrev) {
            Surface(
                onClick = { onStep(-1) },
                shape = CircleShape,
                color = ViewerObsidian.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, ViewerBorder),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 12.dp)
                    .size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronLeft,
                        contentDescription = PHOTOS_PREVIOUS_LABEL,
                        tint = ViewerForeground,
                    )
                }
            }
        }

        if (hasNext) {
            Surface(
                onClick = { onStep(1) },
                shape = CircleShape,
                color = ViewerObsidian.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, ViewerBorder),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp)
                    .size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = PHOTOS_NEXT_LABEL,
                        tint = ViewerForeground,
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(ViewerBlack.copy(alpha = 0.78f))
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = PHOTOS_CLOSE_VIEWER_LABEL,
                    tint = ViewerForeground,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    color = ViewerForeground,
                    style = MaterialTheme.typography.titleSmall,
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
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onOpenInfo) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = PHOTOS_INFO_LABEL,
                    tint = ViewerForeground,
                )
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Surface(
                shape = CircleShape,
                color = ViewerPanel.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, ViewerBorder),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 74.dp),
            ) {
                Text(
                    text = statusMessage,
                    color = ViewerForeground,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            color = ViewerObsidian.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, ViewerBorder),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = PHOTOS_ASK_ALPHA_DOCK_CLEARANCE)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ViewerActionIcon(
                    icon = Icons.Rounded.Share,
                    label = PHOTOS_SHARE_LABEL,
                    onClick = onShare,
                )
                if (item.kind == MediaKind.IMAGE) {
                    Button(
                        onClick = onAskAlpha,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaBlueFill,
                            contentColor = ViewerForeground,
                        ),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        modifier = Modifier.height(44.dp),
                    ) {
                        Icon(
                            painter = painterResource(id = ai.alphacompute.nativeui.R.drawable.ic_alpha_starburst),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Ask Alpha",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                ViewerActionIcon(
                    icon = Icons.Rounded.Info,
                    label = "Info",
                    onClick = onOpenInfo,
                )
                ViewerActionIcon(
                    icon = Icons.Rounded.DeleteOutline,
                    label = PHOTOS_DELETE_LABEL,
                    onClick = onDelete,
                )
            }
        }
    }

    if (isInfoOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onCloseInfo,
            sheetState = sheetState,
            containerColor = ViewerPanel,
            contentColor = ViewerForeground,
        ) {
            PhotoInfoSheetContent(
                item = item,
                exif = exif,
                isLoading = isLoadingExif,
            )
        }
    }
}

@Composable
private fun ViewerActionIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = ViewerForeground,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = ViewerMuted,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun NativeVideoPlayer(
    uriString: String,
    modifier: Modifier = Modifier,
) {
    var videoViewRef by remember(uriString) { mutableStateOf<VideoView?>(null) }
    var mediaPlayerRef by remember(uriString) { mutableStateOf<android.media.MediaPlayer?>(null) }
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

    DisposableEffect(uriString) {
        onDispose {
            runCatching { videoViewRef?.stopPlayback() }
            mediaPlayerRef = null
        }
    }

    Box(modifier = modifier.background(ViewerBlack)) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    setVideoURI(Uri.parse(uriString))
                    setOnPreparedListener { mp ->
                        mediaPlayerRef = mp
                        durationMs = mp.duration.coerceAtLeast(1)
                        mp.isLooping = false
                        start()
                        isPlaying = true
                    }
                    setOnCompletionListener {
                        isPlaying = false
                        positionMs = durationMs
                    }
                    videoViewRef = this
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center),
        )

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 104.dp),
            shape = RoundedCornerShape(18.dp),
            color = ViewerObsidian.copy(alpha = 0.88f),
            border = BorderStroke(1.dp, ViewerBorder),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        val view = videoViewRef ?: return@IconButton
                        if (isPlaying) {
                            view.pause()
                            isPlaying = false
                        } else {
                            if (positionMs >= durationMs && durationMs > 0) {
                                view.seekTo(0)
                                positionMs = 0
                            }
                            view.start()
                            isPlaying = true
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = ViewerForeground,
                    )
                }

                Text(
                    text = PhotosOrganizer.formatDuration(positionMs.toLong()),
                    color = ViewerMuted,
                    style = MaterialTheme.typography.labelSmall,
                )

                Slider(
                    value = if (durationMs > 0) positionMs.toFloat() / durationMs.toFloat() else 0f,
                    onValueChange = { fraction ->
                        val target = (fraction * durationMs).toInt()
                        positionMs = target
                        videoViewRef?.seekTo(target)
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = AlphaBlueAccent,
                        activeTrackColor = AlphaBlueAccent,
                        inactiveTrackColor = ViewerBorder,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp),
                )

                Text(
                    text = PhotosOrganizer.formatDuration(durationMs.toLong()),
                    color = ViewerMuted,
                    style = MaterialTheme.typography.labelSmall,
                )

                IconButton(
                    onClick = {
                        val nextMuted = !isMuted
                        isMuted = nextMuted
                        val vol = if (nextMuted) 0f else 1f
                        runCatching { mediaPlayerRef?.setVolume(vol, vol) }
                    },
                ) {
                    Icon(
                        imageVector = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (isMuted) "Unmute" else "Mute",
                        tint = ViewerForeground,
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoInfoSheetContent(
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
        Text(
            text = "Details",
            style = MaterialTheme.typography.titleLarge,
            color = ViewerForeground,
        )
        HorizontalDivider(color = ViewerBorder)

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
                    color = AlphaBlueAccent,
                )
                Text("Reading EXIF metadata...", color = ViewerMuted, style = MaterialTheme.typography.bodySmall)
            }
        } else if (exif != null) {
            exif.cameraSummary?.let { MetadataRow("Camera", it) }
            val exposureParts = listOfNotNull(exif.aperture, exif.shutterSpeed, exif.iso, exif.focalLength)
            if (exposureParts.isNotEmpty()) {
                MetadataRow("Exposure", exposureParts.joinToString("  |  "))
            }
            exif.gpsSummary?.let { MetadataRow("GPS", it) }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun MetadataRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = ViewerMuted,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = ViewerForeground,
        )
    }
}

@Composable
private fun PhotosEmptyState(
    title: String,
    body: String,
    onOpenCamera: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (onOpenCamera != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = onOpenCamera,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaBlueFill,
                            contentColor = Color.White,
                        ),
                        shape = CircleShape,
                    ) {
                        Text("Open Camera")
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotosPermissionView(
    permanentlyDenied: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp),
                    )
                }

                Text(
                    text = "Photos access needed",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Allow access to view and share your photos and videos.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(4.dp))

                Button(
                    onClick = onRequestPermissions,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaBlueFill,
                        contentColor = Color.White,
                    ),
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(PHOTOS_GRANT_ACCESS_LABEL)
                }

                if (permanentlyDenied) {
                    OutlinedButton(
                        onClick = onOpenAppSettings,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text("Open app settings", color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

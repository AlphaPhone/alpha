package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DirectionsTransit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

@Composable
fun MapsScreen(
    uiState: MapsUiState,
    tileLoader: AndroidMapsTileLoader,
    onSearchQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onClearSearch: () -> Unit,
    onPanAndZoom: (dx: Float, dy: Float, zoomFactor: Float, tileSize: Double) -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onRecenterGps: () -> Unit,
    onLongPressMap: (GeoPoint) -> Unit,
    onSelectPlace: (MapPlace) -> Unit,
    onSelectSavedPlace: (SavedPlaceEntry) -> Unit,
    onSaveSelectedPlace: (SavedPlaceSlot) -> Unit,
    onDeleteSavedPlace: (String) -> Unit,
    onOpenSavedPlaces: () -> Unit,
    onRequestDirections: (TravelMode) -> Unit,
    onStartNavigation: () -> Unit,
    onAdvanceNavigationStep: () -> Unit,
    onStopNavigation: () -> Unit,
    onClearDirections: () -> Unit,
    onCloseSheet: () -> Unit,
    onShareSelectedPlace: () -> Unit,
    onDismissStatus: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val tileStyle = if (isDark) MapTileStyle.DARK else MapTileStyle.LIGHT
    val density = LocalDensity.current
    val renderTileSize = remember(density.density) {
        MapsProjection.BASE_TILE_SIZE * density.density.coerceIn(1f, 3f)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        MapsSlippyCanvas(
            uiState = uiState,
            tileStyle = tileStyle,
            tileLoader = tileLoader,
            renderTileSize = renderTileSize,
            onPanAndZoom = { dx, dy, zoomFactor -> onPanAndZoom(dx, dy, zoomFactor, renderTileSize) },
            onZoomIn = onZoomIn,
            onLongPressMap = onLongPressMap,
            modifier = Modifier.fillMaxSize(),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (uiState.isNavigating && uiState.currentNavigationStep != null) {
                ActiveNavigationBanner(
                    step = uiState.currentNavigationStep!!,
                    stepIndex = uiState.activeStepIndex,
                    totalSteps = uiState.activeRoute?.steps?.size ?: 1,
                    destinationName = uiState.selectedPlace?.name ?: "Destination",
                    onNextStep = onAdvanceNavigationStep,
                    onStop = onStopNavigation,
                )
            } else {
                FloatingSearchBar(
                    query = uiState.searchQuery,
                    isSearching = uiState.isSearching,
                    onQueryChange = onSearchQueryChange,
                    onSubmit = onSubmitSearch,
                    onClear = onClearSearch,
                    onOpenSaved = onOpenSavedPlaces,
                )

                QuickPlacesStrip(
                    homePlace = uiState.homePlace,
                    workPlace = uiState.workPlace,
                    savedCount = uiState.savedPlaces.size,
                    searchSource = uiState.searchSource,
                    onHomeClick = {
                        val home = uiState.homePlace
                        if (home != null) onSelectSavedPlace(home) else onOpenSavedPlaces()
                    },
                    onWorkClick = {
                        val work = uiState.workPlace
                        if (work != null) onSelectSavedPlace(work) else onOpenSavedPlaces()
                    },
                    onSavedClick = onOpenSavedPlaces,
                )
            }

            if (uiState.statusMessage != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceContainerLow.copy(alpha = 0.96f),
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = uiState.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismissStatus, modifier = Modifier.size(26.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FloatingMapControlButton(
                icon = Icons.Rounded.Add,
                contentDescription = "Zoom in",
                highlighted = false,
                onClick = onZoomIn,
            )
            FloatingMapControlButton(
                icon = Icons.Rounded.Remove,
                contentDescription = "Zoom out",
                highlighted = false,
                onClick = onZoomOut,
            )
            Spacer(modifier = Modifier.height(4.dp))
            FloatingMapControlButton(
                icon = Icons.Rounded.MyLocation,
                contentDescription = "Center on my location",
                highlighted = uiState.isFollowingUser,
                onClick = onRecenterGps,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 96.dp),
        ) {
            if (uiState.activeSheet == MapsSheet.NONE) {
                Surface(
                    modifier = Modifier.padding(start = 12.dp, bottom = 10.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = colors.background.copy(alpha = 0.78f),
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                ) {
                    Text(
                        text = uiState.searchAttribution.ifBlank { tileStyle.attribution },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            } else {
                MapsBottomSheetContainer(
                    uiState = uiState,
                    onSelectPlace = onSelectPlace,
                    onSelectSavedPlace = onSelectSavedPlace,
                    onSaveSelectedPlace = onSaveSelectedPlace,
                    onDeleteSavedPlace = onDeleteSavedPlace,
                    onRequestDirections = onRequestDirections,
                    onStartNavigation = onStartNavigation,
                    onStopNavigation = onStopNavigation,
                    onClearDirections = onClearDirections,
                    onCloseSheet = onCloseSheet,
                    onShareSelectedPlace = onShareSelectedPlace,
                )
            }
        }
    }
}

@Composable
private fun MapsSlippyCanvas(
    uiState: MapsUiState,
    tileStyle: MapTileStyle,
    tileLoader: AndroidMapsTileLoader,
    renderTileSize: Double,
    onPanAndZoom: (dx: Float, dy: Float, zoomFactor: Float) -> Unit,
    onZoomIn: () -> Unit,
    onLongPressMap: (GeoPoint) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tileRevision by tileLoader.revision.collectAsState()
    val colors = MaterialTheme.colorScheme
    val routePrimary = Color(0xFF0033FF)
    val routeGlow = Color(0xFF0000FF)
    val gpsDotColor = Color(0xFF0000FF)
    val gpsHaloColor = Color(0xFF0000FF)
    val gridLineColor = colors.outlineVariant.copy(alpha = 0.25f)
    val tileColorFilter = remember(tileStyle) {
        if (tileStyle.applyDarkOledFilter) {
            ColorFilter.colorMatrix(ColorMatrix(MapTileColorFilter.DARK_OLED_MATRIX.copyOf()))
        } else {
            null
        }
    }

    Canvas(
        modifier = modifier
            .pointerInput(renderTileSize) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (pan != Offset.Zero || zoom != 1f) {
                        onPanAndZoom(pan.x, pan.y, zoom)
                    }
                }
            }
            .pointerInput(uiState.cameraCenter, uiState.zoom, renderTileSize) {
                detectTapGestures(
                    onDoubleTap = { onZoomIn() },
                    onLongPress = { offset ->
                        val point = MapsProjection.screenOffsetToLatLng(
                            screenX = offset.x,
                            screenY = offset.y,
                            center = uiState.cameraCenter,
                            zoom = uiState.zoom,
                            viewportWidthPx = size.width.toFloat(),
                            viewportHeightPx = size.height.toFloat(),
                            tileSize = renderTileSize,
                        )
                        onLongPressMap(point)
                    },
                )
            },
    ) {
        val currentRevision = tileRevision
        if (currentRevision < 0L) return@Canvas

        drawRect(color = colors.background)

        val placements = MapsProjection.visibleTiles(
            center = uiState.cameraCenter,
            zoom = uiState.zoom,
            viewportWidthPx = size.width,
            viewportHeightPx = size.height,
            renderTileSize = renderTileSize,
        )

        for (placement in placements) {
            val key = TileCacheKey(style = tileStyle, coord = placement.coord)
            val bitmap = tileLoader.peekBitmap(key)
            val dstLeft = floor(placement.leftPx).toInt()
            val dstTop = floor(placement.topPx).toInt()
            val dstSize = ceil(placement.tileSizePx).toInt() + 1

            if (bitmap != null) {
                drawImage(
                    image = bitmap.asImageBitmap(),
                    dstOffset = IntOffset(dstLeft, dstTop),
                    dstSize = IntSize(dstSize, dstSize),
                    colorFilter = tileColorFilter,
                )
            } else {
                tileLoader.requestTile(key)
                val parentDrawn = drawParentTileFallback(
                    tileLoader = tileLoader,
                    style = tileStyle,
                    coord = placement.coord,
                    dstOffset = IntOffset(dstLeft, dstTop),
                    dstSize = IntSize(dstSize, dstSize),
                    colorFilter = tileColorFilter,
                )
                if (!parentDrawn) {
                    drawRect(
                        color = gridLineColor,
                        topLeft = Offset(placement.leftPx, placement.topPx),
                        size = androidx.compose.ui.geometry.Size(placement.tileSizePx, placement.tileSizePx),
                        style = Stroke(width = 1f),
                    )
                }
            }
        }

        val route = uiState.activeRoute
        if (route != null && route.geometry.size >= 2) {
            val path = Path()
            route.geometry.forEachIndexed { index, pt ->
                val (sx, sy) = MapsProjection.latLngToScreenOffset(
                    point = pt,
                    center = uiState.cameraCenter,
                    zoom = uiState.zoom,
                    viewportWidthPx = size.width,
                    viewportHeightPx = size.height,
                    tileSize = renderTileSize,
                )
                if (index == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            }
            drawPath(
                path = path,
                color = routeGlow.copy(alpha = 0.35f),
                style = Stroke(width = 16f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
                path = path,
                color = routePrimary,
                style = Stroke(width = 8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        uiState.savedPlaces.forEach { saved ->
            val (sx, sy) = MapsProjection.latLngToScreenOffset(
                point = saved.point,
                center = uiState.cameraCenter,
                zoom = uiState.zoom,
                viewportWidthPx = size.width,
                viewportHeightPx = size.height,
                tileSize = renderTileSize,
            )
            if (sx in -40f..(size.width + 40f) && sy in -40f..(size.height + 40f)) {
                drawCircle(color = Color.White, radius = 9f, center = Offset(sx, sy))
                drawCircle(color = Color(0xFF141414), radius = 6.5f, center = Offset(sx, sy))
                drawCircle(color = routePrimary, radius = 4f, center = Offset(sx, sy))
            }
        }

        uiState.searchResults.forEach { place ->
            val (sx, sy) = MapsProjection.latLngToScreenOffset(
                point = place.point,
                center = uiState.cameraCenter,
                zoom = uiState.zoom,
                viewportWidthPx = size.width,
                viewportHeightPx = size.height,
                tileSize = renderTileSize,
            )
            if (sx in -40f..(size.width + 40f) && sy in -40f..(size.height + 40f)) {
                drawCircle(color = Color.White, radius = 11f, center = Offset(sx, sy))
                drawCircle(color = routePrimary, radius = 7.5f, center = Offset(sx, sy))
            }
        }

        val selected = uiState.selectedPlace
        if (selected != null) {
            val (sx, sy) = MapsProjection.latLngToScreenOffset(
                point = selected.point,
                center = uiState.cameraCenter,
                zoom = uiState.zoom,
                viewportWidthPx = size.width,
                viewportHeightPx = size.height,
                tileSize = renderTileSize,
            )
            drawCircle(color = routePrimary.copy(alpha = 0.25f), radius = 26f, center = Offset(sx, sy))
            drawCircle(color = Color.White, radius = 15f, center = Offset(sx, sy))
            drawCircle(color = routeGlow, radius = 10f, center = Offset(sx, sy))
            drawCircle(color = Color.White, radius = 3.5f, center = Offset(sx, sy))
        }

        val userLoc = uiState.userLocation
        if (userLoc != null) {
            val (ux, uy) = MapsProjection.latLngToScreenOffset(
                point = userLoc,
                center = uiState.cameraCenter,
                zoom = uiState.zoom,
                viewportWidthPx = size.width,
                viewportHeightPx = size.height,
                tileSize = renderTileSize,
            )
            drawCircle(color = gpsHaloColor.copy(alpha = 0.24f), radius = 30f, center = Offset(ux, uy))
            drawCircle(color = Color.White, radius = 12f, center = Offset(ux, uy))
            drawCircle(color = gpsDotColor, radius = 8.5f, center = Offset(ux, uy))
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawParentTileFallback(
    tileLoader: AndroidMapsTileLoader,
    style: MapTileStyle,
    coord: TileCoord,
    dstOffset: IntOffset,
    dstSize: IntSize,
    colorFilter: ColorFilter?,
): Boolean {
    if (coord.z <= MapsProjection.MIN_ZOOM.toInt()) return false
    val parentCoord = TileCoord(z = coord.z - 1, x = coord.x / 2, y = coord.y / 2)
    val parentBitmap = tileLoader.peekBitmap(TileCacheKey(style, parentCoord)) ?: return false
    val halfW = parentBitmap.width / 2
    val halfH = parentBitmap.height / 2
    val srcX = if (coord.x % 2 == 0) 0 else halfW
    val srcY = if (coord.y % 2 == 0) 0 else halfH
    drawImage(
        image = parentBitmap.asImageBitmap(),
        srcOffset = IntOffset(srcX, srcY),
        srcSize = IntSize(halfW, halfH),
        dstOffset = dstOffset,
        dstSize = dstSize,
        colorFilter = colorFilter,
    )
    return true
}

@Composable
private fun FloatingSearchBar(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onOpenSaved: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = CircleShape,
        color = colors.surfaceContainerLow.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isSearching) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.primary,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "Search",
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = MAPS_SEARCH_LABEL,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            focusManager.clearFocus()
                            onSubmit()
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (query.isNotEmpty()) {
                IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                IconButton(onClick = onOpenSaved, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Bookmark,
                        contentDescription = "Saved places",
                        tint = colors.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickPlacesStrip(
    homePlace: SavedPlaceEntry?,
    workPlace: SavedPlaceEntry?,
    savedCount: Int,
    searchSource: MapsDataSource?,
    onHomeClick: () -> Unit,
    onWorkClick: () -> Unit,
    onSavedClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MapQuickChip(
            icon = Icons.Rounded.Home,
            label = homePlace?.let { "Home" } ?: "Set Home",
            active = homePlace != null,
            onClick = onHomeClick,
        )
        MapQuickChip(
            icon = Icons.Rounded.Work,
            label = workPlace?.let { "Work" } ?: "Set Work",
            active = workPlace != null,
            onClick = onWorkClick,
        )
        MapQuickChip(
            icon = Icons.Rounded.Star,
            label = "Saved ($savedCount)",
            active = savedCount > 0,
            onClick = onSavedClick,
        )
        if (searchSource != null) {
            MapQuickChip(
                icon = Icons.Rounded.Place,
                label = searchSource.label,
                active = true,
                onClick = {},
            )
        }
    }
}

@Composable
private fun MapQuickChip(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = colors.surfaceContainerLow.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, if (active) colors.primary.copy(alpha = 0.6f) else colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
            )
        }
    }
}

@Composable
private fun FloatingMapControlButton(
    icon: ImageVector,
    contentDescription: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.size(44.dp),
        shape = CircleShape,
        color = colors.surfaceContainerLow.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, if (highlighted) colors.primary else colors.outlineVariant),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (highlighted) colors.primary else colors.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ActiveNavigationBanner(
    step: RouteStep,
    stepIndex: Int,
    totalSteps: Int,
    destinationName: String,
    onNextStep: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.5.dp, colors.primary),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Navigation,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(24.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = step.instruction,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "Step ${stepIndex + 1} of $totalSteps | ${MapsProjection.formatDistance(step.distanceMeters)} | $destinationName",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onNextStep,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
                ) {
                    Text(if (stepIndex + 1 < totalSteps) "Next maneuver" else "Finish arrival")
                }
                OutlinedButton(
                    onClick = onStop,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text("End", color = colors.onSurface)
                }
            }
        }
    }
}

@Composable
private fun MapsBottomSheetContainer(
    uiState: MapsUiState,
    onSelectPlace: (MapPlace) -> Unit,
    onSelectSavedPlace: (SavedPlaceEntry) -> Unit,
    onSaveSelectedPlace: (SavedPlaceSlot) -> Unit,
    onDeleteSavedPlace: (String) -> Unit,
    onRequestDirections: (TravelMode) -> Unit,
    onStartNavigation: () -> Unit,
    onStopNavigation: () -> Unit,
    onClearDirections: () -> Unit,
    onCloseSheet: () -> Unit,
    onShareSelectedPlace: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        shape = RoundedCornerShape(22.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        when (uiState.activeSheet) {
            MapsSheet.SEARCH_RESULTS -> SearchResultsSheet(
                query = uiState.searchQuery,
                results = uiState.searchResults,
                attribution = uiState.searchAttribution,
                onSelectPlace = onSelectPlace,
                onClose = onCloseSheet,
            )
            MapsSheet.SAVED_PLACES -> SavedPlacesSheet(
                savedPlaces = uiState.savedPlaces,
                onSelectSavedPlace = onSelectSavedPlace,
                onDeleteSavedPlace = onDeleteSavedPlace,
                onClose = onCloseSheet,
            )
            MapsSheet.PLACE_DETAIL -> {
                val place = uiState.selectedPlace
                if (place != null) {
                    PlaceDetailSheet(
                        place = place,
                        isSaved = uiState.savedPlaces.any { it.id == place.id || it.point == place.point },
                        onDirections = { onRequestDirections(uiState.travelMode) },
                        onSaveSlot = onSaveSelectedPlace,
                        onShare = onShareSelectedPlace,
                        onClose = onCloseSheet,
                    )
                }
            }
            MapsSheet.DIRECTIONS -> DirectionsSheet(
                destination = uiState.selectedPlace,
                travelMode = uiState.travelMode,
                isLoading = uiState.isLoadingRoute,
                route = uiState.activeRoute,
                isNavigating = uiState.isNavigating,
                activeStepIndex = uiState.activeStepIndex,
                onSelectMode = onRequestDirections,
                onStartNavigation = onStartNavigation,
                onStopNavigation = onStopNavigation,
                onClose = onClearDirections,
            )
            MapsSheet.NONE -> Unit
        }
    }
}

@Composable
private fun SearchResultsSheet(
    query: String,
    results: List<MapPlace>,
    attribution: String,
    onSelectPlace: (MapPlace) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Results for \"$query\"", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                if (attribution.isNotBlank()) {
                    Text(attribution, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close results", tint = colors.onSurfaceVariant)
            }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(results, key = { it.id }) { place ->
                Surface(
                    onClick = { onSelectPlace(place) },
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = place.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (place.address.isNotBlank()) {
                            Text(
                                text = place.address,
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
private fun SavedPlacesSheet(
    savedPlaces: List<SavedPlaceEntry>,
    onSelectSavedPlace: (SavedPlaceEntry) -> Unit,
    onDeleteSavedPlace: (String) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Saved Places", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close saved places", tint = colors.onSurfaceVariant)
            }
        }
        if (savedPlaces.isEmpty()) {
            Text(
                text = "No saved places yet. Search for an address or long-press the map to save Home, Work, or Favorites.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(savedPlaces, key = { it.id }) { entry ->
                    Surface(
                        onClick = { onSelectSavedPlace(entry) },
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            val slotIcon = when (entry.slot) {
                                SavedPlaceSlot.HOME -> Icons.Rounded.Home
                                SavedPlaceSlot.WORK -> Icons.Rounded.Work
                                SavedPlaceSlot.FAVORITE -> Icons.Rounded.Star
                            }
                            Icon(slotIcon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${entry.slot.label}: ${entry.name}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = entry.address,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { onDeleteSavedPlace(entry.id) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete saved place", tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceDetailSheet(
    place: MapPlace,
    isSaved: Boolean,
    onDirections: () -> Unit,
    onSaveSlot: (SavedPlaceSlot) -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(place.name, style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
                if (place.address.isNotBlank()) {
                    Text(place.address, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                Text(
                    text = MapsProjection.formatCoordinates(place.point),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close place detail", tint = colors.onSurfaceVariant)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onDirections,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
            ) {
                Icon(Icons.Rounded.Directions, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Directions")
            }
            OutlinedButton(
                onClick = { onSaveSlot(SavedPlaceSlot.FAVORITE) },
                border = BorderStroke(1.dp, colors.outlineVariant),
            ) {
                Icon(
                    imageVector = if (isSaved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isSaved) "Saved" else "Save", color = colors.onSurface)
            }
            IconButton(onClick = onShare) {
                Icon(Icons.Rounded.Share, contentDescription = "Share place", tint = colors.onSurface)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onSaveSlot(SavedPlaceSlot.HOME) }) {
                Text("Set as Home", color = colors.primary)
            }
            TextButton(onClick = { onSaveSlot(SavedPlaceSlot.WORK) }) {
                Text("Set as Work", color = colors.primary)
            }
        }
    }
}

@Composable
private fun DirectionsSheet(
    destination: MapPlace?,
    travelMode: TravelMode,
    isLoading: Boolean,
    route: RoutePlan?,
    isNavigating: Boolean,
    activeStepIndex: Int,
    onSelectMode: (TravelMode) -> Unit,
    onStartNavigation: () -> Unit,
    onStopNavigation: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = destination?.name ?: "Directions",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (route != null) {
                    Text(
                        text = "${MapsProjection.formatDuration(route.durationSeconds)} | ${MapsProjection.formatDistance(route.distanceMeters)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                    )
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close directions", tint = colors.onSurfaceVariant)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TravelMode.entries.forEach { mode ->
                val selected = mode == travelMode
                val icon = when (mode) {
                    TravelMode.DRIVE -> Icons.Rounded.DirectionsCar
                    TravelMode.WALK -> Icons.AutoMirrored.Rounded.DirectionsWalk
                    TravelMode.BICYCLE -> Icons.AutoMirrored.Rounded.DirectionsBike
                    TravelMode.TRANSIT -> Icons.Rounded.DirectionsTransit
                }
                Surface(
                    onClick = { onSelectMode(mode) },
                    modifier = Modifier.weight(1f),
                    shape = CircleShape,
                    color = if (selected) colors.primary else colors.surfaceContainer,
                    border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = mode.label,
                            tint = if (selected) colors.onPrimary else colors.onSurface,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) colors.onPrimary else colors.onSurface,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (isLoading) {
            Row(
                modifier = Modifier.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.primary)
                Text("Calculating route...", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        } else if (route != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = if (isNavigating) onStopNavigation else onStartNavigation,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
                ) {
                    Icon(Icons.Rounded.Navigation, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isNavigating) "Stop guidance" else "Start turn-by-turn")
                }
            }

            HorizontalDivider(color = colors.outlineVariant)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(route.steps) { index, step ->
                    val active = isNavigating && index == activeStepIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                color = if (active) colors.surfaceContainerHigh else Color.Transparent,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "${index + 1}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) colors.primary else colors.onSurfaceVariant,
                        )
                        Text(
                            text = step.instruction,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (step.distanceMeters > 0.0) {
                            Text(
                                text = MapsProjection.formatDistance(step.distanceMeters),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Text(
                text = route.attribution,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

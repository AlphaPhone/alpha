package ai.alphacompute.nativeapp.maps

import ai.alphacompute.ipc.PlacePresentation
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.ownerTextField
import ai.alphacompute.nativeapp.common.ui.rememberOwnerIme
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsBike
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DirectionsTransit
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.floor

internal val MAPS_ASK_ALPHA_DOCK_CLEARANCE = 104.dp
private val AlphaElectricBlue = Color(0xFF0000FF)
private val FloatingDarkSurface = Color(0xFF141414)

@Composable
internal fun MapsScreen(
    uiState: MapsUiState,
    cloudWait: MapsCloudWait?,
    credits: MapsCredits?,
    categories: Boolean,
    onOpenCredits: (MapsPlacement.Credits) -> Unit,
    onCloseCredits: (MapsCredits) -> Unit,
    onOpenSearch: () -> Unit,
    onResizeSearch: (MapsPlacement.Resize) -> Unit,
    onCategory: (MapsPlacement.Category) -> Boolean,
    announceStatus: Boolean,
    tileLoader: AndroidMapsTileLoader,
    placements: MapsPlacements,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onScreenRendered: (MapTileStyle) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onClearSearch: () -> Unit,
    onPanAndZoom: (dx: Float, dy: Float, zoomFactor: Float, tileSize: Double) -> Unit,
    onZoomIn: () -> Unit,
    onRecenterGps: () -> Unit,
    onLongPressMap: (GeoPoint) -> Unit,
    onSelectPlace: (MapPlace) -> Unit,
    onSelectSavedPlace: (SavedPlaceEntry) -> Unit,
    onSaveSelectedPlace: (SavedPlaceSlot) -> Unit,
    onNameSelectedPlace: () -> Unit,
    onDeleteSavedPlace: (String) -> Unit,
    onRequestDirections: (TravelMode) -> Unit,
    onStartNavigation: () -> Unit,
    onAdvanceNavigationStep: () -> Unit,
    onStopNavigation: () -> Unit,
    onClearDirections: () -> Unit,
    onCloseSheet: () -> Unit,
    onShareSelectedPlace: () -> Unit,
    onCallPhone: (String) -> Unit = {},
    onCopyPhone: (String) -> Unit = {},
    onOpenWebsite: (String) -> Unit = {},
    onDismissStatus: () -> Unit,
    onTryNetwork: () -> Unit,
    onViewportCleared: (() -> Unit)? = null,
    onViewportChanged: ((zoom: Int, north: Double, south: Double, east: Double, west: Double) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
    val floatingSurface = if (isDark) FloatingDarkSurface else Color.White
    val tileStyle = if (isDark) MapTileStyle.DARK else MapTileStyle.LIGHT
    SideEffect { onScreenRendered(tileStyle) }
    val pane = uiState.searchPane?.takeIf { uiState.activeSheet == MapsSheet.NONE }
    val plane = remember(
        tileStyle,
        uiState.cameraCenter,
        uiState.zoom,
        uiState.googleMapMissing,
        uiState.usesCloudRasterMap,
        uiState.cloudSurface?.providerId,
        uiState.selectedPlace,
    ) { Any() }
    var drawn by remember(plane) { mutableStateOf(false) }
    val canvasVisit = remember(placements, uiState.googleMapMissing, uiState.selectedPlace) { Any() }
    var centered by remember(plane, uiState.userFix) { mutableStateOf(false) }
    val info = if (drawn && uiState.activeSheet == MapsSheet.NONE) MapsPlacement.Credits(plane) else null
    if (credits != null) {
        if (credits.button != info || credits.from.state !== uiState) {
            LaunchedEffect(credits) { onCloseCredits(credits) }
        } else {
            MapCreditsPanel(tileStyle, uiState, credits, placements) { onCloseCredits(credits) }
        }
    }
    val density = LocalDensity.current
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    val bottomInset = if (uiState.activeSheet == MapsSheet.NONE) 0.dp else with(density) {
        MapsProjection.coveredBottom(topHeight, bottomHeight).toDp()
    }
    val renderTileSize = remember(density.density) {
        MapsProjection.BASE_TILE_SIZE * density.density.coerceIn(1f, 3f)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        if (uiState.googleMapMissing || uiState.selectedPlace?.unverifiedReference == true) {
            Text(
                text = if (uiState.googleMapMissing) "The Google map is missing." else "Map unavailable for this place.",
                color = colors.onBackground,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 100.dp),
            )
        } else MapsSlippyCanvas(
            uiState = uiState,
            tileStyle = tileStyle,
            tileLoader = tileLoader,
            onDrawn = { complete, dot ->
                drawn = complete
                centered = complete && dot
            },
            renderTileSize = renderTileSize,
            onPanAndZoom = { dx, dy, zoomFactor -> onPanAndZoom(dx, dy, zoomFactor, renderTileSize) },
            onZoomIn = onZoomIn,
            onLongPressMap = onLongPressMap,
            onViewportCleared = onViewportCleared,
            onViewportChanged = onViewportChanged,
            // Resize the canvas itself so drawing and long presses agree about the visible center.
            modifier = Modifier.fillMaxSize().padding(bottom = bottomInset).trackMapsPlacement(placements, MapsPlacement.Canvas),
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            colors.background.copy(alpha = 0.88f),
                            colors.background.copy(alpha = 0.45f),
                            Color.Transparent,
                        ),
                    ),
                )
                .statusBarsPadding()
                .height(28.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .onSizeChanged { topHeight = it.height }
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .trackMapsPlacement(placements, MapsPlacement.Top),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                    surfaceColor = floatingSurface,
                    onQueryChange = onSearchQueryChange,
                    onSubmit = onSubmitSearch,
                    onClear = onClearSearch,
                    onPlaced = onSearchPillPlaced,
                    placements = placements,
                    onOpen = onOpenSearch.takeIf { pane == null && uiState.emptyMapSearch },
                )

                if (uiState.activeSheet == MapsSheet.NONE && uiState.savedPlaces.isNotEmpty()) {
                    SavedPlacesChipRow(
                        placements = placements,
                        savedPlaces = uiState.savedPlaces,
                        surfaceColor = floatingSurface,
                        onSelectSavedPlace = onSelectSavedPlace,
                    )
                }
            }

            if (cloudWait != null) {
                MapsStatusCard(
                    message = cloudWait.notice,
                    cloudWait = cloudWait,
                    announce = announceStatus && LocalWindowInfo.current.isWindowFocused,
                    isLoading = false,
                    surfaceColor = floatingSurface,
                    onDismiss = null,
                    onTryNetwork = null,
                )
            }
            if (uiState.statusMessage != null) {
                MapsStatusCard(
                    message = uiState.statusMessage,
                    announce = announceStatus && LocalWindowInfo.current.isWindowFocused,
                    isLoading = uiState.isLocatingUser,
                    surfaceColor = floatingSurface,
                    onDismiss = onDismissStatus,
                    onTryNetwork = onTryNetwork.takeIf { uiState.canTryNetwork },
                    placements = placements,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .onSizeChanged { bottomHeight = it.height }
                .windowInsetsPadding(rememberOwnerIme(placements))
                .padding(top = if (pane == null) 0.dp else with(density) { topHeight.toDp() })
                .then(if (uiState.activeSheet == MapsSheet.NONE) Modifier.mapsDockPadding() else Modifier)
                .trackMapsPlacement(placements, MapsPlacement.Bottom),
        ) {
            if (uiState.activeSheet == MapsSheet.NONE) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Surface(
                        modifier = Modifier.weight(1f, fill = false).padding(end = 12.dp).then(
                            if (info == null) Modifier else Modifier
                                .trackMapsPlacement(placements, info)
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = MAP_CREDITS }
                                .clickable(role = Role.Button) { onOpenCredits(info) },
                        ),
                        shape = RoundedCornerShape(14.dp),
                        color = floatingSurface.copy(alpha = 0.92f),
                        contentColor = colors.onSurface,
                        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
                        shadowElevation = 2.dp,
                    ) {
                        Text(
                            text = when {
                                uiState.hasGoogleRasterMap -> "Google Maps"
                                uiState.searchResults.any { it.google } -> tileStyle.attribution
                                else -> uiState.searchAttribution.ifBlank { tileStyle.attribution }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (uiState.hasGoogleRasterMap) FontWeight.SemiBold else FontWeight.Normal,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.wrapContentHeight().padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }

                    val recenter = info != null && uiState.locationPermissionGranted && !uiState.isLocatingUser &&
                        uiState.emptyMapSearch && (pane == null || pane.size == MapsPlacement.Resize.PEEK)
                    FloatingLocateButton(
                        modifier = if (recenter) Modifier.trackMapsPlacement(
                            placements, MapsPlacement.Recenter(canvasVisit, uiState.userFix.takeIf { centered }),
                        ) else Modifier,
                        description = if (recenter) RECENTER_LABEL else "Center on my location",
                        isFollowing = uiState.isFollowingUser,
                        isLocating = uiState.isLocatingUser,
                        surfaceColor = floatingSurface,
                        onClick = onRecenterGps,
                    )
                }
                if (pane != null) {
                    MapsSearchSheet(uiState, pane, placements, categories, onResizeSearch, onCategory)
                }
            } else {
                if (!uiState.isNavigating && uiState.activeSheet != MapsSheet.DIRECTIONS) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 14.dp, bottom = 6.dp),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        FloatingLocateButton(
                            isFollowing = uiState.isFollowingUser,
                            isLocating = uiState.isLocatingUser,
                            surfaceColor = floatingSurface,
                            onClick = onRecenterGps,
                        )
                    }
                }
                MapsBottomSheetContainer(
                    uiState = uiState,
                    placements = placements,
                    onSelectPlace = onSelectPlace,
                    onSelectSavedPlace = onSelectSavedPlace,
                    onSaveSelectedPlace = onSaveSelectedPlace,
                    onNameSelectedPlace = onNameSelectedPlace,
                    onDeleteSavedPlace = onDeleteSavedPlace,
                    onRequestDirections = onRequestDirections,
                    onStartNavigation = onStartNavigation,
                    onStopNavigation = onStopNavigation,
                    onClearDirections = onClearDirections,
                    onCloseSheet = onCloseSheet,
                    onShareSelectedPlace = onShareSelectedPlace,
                    onCallPhone = onCallPhone,
                    onCopyPhone = onCopyPhone,
                    onOpenWebsite = onOpenWebsite,
                )
            }
        }
    }
}

@Composable
private fun MapCreditsPanel(
    style: MapTileStyle,
    state: MapsUiState,
    panel: MapsCredits,
    placements: MapsPlacements,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(MAP_CREDITS) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.hasGoogleRasterMap) {
                    Text("Google Maps", fontWeight = FontWeight.SemiBold)
                    val copyright = state.viewportCopyright.ifBlank {
                        state.cloudSurface?.tiles?.attribution.orEmpty().ifBlank { "Map data © Google" }
                    }
                    Text(copyright)
                    val disclosures = state.cloudSurface?.disclosureLines.orEmpty()
                    if (disclosures.isNotEmpty()) {
                        Text("Providers receiving searches and route points:")
                        disclosures.forEach { line -> Text("• $line") }
                    } else {
                        Text("Alpha Cloud and Google receive searches and route points.")
                    }
                } else {
                    Text(style.attribution)
                    Text("© OpenStreetMap contributors · ODbL")
                    if (state.searchAttribution.isNotBlank() && state.searchResults.none { it.google }) {
                        Text(state.searchAttribution)
                    }
                }
            }
        },
        confirmButton = {
            CloseMapCredits(Modifier.trackMapsPlacement(placements, MapsPlacement.CloseCredits(panel)), onClose)
        },
    )
}

// spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface"
@Composable
internal fun CloseMapCredits(modifier: Modifier, onClose: () -> Unit) {
    IconButton(onClick = onClose, modifier = modifier) {
        Icon(Icons.Rounded.Close, contentDescription = CLOSE_MAP_CREDITS)
    }
}

// spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
@Composable
internal fun MapsSearchSheet(
    state: MapsUiState,
    pane: MapsSearchPane,
    placements: MapsPlacements,
    categories: Boolean,
    onResize: (MapsPlacement.Resize) -> Unit,
    onCategory: (MapsPlacement.Category) -> Boolean,
) {
    val height = when (pane.size) {
        MapsPlacement.Resize.PEEK -> Modifier.height(64.dp)
        MapsPlacement.Resize.HALF -> Modifier.fillMaxHeight(0.5f)
        MapsPlacement.Resize.FULL -> Modifier.fillMaxHeight()
    }
    Surface(
        modifier = Modifier.fillMaxWidth().then(height),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val next = pane.size.next
            TextButton(
                onClick = { onResize(next) },
                enabled = state.canOfferMapControls(),
                modifier = Modifier.trackMapsPlacement(placements, next),
            ) { Text(next.label) }
            if (pane.size != MapsPlacement.Resize.PEEK) {
                Text(
                    when {
                        state.isSearching -> "Searching…"
                        state.searchQuery.isEmpty() -> "Search for a place"
                        state.searchSource != null -> "No places found"
                        else -> "Use Search on the keyboard"
                    },
                    modifier = Modifier.padding(12.dp),
                )
                if (state.emptyMapSearch && categories) {
                    val list = rememberLazyListState()
                    val focus = LocalFocusManager.current
                    LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                        items(MapsPlacement.Category.entries, key = { it.label }) { category ->
                            OutlinedButton(
                                onClick = { if (onCategory(category)) focus.clearFocus() },
                                modifier = Modifier.trackMapsPlacement(placements, category) { list.showsItem(category.label) },
                            ) { Text(category.label) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MapsSlippyCanvas(
    uiState: MapsUiState,
    tileStyle: MapTileStyle,
    tileLoader: AndroidMapsTileLoader,
    onDrawn: (Boolean, Boolean) -> Unit,
    renderTileSize: Double,
    onPanAndZoom: (dx: Float, dy: Float, zoomFactor: Float) -> Unit,
    onZoomIn: () -> Unit,
    onLongPressMap: (GeoPoint) -> Unit,
    modifier: Modifier = Modifier,
    onViewportCleared: (() -> Unit)? = null,
    onViewportChanged: ((zoom: Int, north: Double, south: Double, east: Double, west: Double) -> Unit)? = null,
) {
    val tileRevision by tileLoader.revision.collectAsState()
    val holdMap by rememberUpdatedState(onLongPressMap)
    val viewportClearedCallback by rememberUpdatedState(onViewportCleared)
    val viewportCallback by rememberUpdatedState(onViewportChanged)
    val useCloudTiles = uiState.usesCloudRasterMap
    val cloudTiles = uiState.cloudSurface?.tiles
    val colors = MaterialTheme.colorScheme
    val routePrimary = AlphaElectricBlue
    val routeGlow = AlphaElectricBlue
    val gpsDotColor = AlphaElectricBlue
    val gpsHaloColor = AlphaElectricBlue
    val gridLineColor = colors.outlineVariant.copy(alpha = 0.25f)
    // Never apply OSM dark-OLED hue inversion to Cloud/Google raster tiles.
    val tileColorFilter = remember(tileStyle, useCloudTiles) {
        if (!useCloudTiles && tileStyle.applyDarkOledFilter) {
            ColorFilter.colorMatrix(ColorMatrix(MapTileColorFilter.DARK_OLED_MATRIX.copyOf()))
        } else {
            null
        }
    }
    var canvasWidthPx by remember { mutableFloatStateOf(0f) }
    var canvasHeightPx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(
        useCloudTiles,
        uiState.cloudSurface?.providerId,
        uiState.cameraCenter,
        uiState.zoom,
        canvasWidthPx,
        canvasHeightPx,
    ) {
        // spec/app/maps/credits.md: clear previous area copyright immediately when the camera moves.
        viewportClearedCallback?.invoke()
        if (!useCloudTiles || canvasWidthPx <= 0f || canvasHeightPx <= 0f) return@LaunchedEffect
        val callback = viewportCallback ?: return@LaunchedEffect
        delay(300L)
        val tileConfig = uiState.cloudSurface?.tiles
        val tileZoom = floor(MapsProjection.clampZoom(uiState.zoom)).toInt()
            .coerceIn(tileConfig?.minZoom ?: 0, tileConfig?.maxZoom ?: 22)
        val topLeft = MapsProjection.screenOffsetToLatLng(
            0f, 0f, uiState.cameraCenter, uiState.zoom, canvasWidthPx, canvasHeightPx, renderTileSize,
        )
        val bottomRight = MapsProjection.screenOffsetToLatLng(
            canvasWidthPx, canvasHeightPx, uiState.cameraCenter, uiState.zoom, canvasWidthPx, canvasHeightPx, renderTileSize,
        )
        val north = topLeft.latitude.coerceIn(-90.0, 90.0)
        val south = bottomRight.latitude.coerceIn(-90.0, 90.0)
        val east = bottomRight.longitude.coerceIn(-180.0, 180.0)
        val west = topLeft.longitude.coerceIn(-180.0, 180.0)
        if (north.isFinite() && south.isFinite() && east.isFinite() && west.isFinite() && north > south) {
            callback(tileZoom, north, south, east, west)
        }
    }

    Canvas(
        modifier = modifier
            .onSizeChanged {
                canvasWidthPx = it.width.toFloat()
                canvasHeightPx = it.height.toFloat()
            }
            .pointerInput(renderTileSize) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (pan != Offset.Zero || zoom != 1f) {
                        onPanAndZoom(pan.x, pan.y, zoom)
                    }
                }
            }
            .pointerInput(uiState.cameraCenter, uiState.zoom, renderTileSize, uiState.canHoldMap) {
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
                        if (uiState.canHoldMap) holdMap(point)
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
            minTileZoom = if (useCloudTiles && cloudTiles != null) cloudTiles.minZoom else MapsProjection.MIN_ZOOM.toInt(),
            maxTileZoom = if (useCloudTiles && cloudTiles != null) cloudTiles.maxZoom else MapsProjection.MAX_ZOOM.toInt(),
        )

        val missingOsm = mutableMapOf<TileCoord, TileCacheKey>()
        val missingCloud = mutableSetOf<TileCoord>()
        val visibleCoords = if (useCloudTiles) HashSet<TileCoord>(placements.size) else null
        for (placement in placements) {
            visibleCoords?.add(placement.coord)
            val key = TileCacheKey(style = tileStyle, coord = placement.coord)
            val bitmap = if (useCloudTiles) tileLoader.peekCloudBitmap(placement.coord) else tileLoader.peekBitmap(key)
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
                if (useCloudTiles) missingCloud.add(placement.coord) else missingOsm[key.coord] = key
                val parentDrawn = drawParentTileFallback(
                    tileLoader = tileLoader,
                    style = tileStyle,
                    useCloudTiles = useCloudTiles,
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

        val complete = placements.isNotEmpty() && if (useCloudTiles) missingCloud.isEmpty() else missingOsm.isEmpty()
        if (useCloudTiles) {
            tileLoader.requestVisibleCloud(missingCloud, visibleCoords.orEmpty())
        } else {
            tileLoader.requestVisible(missingOsm)
        }
        val route = uiState.activeRoute
        if (route != null && route.geometry.size >= 2 && (!route.google || uiState.hasGoogleRasterMap)) {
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
                color = routeGlow.copy(alpha = 0.28f),
                style = Stroke(width = 16f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
                path = path,
                color = Color.White.copy(alpha = 0.85f),
                style = Stroke(width = 10.5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
                path = path,
                color = routePrimary,
                style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        uiState.savedPlaces.forEach { saved ->
            if (!saved.canDrawMarker) return@forEach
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
            if (!uiState.canDrawPlaceOnMap(place)) return@forEach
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
        if (selected != null && uiState.canDrawPlaceOnMap(selected)) {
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

        var centered = false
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
            drawCircle(color = gpsHaloColor.copy(alpha = 0.24f), radius = MAP_DOT_RADIUS, center = Offset(ux, uy))
            drawCircle(color = Color.White, radius = 12f, center = Offset(ux, uy))
            drawCircle(color = gpsDotColor, radius = 8.5f, center = Offset(ux, uy))
            centered = (Offset(ux, uy) - center).getDistance() <= 1f
        }
        onDrawn(complete, centered)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawParentTileFallback(
    tileLoader: AndroidMapsTileLoader,
    style: MapTileStyle,
    useCloudTiles: Boolean,
    coord: TileCoord,
    dstOffset: IntOffset,
    dstSize: IntSize,
    colorFilter: ColorFilter?,
): Boolean {
    // A search opens at zoom 13.5 and selecting a result can jump straight to 15.
    // Reuse the matching part of a cached tile without making another network request.
    for (levels in 1..2) {
        val ancestor = coord.ancestor(levels) ?: break
        val bitmap = if (useCloudTiles) tileLoader.peekCloudBitmap(ancestor) else tileLoader.peekBitmap(TileCacheKey(style, ancestor))
        if (bitmap == null) continue
        val side = 1 shl levels
        val width = bitmap.width / side
        val height = bitmap.height / side
        if (width == 0 || height == 0) continue
        drawImage(
            image = bitmap.asImageBitmap(),
            srcOffset = IntOffset((coord.x % side) * width, (coord.y % side) * height),
            srcSize = IntSize(width, height),
            dstOffset = dstOffset,
            dstSize = dstSize,
            colorFilter = colorFilter,
        )
        return true
    }
    return false
}

@Composable
private fun Modifier.trackMapsPlacement(
    placements: MapsPlacements,
    placement: MapsPlacement,
    current: () -> Boolean = { true },
): Modifier {
    val visit = remember(placements, placement) { Any() }
    val check = rememberUpdatedState(current)
    DisposableEffect(placements, placement, visit) {
        onDispose { placements.report(placement, visit, null) }
    }
    return onGloballyPositioned { placements.report(placement, visit, it) { check.value() } }
}

private class MapSearchPlacement {
    var field: LayoutCoordinates? = null
    var hint: LayoutCoordinates? = null
    var clear: LayoutCoordinates? = null
    var laidOutText: String? = null

    fun draw(query: String): SearchPillDrawing? {
        if (!field.visible() || laidOutText != query) return null
        return SearchPillDrawing(query, query.isNotEmpty() && clear.visible(), query.isEmpty() && hint.visible())
    }

    private fun LayoutCoordinates?.visible(): Boolean {
        val view = this?.takeIf { it.isAttached } ?: return false
        val bounds = view.boundsInWindow()
        return !bounds.isEmpty && bounds.width + 1 >= view.size.width && bounds.height + 1 >= view.size.height
    }
}

@Composable
internal fun FloatingSearchBar(
    query: String,
    isSearching: Boolean,
    surfaceColor: Color,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onPlaced: (MountedSearchPill, Boolean) -> Unit,
    placements: MapsPlacements,
    onOpen: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val openSearch by rememberUpdatedState(onOpen)
    val renderedQuery by rememberUpdatedState(query)
    val reportPlacement by rememberUpdatedState(onPlaced)
    val placement = remember { MapSearchPlacement() }
    val mount = remember { MountedSearchPill { placement.draw(renderedQuery) } }
    DisposableEffect(mount) { onDispose { reportPlacement(mount, false) } }
    SideEffect { reportPlacement(mount, true) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = CircleShape,
        color = surfaceColor,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isSearching) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.onSurface,
                )
            } else if (onOpen != null) {
                val open = MapsPlacement.Button.OPEN_SEARCH
                IconButton(onClick = onOpen, modifier = Modifier.trackMapsPlacement(placements, open)) {
                    Icon(Icons.Rounded.Search, contentDescription = open.label, tint = colors.onSurface)
                }
            } else {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = colors.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = MAPS_SEARCH_LABEL,
                        modifier = Modifier.clearAndSetSemantics {}.onGloballyPositioned {
                            placement.hint = it
                            reportPlacement(mount, true)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant,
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
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(AlphaElectricBlue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            focusManager.clearFocus()
                            onSubmit()
                        },
                    ),
                    modifier = Modifier.fillMaxWidth()
                        .onFocusChanged { if (it.isFocused) openSearch?.invoke() }
                        .ownerTextField(MAPS_SEARCH_LABEL)
                        .onGloballyPositioned {
                            placement.field = it
                            reportPlacement(mount, true)
                        },
                )
            }

            if (query.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.onGloballyPositioned {
                        placement.clear = it
                        reportPlacement(mount, true)
                    }.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = CLEAR_SEARCH_LABEL,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedPlacesChipRow(
    placements: MapsPlacements,
    savedPlaces: List<SavedPlaceEntry>,
    surfaceColor: Color,
    onSelectSavedPlace: (SavedPlaceEntry) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    val chips = MapsPlacement.SavedList.CHIPS
    LazyRow(
        state = list,
        modifier = Modifier.fillMaxWidth().trackMapsPlacement(placements, chips),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(savedPlaces, key = { _, entry -> entry.id }) { index, entry ->
            Surface(
                onClick = { onSelectSavedPlace(entry) },
                modifier = Modifier.widthIn(min = 48.dp, max = 240.dp).heightIn(min = 48.dp)
                    .trackMapsPlacement(placements, MapsPlacement.Saved(chips, index + 1, entry.id)) {
                        list.showsItem(entry.id, index)
                    },
                shape = CircleShape,
                color = surfaceColor,
                contentColor = colors.onSurface,
                border = BorderStroke(1.dp, colors.outlineVariant),
                shadowElevation = 2.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Place,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MapsStatusCard(
    message: String,
    announce: Boolean,
    isLoading: Boolean,
    surfaceColor: Color,
    onDismiss: (() -> Unit)?,
    onTryNetwork: (() -> Unit)?,
    cloudWait: MapsCloudWait? = null,
    placements: MapsPlacements? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        shape = RoundedCornerShape(18.dp),
        color = surfaceColor,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = colors.onSurface,
                )
            }
            val publicStatus = when (message) {
                MapsStore.FINDING_LOCATION_MESSAGE, MapsStore.WAITING_FOR_GPS_MESSAGE,
                MapsStore.DEVICE_LOCATION_OFF_MESSAGE, MapsStore.LOCATION_PERMISSION_NEEDED_MESSAGE,
                MapsStore.PRECISE_GUIDANCE_MESSAGE, MapsStore.PREVIEW_ONLY_MESSAGE -> true
                else -> cloudWait?.notice == message
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f).semantics {
                    if (announce && publicStatus) liveRegion = LiveRegionMode.Polite
                },
            )
            if (onTryNetwork != null) {
                TextButton(onClick = onTryNetwork) { Text("Network options") }
            }
            if (onDismiss != null) {
                val dismiss = MapsPlacement.Button.DISMISS_STATUS
                val button = if (placements == null) Modifier else Modifier.trackMapsPlacement(placements, dismiss)
                IconButton(onClick = onDismiss, modifier = button.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = dismiss.label,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingLocateButton(
    isFollowing: Boolean,
    isLocating: Boolean,
    surfaceColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = "Center on my location",
) {
    val colors = MaterialTheme.colorScheme
    val active = isFollowing || isLocating
    Surface(
        onClick = onClick,
        modifier = modifier.size(50.dp),
        shape = CircleShape,
        color = if (active) AlphaElectricBlue else surfaceColor,
        contentColor = if (active) Color.White else colors.onSurface,
        border = if (active) null else BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isLocating) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = Color.White,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = description,
                    tint = if (active) Color.White else colors.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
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
        color = AlphaElectricBlue,
        contentColor = Color.White,
        shadowElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Navigation,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = step.instruction,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                    )
                    Text(
                        text = "Step ${stepIndex + 1} of $totalSteps | ${MapsProjection.formatDistance(step.distanceMeters)} | $destinationName",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.82f),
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
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = AlphaElectricBlue),
                ) {
                    Text(if (stepIndex + 1 < totalSteps) "Next maneuver" else "Finish arrival")
                }
                OutlinedButton(
                    onClick = onStop,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.65f)),
                ) {
                    Text("End", color = Color.White)
                }
            }
        }
    }
}

private fun Modifier.mapsDockPadding() = navigationBarsPadding().padding(bottom = MAPS_ASK_ALPHA_DOCK_CLEARANCE)

@Composable
private fun MapsBottomSheetContainer(
    uiState: MapsUiState,
    placements: MapsPlacements,
    onSelectPlace: (MapPlace) -> Unit,
    onSelectSavedPlace: (SavedPlaceEntry) -> Unit,
    onSaveSelectedPlace: (SavedPlaceSlot) -> Unit,
    onNameSelectedPlace: () -> Unit,
    onDeleteSavedPlace: (String) -> Unit,
    onRequestDirections: (TravelMode) -> Unit,
    onStartNavigation: () -> Unit,
    onStopNavigation: () -> Unit,
    onClearDirections: () -> Unit,
    onCloseSheet: () -> Unit,
    onShareSelectedPlace: () -> Unit,
    onCallPhone: (String) -> Unit,
    onCopyPhone: (String) -> Unit,
    onOpenWebsite: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = colors.surfaceContainerLow,
        shadowElevation = 6.dp,
    ) {
        Box(Modifier.fillMaxWidth().mapsDockPadding()) {
            when (uiState.activeSheet) {
                MapsSheet.SEARCH_RESULTS -> SearchResultsSheet(
                    placements = placements,
                    results = uiState.searchResults,
                    attribution = uiState.searchAttribution,
                    onSelectPlace = onSelectPlace,
                    onClose = onCloseSheet,
                )
                MapsSheet.SAVED_PLACES -> SavedPlacesSheet(
                    placements = placements,
                    savedPlaces = uiState.savedPlaces,
                    savedReadable = uiState.savedReadable,
                    onSelectSavedPlace = onSelectSavedPlace,
                    onDeleteSavedPlace = onDeleteSavedPlace,
                    onClose = onCloseSheet,
                )
                MapsSheet.PLACE_DETAIL -> {
                    val place = uiState.selectedPlace
                    if (place != null) {
                        val existingSaved = uiState.savedEntry(place)
                        PlaceDetailSheet(
                            place = place,
                            placements = placements,
                            isSaved = existingSaved != null,
                            canRequestDirections = uiState.canRequestDirections(place),
                            onName = onNameSelectedPlace.takeIf { uiState.mayName(place) },
                            savedReadable = uiState.savedReadable,
                            onDirections = { onRequestDirections(uiState.travelMode) },
                            onToggleSave = {
                                if (existingSaved != null) {
                                    onDeleteSavedPlace(existingSaved.id)
                                } else {
                                    onSaveSelectedPlace(SavedPlaceSlot.FAVORITE)
                                }
                            },
                            onShare = onShareSelectedPlace,
                            onCallPhone = onCallPhone,
                            onCopyPhone = onCopyPhone,
                            onOpenWebsite = onOpenWebsite,
                            onClose = onCloseSheet,
                        )
                    }
                }
                MapsSheet.DIRECTIONS -> DirectionsSheet(
                    placements = placements,
                    destination = uiState.selectedPlace,
                    travelMode = uiState.travelMode,
                    isLoading = uiState.isLoadingRoute,
                    route = uiState.activeRoute,
                    supportsGuidance = uiState.supportsGuidance(uiState.activeRoute),
                    routeFromFix = uiState.routeFromFix,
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
}

@Composable
private fun PlaceListHeader(
    title: String,
    placements: MapsPlacements,
    close: MapsPlacement.Button,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
        )
        IconButton(onClick = onClose, modifier = Modifier.trackMapsPlacement(placements, close)) {
            Icon(Icons.Rounded.Close, contentDescription = close.label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlaceRow(
    name: String,
    address: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null,
    removeEnabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val detail = remember(name, address) { PlacePresentation.shortAddress(name, address) }
    Row(
        modifier = modifier.fillMaxWidth().clickable(onClick = onOpen)
            .heightIn(min = 64.dp)
            .padding(start = 20.dp, end = if (onRemove == null) 20.dp else 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier.size(40.dp).background(colors.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (onRemove == null) Icons.Rounded.Place else Icons.Rounded.Star,
                contentDescription = null,
                tint = colors.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotBlank()) {
                Text(
                    text = detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onRemove != null) {
            IconButton(onClick = onRemove, enabled = removeEnabled) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete saved place $name", tint = colors.onSurfaceVariant)
            }
        }
    }
}

// spec/app/maps/index.md, "Story: Search for a place"
internal fun mapResultKey(index: Int, place: MapPlace) = "$index:${place.id}"

@Composable
private fun SearchResultsSheet(
    placements: MapsPlacements,
    results: List<MapPlace>,
    attribution: String,
    onSelectPlace: (MapPlace) -> Unit,
    onClose: () -> Unit,
) {
    val list = rememberLazyListState()
    Column(Modifier.fillMaxWidth()) {
        PlaceListHeader(
            when (results.size) {
                0 -> "No places"
                1 -> "1 place"
                else -> "${results.size} places"
            },
            placements, MapsPlacement.Button.CLOSE_RESULTS, onClose,
        )
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 256.dp)
                .trackMapsPlacement(placements, MapsPlacement.ResultsViewport),
        ) {
            itemsIndexed(results, key = ::mapResultKey) { index, place ->
                val key = mapResultKey(index, place)
                PlaceRow(
                    name = place.name,
                    address = place.address,
                    onOpen = { onSelectPlace(place) },
                    modifier = Modifier.trackMapsPlacement(
                        placements, MapsPlacement.Result(index + 1, place.id),
                    ) { list.showsItem(key, index) },
                )
            }
        }
        if (attribution.isNotBlank()) {
            Text(
                attribution, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun SavedPlacesSheet(
    placements: MapsPlacements,
    savedPlaces: List<SavedPlaceEntry>,
    savedReadable: Boolean,
    onSelectSavedPlace: (SavedPlaceEntry) -> Unit,
    onDeleteSavedPlace: (String) -> Unit,
    onClose: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        PlaceListHeader("Saved places", placements, MapsPlacement.Button.CLOSE_SAVED, onClose)
        if (savedPlaces.isEmpty()) {
            Text(
                text = "No saved places", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        } else {
            val list = rememberLazyListState()
            val sheet = MapsPlacement.SavedList.SHEET
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxWidth().heightIn(max = 256.dp).trackMapsPlacement(placements, sheet),
            ) {
                itemsIndexed(savedPlaces, key = { _, entry -> entry.id }) { index, entry ->
                    PlaceRow(
                        name = entry.name, address = entry.slot.label,
                        onOpen = { onSelectSavedPlace(entry) },
                        modifier = Modifier.trackMapsPlacement(placements, MapsPlacement.Saved(sheet, index + 1, entry.id)) {
                            list.showsItem(entry.id, index)
                        },
                        onRemove = { onDeleteSavedPlace(entry.id) },
                        removeEnabled = savedReadable,
                    )
                }
            }
        }
    }
}

// spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
@Composable
internal fun PlaceNameDialog(
    editor: MapsNameEdit,
    placements: MapsPlacements,
    dismiss: () -> Unit,
    update: (String) -> Unit,
    apply: () -> Unit,
) {
    val valid = validPlaceName(editor.text)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Rename place") },
        text = {
            val window = LocalWindowInfo.current
            val field = MapsPlacement.Name.FIELD
            DisposableEffect(placements, editor) {
                onDispose { placements.nameDrawn(editor, false) }
            }
            OutlinedTextField(
                value = editor.text,
                onValueChange = { if (window.isWindowFocused) update(it) },
                singleLine = true,
                label = { Text(field.label) },
                isError = !valid,
                supportingText = { Text("Use 1 to $MAX_PLACE_NAME characters on one line.") },
                modifier = Modifier.ownerTextField(field.label).trackMapsPlacement(placements, field).drawWithContent {
                    drawContent()
                    placements.nameDrawn(editor, true)
                },
            )
        },
        dismissButton = {
            val cancel = MapsPlacement.Name.CANCEL
            TextButton(onClick = dismiss, modifier = Modifier.trackMapsPlacement(placements, cancel)) { Text(cancel.label) }
        },
        confirmButton = {
            val window = LocalWindowInfo.current
            TextButton(
                enabled = window.isWindowFocused && valid,
                onClick = { if (window.isWindowFocused && valid) apply() },
            ) { Text("Apply") }
        },
    )
}

@Composable
private fun PlaceDetailSheet(
    place: MapPlace,
    placements: MapsPlacements,
    isSaved: Boolean,
    canRequestDirections: Boolean,
    onName: (() -> Unit)?,
    savedReadable: Boolean,
    onDirections: () -> Unit,
    onToggleSave: () -> Unit,
    onShare: () -> Unit,
    onCallPhone: (String) -> Unit,
    onCopyPhone: (String) -> Unit,
    onOpenWebsite: (String) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val address = remember(place.name, place.address) { PlacePresentation.fullAddress(place.name, place.address) }
    val hours = remember(place.openingHours) { MapsPlaceContactUtils.formatOpeningHours(place.openingHours) }
    val dialablePhone = remember(place.phone) { MapsPlaceContactUtils.placeNumber(place.phone) }
    val displayPhone = remember(place.phone) { place.phone?.trim()?.takeIf { it.isNotEmpty() } }
    val safeWebsite = remember(place.website) { MapsPlaceContactUtils.sanitizeWebsiteUrl(place.website) }
    val websiteHost = remember(safeWebsite) { safeWebsite?.let(MapsPlaceContactUtils::formatWebsiteHost) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val formattedCoords = MapsProjection.formatCoordinates(place.point)
                Text(place.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                if (address.isNotEmpty()) {
                    Text(address, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (address != formattedCoords && place.name.trim() != formattedCoords) {
                    Text(
                        text = formattedCoords,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (onName != null) {
                val rename = MapsPlacement.Button.RENAME
                TextButton(onClick = onName, modifier = Modifier.trackMapsPlacement(placements, rename)) { Text(rename.label) }
            }
            val close = MapsPlacement.Button.CLOSE_PLACE
            IconButton(onClick = onClose, modifier = Modifier.trackMapsPlacement(placements, close)) {
                Icon(Icons.Rounded.Close, contentDescription = close.label, tint = colors.onSurfaceVariant)
            }
        }

        if (hours != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Hours",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Text(
                    text = hours,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onDirections,
                enabled = canRequestDirections,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = AlphaElectricBlue, contentColor = Color.White),
            ) {
                Icon(Icons.Rounded.Directions, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Directions")
            }
            if (isSaved || place.canKeepOrShare) {
                IconButton(onClick = onToggleSave, enabled = savedReadable, modifier = Modifier.background(colors.surfaceContainerHigh, CircleShape)) {
                    Icon(
                        imageVector = if (isSaved) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                        contentDescription = if (isSaved) "Remove from saved places" else "Save place",
                        tint = colors.onSurface,
                    )
                }
            }
            if (place.canKeepOrShare) {
                IconButton(onClick = onShare, modifier = Modifier.background(colors.surfaceContainerHigh, CircleShape)) {
                    Icon(Icons.Rounded.Share, contentDescription = "Share place", tint = colors.onSurface)
                }
            }
        }

        if ((displayPhone != null && dialablePhone != null) || safeWebsite != null) {
            HorizontalDivider(thickness = 0.5.dp, color = colors.outlineVariant)
        }

        if (displayPhone != null && dialablePhone != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Phone,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = displayPhone,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onCallPhone(dialablePhone.digits) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(if (dialablePhone.mainOnly) "Call main number" else "Call", fontWeight = FontWeight.SemiBold)
                }
                if (place.canKeepOrShare) {
                    TextButton(
                        onClick = { onCopyPhone(displayPhone) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Copy", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (safeWebsite != null && websiteHost != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = "Open website") { onOpenWebsite(safeWebsite) }
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Language,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = websiteHost,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun DirectionsSheet(
    placements: MapsPlacements,
    destination: MapPlace?,
    travelMode: TravelMode,
    isLoading: Boolean,
    route: RoutePlan?,
    routeFromFix: Boolean,
    isNavigating: Boolean,
    activeStepIndex: Int,
    onSelectMode: (TravelMode) -> Unit,
    onStartNavigation: () -> Unit,
    onStopNavigation: () -> Unit,
    onClose: () -> Unit,
    supportsGuidance: Boolean = route?.supportsGuidance == true,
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
                        text = if (route.source == MapsDataSource.DIRECT_GEODESIC) {
                            "Straight-line distance ${MapsProjection.formatDistance(route.distanceMeters)}"
                        } else {
                            "${MapsProjection.formatDuration(route.durationSeconds)} | ${MapsProjection.formatDistance(route.distanceMeters)}"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                }
            }
            val close = MapsPlacement.Button.CLOSE_DIRECTIONS
            IconButton(onClick = onClose, modifier = Modifier.trackMapsPlacement(placements, close).size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = close.label, tint = colors.onSurfaceVariant)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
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
                    selected = selected,
                    onClick = { onSelectMode(mode) },
                    enabled = !isNavigating,
                    modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                    shape = CircleShape,
                    color = if (selected) AlphaElectricBlue else colors.surfaceContainer,
                    border = BorderStroke(1.dp, if (selected) AlphaElectricBlue else colors.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (selected) Color.White else colors.onSurface,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) Color.White else colors.onSurface,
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
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.onSurface)
                Text("Calculating route…", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        } else if (route != null) {
            if (!supportsGuidance || !routeFromFix) {
                Text(
                    text = when {
                        route.source == MapsDataSource.DIRECT_GEODESIC ->
                            "No route available. The line shows distance only."
                        !supportsGuidance -> "Route preview only. Turn guidance is unavailable."
                        else -> "Preview from the selected starting point. Use your current location for guidance."
                    },
                    color = colors.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Button(
                    onClick = if (isNavigating) onStopNavigation else onStartNavigation,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaElectricBlue, contentColor = Color.White),
                ) {
                    Icon(Icons.Rounded.Navigation, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isNavigating) "Stop guidance" else "Start")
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
                            .semantics(mergeDescendants = true) { if (isNavigating) selected = active }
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
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) colors.onSurface else colors.onSurfaceVariant,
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

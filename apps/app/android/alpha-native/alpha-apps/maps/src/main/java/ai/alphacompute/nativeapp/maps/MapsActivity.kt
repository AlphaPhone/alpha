package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MapsActivity : ScreenActionActivity<MapsScreenFrame>() {
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaMapsDatabase
    private lateinit var remoteService: MapsRemoteService
    private lateinit var tileLoader: AndroidMapsTileLoader
    private lateinit var locationTracker: AndroidMapsLocationTracker
    private lateinit var store: MapsStore
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: MapsUiState? = null
    private val screenFrames = MapsScreenFrames()

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        store.setLocationPermissionGranted(granted)
        if (granted) {
            locationTracker.start()
            store.recenterOnUserLocation()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "maps")
        database = AlphaMapsDatabase(applicationContext)
        remoteService = HybridMapsRemoteService(
            cloudProbe = AndroidMapsPlatformBrokerProbe(applicationContext),
            httpGateway = AndroidMapsHttpGateway(),
        )
        tileLoader = AndroidMapsTileLoader(applicationContext)
        store = MapsStore(
            remoteService = remoteService,
            persistence = SqliteSavedPlacesPersistence(database),
        )
        locationTracker = AndroidMapsLocationTracker(
            context = applicationContext,
            onLocationFix = store::onUserLocationUpdated,
        )
        store.setLocationPermissionGranted(locationTracker.hasLocationPermission())

        handleIncomingIntent(intent)

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { MapsContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(enabled = uiState.activeSheet != MapsSheet.NONE || uiState.isNavigating) {
                    when {
                        uiState.isNavigating -> store.stopNavigation()
                        uiState.activeSheet == MapsSheet.DIRECTIONS -> store.clearDirections()
                        else -> store.setActiveSheet(MapsSheet.NONE)
                    }
                }

                MapsScreen(
                    uiState = uiState,
                    tileLoader = tileLoader,
                    onSearchQueryChange = store::updateSearchQuery,
                    onSubmitSearch = { lifecycleScope.launch { store.submitSearch() } },
                    onClearSearch = store::clearSearch,
                    onPanAndZoom = { dx, dy, zoomFactor, tileSize ->
                        store.panAndZoom(dx, dy, zoomFactor, tileSize)
                    },
                    onZoomIn = { store.zoomBy(1.0) },
                    onZoomOut = { store.zoomBy(-1.0) },
                    onRecenterGps = { handleGpsRecenterTap() },
                    onLongPressMap = { point -> store.dropPin(point) },
                    onSelectPlace = { place -> store.selectPlace(place) },
                    onSelectSavedPlace = store::selectSavedPlace,
                    onSaveSelectedPlace = { slot -> store.saveSelectedPlace(slot) },
                    onDeleteSavedPlace = store::deleteSavedPlace,
                    onOpenSavedPlaces = { store.setActiveSheet(MapsSheet.SAVED_PLACES) },
                    onRequestDirections = { mode ->
                        lifecycleScope.launch { store.requestDirectionsToSelected(mode) }
                    },
                    onStartNavigation = store::startNavigation,
                    onAdvanceNavigationStep = store::advanceNavigationStep,
                    onStopNavigation = store::stopNavigation,
                    onClearDirections = store::clearDirections,
                    onCloseSheet = { store.setActiveSheet(MapsSheet.NONE) },
                    onShareSelectedPlace = { shareSelectedPlace() },
                    onDismissStatus = store::dismissStatusMessage,
                )

                SideEffect {
                    displayedState = uiState
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        remoteService.connect()
        contextPublisher.connect()
        if (locationTracker.hasLocationPermission()) {
            store.setLocationPermissionGranted(true)
            locationTracker.start()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        locationTracker.stop()
        contextPublisher.disconnect()
        remoteService.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        tileLoader.close()
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    override fun currentScreen(): MapsScreenFrame? {
        val state = displayedState?.takeIf { it === store.uiState.value }
        return screenFrames.capture(state).also(::screenRendered)
    }

    override fun describeScreen(state: MapsScreenFrame) = store.mapsScreenSurface(state)

    private fun handleGpsRecenterTap() {
        if (!locationTracker.hasLocationPermission()) {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
            return
        }
        locationTracker.start()
        if (!store.recenterOnUserLocation()) {
            store.setLocationPermissionGranted(true)
        }
    }

    private fun shareSelectedPlace() {
        val place = store.uiState.value.selectedPlace ?: return
        val coords = MapsProjection.formatCoordinates(place.point)
        val osmLink = "https://www.openstreetmap.org/?mlat=${place.point.latitude}&mlon=${place.point.longitude}#map=16/${place.point.latitude}/${place.point.longitude}"
        val body = "${place.name}\n${place.address.ifBlank { coords }}\n$osmLink"
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, place.name)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        runCatching { startActivity(Intent.createChooser(shareIntent, "Share location")) }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            lifecycleScope.launch { MapsAgentOpenHandler.apply(store, verified) }
            return
        }
        val parsed = MapsIntentParser.parseUri(intent.dataString) ?: return
        if (parsed.targetPoint != null && parsed.query.isNullOrBlank()) {
            store.dropPin(parsed.targetPoint, label = parsed.label)
            if (parsed.zoom != null) {
                store.focusCamera(parsed.targetPoint, zoom = parsed.zoom)
            }
            if (parsed.startNavigation) {
                lifecycleScope.launch {
                    store.requestDirectionsToSelected(parsed.travelMode)
                    store.startNavigation()
                }
            }
            return
        }
        if (!parsed.query.isNullOrBlank()) {
            if (parsed.targetPoint != null) {
                store.focusCamera(parsed.targetPoint, zoom = parsed.zoom)
            }
            lifecycleScope.launch {
                val results = store.submitSearch(parsed.query)
                if (parsed.startNavigation) {
                    results.firstOrNull()?.let { first ->
                        store.selectPlace(first)
                        store.requestDirectionsToSelected(parsed.travelMode)
                        store.startNavigation()
                    }
                }
            }
        }
    }
}

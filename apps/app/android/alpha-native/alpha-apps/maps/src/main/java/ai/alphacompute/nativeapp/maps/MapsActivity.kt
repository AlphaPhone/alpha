package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
    private var displayedStyle: MapTileStyle? = null
    private var foregroundVisit: Any? = null
    private var locatingTimeoutJob: Job? = null
    private var quietFixRequestedThisStart = false
    private val screenFrames = MapsScreenFrames()
    private val searchPills = SearchPillFrames<MapsUiState> { it.searchQuery }
    private val placements = MapsPlacements { currentScreen() }
    private val mounted = MutableStateFlow<MapsScreenFrame?>(null)

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        store.setLocationPermissionGranted(granted)
        if (granted) {
            triggerRecenterOnUserLocation()
        } else {
            store.onLocationPermissionDenied()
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
            onLocationFix = { point, accuracy, isApproximate ->
                locatingTimeoutJob?.cancel()
                locatingTimeoutJob = null
                store.onUserLocationUpdated(point, accuracy, isApproximate)
            },
        )
        val hasPermission = locationTracker.hasLocationPermission()
        store.setLocationPermissionGranted(hasPermission)
        remoteService.connect()
        if (hasPermission && locationTracker.isLocationEnabled()) {
            locationTracker.readLastKnownLocation()?.let { fix ->
                store.onUserLocationUpdated(fix.point, fix.accuracyMeters, fix.isApproximate)
            }
            locationTracker.start()
        }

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
                    placements = placements,
                    onSearchPillPlaced = { pill, visible ->
                        searchPills.placed(pill, visible)
                        currentScreen()
                    },
                    onScreenRendered = { style ->
                        displayedState = uiState
                        displayedStyle = style
                        currentScreen()
                    },
                    onSearchQueryChange = store::updateSearchQuery,
                    onSubmitSearch = { lifecycleScope.launch { store.submitSearch() } },
                    onClearSearch = store::clearSearch,
                    onPanAndZoom = { dx, dy, zoomFactor, tileSize ->
                        store.panAndZoom(dx, dy, zoomFactor, tileSize)
                    },
                    onZoomIn = { store.zoomBy(1.0) },
                    onZoomOut = { store.zoomBy(-1.0) },
                    onSetMapStyle = store::setMapStyle,
                    onRecenterGps = { handleGpsRecenterTap() },
                    onLongPressMap = { point -> store.dropPin(point) },
                    onSelectPlace = { place -> store.selectPlace(place) },
                    onSelectSavedPlace = store::selectSavedPlace,
                    onSaveSelectedPlace = { slot -> store.saveSelectedPlace(slot) },
                    onDeleteSavedPlace = store::deleteSavedPlace,
                    onRequestDirections = { mode ->
                        lifecycleScope.launch { store.requestDirectionsToSelected(mode) }
                    },
                    onStartNavigation = store::startNavigation,
                    onAdvanceNavigationStep = store::advanceNavigationStep,
                    onStopNavigation = store::stopNavigation,
                    onClearDirections = store::clearDirections,
                    onCloseSheet = { store.setActiveSheet(MapsSheet.NONE) },
                    onShareSelectedPlace = { shareSelectedPlace() },
                    onCallPhone = ::dialPlacePhone,
                    onCopyPhone = ::copyPlacePhone,
                    onOpenWebsite = ::openPlaceWebsite,
                    onDismissStatus = store::dismissStatusMessage,
                )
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
        quietFixRequestedThisStart = false
        syncLocationTrackingIfPermitted()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        syncLocationTrackingIfPermitted()
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        locatingTimeoutJob?.cancel()
        locatingTimeoutJob = null
        quietFixRequestedThisStart = false
        locationTracker.stop()
        contextPublisher.disconnect()
        remoteService.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        locatingTimeoutJob?.cancel()
        locatingTimeoutJob = null
        locationTracker.close()
        tileLoader.close()
        contextPublisher.close()
        database.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        foregroundVisit = if (topResumed) foregroundVisit ?: Any() else null
        searchPills.foregroundChanged(topResumed)
        currentScreen()
    }

    override fun currentScreen(): MapsScreenFrame? {
        val state = displayedState?.takeIf { foregroundVisit != null && it === store.uiState.value && it.canOfferMapControls() }
        val search = searchPills.capture(state?.takeIf { placements.searchVisible() })
        val frame = screenFrames.capture(state, displayedStyle, search, placements.visibleTargets())
        screenRendered(frame)
        mounted.value = frame
        return frame
    }

    override fun describeScreen(state: MapsScreenFrame) = store.mapsScreenSurface(state, ::confirmMountedScreen)

    private suspend fun confirmMountedScreen(
        expected: MapsUiState,
        matches: (MapsScreenFrame) -> Boolean,
    ): Boolean? {
        val visit = foregroundVisit ?: return null
        fun confirmed(live: MapsUiState, rendered: MapsScreenFrame?): Boolean? =
            if (foregroundVisit !== visit || live !== expected) false
            else true.takeIf { rendered != null && rendered.state === expected && matches(rendered) }

        val result = combine(store.uiState, mounted, ::confirmed).first { it != null }
        return true.takeIf { result == true && confirmed(store.uiState.value, currentScreen()) == true }
    }

    private fun syncLocationTrackingIfPermitted() {
        val hasPermission = locationTracker.hasLocationPermission()
        store.setLocationPermissionGranted(hasPermission)
        val policy = MapsInitialLocationPolicy.forStartupSync(
            hasLocationPermission = hasPermission,
            isLocationEnabled = locationTracker.isLocationEnabled(),
        ) ?: return
        locationTracker.start()
        if (!quietFixRequestedThisStart &&
            !store.uiState.value.isLocatingUser &&
            store.uiState.value.userLocation == null
        ) {
            quietFixRequestedThisStart = true
            locationTracker.requestFreshFix(
                allowNetworkFallback = policy.allowNetworkFallback,
                networkGraceMs = policy.networkGraceMs,
            )
        }
    }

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
        triggerRecenterOnUserLocation()
    }

    private fun triggerRecenterOnUserLocation() {
        store.setLocationPermissionGranted(true)
        if (!locationTracker.isLocationEnabled()) {
            store.onDeviceLocationDisabled()
            return
        }
        locationTracker.start()
        val snappedImmediately = store.recenterOnUserLocation()
        locationTracker.requestFreshFix(allowNetworkFallback = true)
        locatingTimeoutJob?.cancel()
        if (!snappedImmediately) {
            locatingTimeoutJob = lifecycleScope.launch {
                delay(GPS_WAIT_SLOW_MS)
                store.onLocationWaitSlow()
            }
        } else {
            locatingTimeoutJob = null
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
        try {
            startActivity(Intent.createChooser(shareIntent, "Share location"))
        } catch (_: ActivityNotFoundException) {
            store.showStatusMessage("No app available to share location.")
        }
    }

    private fun dialPlacePhone(rawPhone: String) {
        val dialable = MapsPlaceContactUtils.sanitizeDialablePhone(rawPhone) ?: return
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialable"))
        try {
            startActivity(dialIntent)
        } catch (_: ActivityNotFoundException) {
            store.showStatusMessage("No phone app available.")
        }
    }

    private fun copyPlacePhone(phone: String) {
        val cleaned = phone.trim()
        if (cleaned.isEmpty()) return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Phone number", cleaned))
        store.showStatusMessage("Copied phone number.")
    }

    private fun openPlaceWebsite(rawWebsite: String) {
        val safeUrl = MapsPlaceContactUtils.sanitizeWebsiteUrl(rawWebsite) ?: return
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(viewIntent)
        } catch (_: ActivityNotFoundException) {
            store.showStatusMessage("No browser available to open website.")
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        remoteService.connect()
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            lifecycleScope.launch {
                MapsAgentOpenHandler.apply(store, verified) {
                    locationTracker.awaitInitialLocation()
                }
            }
            return
        }
        val parsed = MapsIntentParser.parseUri(intent.dataString) ?: return
        lifecycleScope.launch {
            store.handleParsedIntent(parsed) {
                locationTracker.awaitInitialLocation()
            }
        }
    }

    companion object {
        private const val GPS_WAIT_SLOW_MS = 6_000L
    }
}

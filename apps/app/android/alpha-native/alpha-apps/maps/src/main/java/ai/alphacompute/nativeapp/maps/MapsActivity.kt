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
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class MapsTask(application: Application) : AndroidViewModel(application) {
    private val database = AlphaMapsDatabase(application)
    private val remote = HybridMapsRemoteService(AndroidMapsPlatformBrokerProbe(application), AndroidMapsHttpGateway())
    val store = MapsStore(remote, SqliteSavedPlacesPersistence(database), elapsedMs = SystemClock::elapsedRealtime)
    val tiles = AndroidMapsTileLoader(application)
    private val tracker = AndroidMapsLocationTracker(application, ::acceptFix, ::locationLost)
    private var scope: CoroutineScope? = null
    private var expiry: Job? = null
    private var waiting: Job? = null
    private var fine = false
    private var lastRerouteMs: Long? = null
    var pendingIntent: Intent? = null
    var permissionPending = false
    var recenterAfterGrant = false

    fun start() {
        if (scope == null) {
            scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
            tiles.start()
            remote.connect()
        }
        if (!syncLocation()) return
        if (store.currentLocation() == null) {
            val policy = MapsInitialLocationPolicy.forStartupSync(tracker.hasLocationPermission(), tracker.isLocationEnabled())
                ?: return
            tracker.requestFreshFix(policy)
        }
    }

    fun syncLocation(): Boolean {
        if (scope == null) return false
        store.expireFix()
        if (!tracker.hasLocationPermission() || !tracker.isLocationEnabled()) {
            locationLost()
            return false
        }
        if (fine && !tracker.hasFineLocationPermission()) locationLost()
        fine = tracker.hasFineLocationPermission()
        store.setLocationPermissionGranted(true)
        tracker.start()
        return true
    }

    private fun acceptFix(fix: MapsLocationFix) {
        val current = scope ?: return
        waiting?.cancel()
        val offRoute = store.onUserLocationUpdated(fix.point, fix.accuracyMeters, fix.isApproximate, fix.capturedAtMs)
        if (store.uiState.value.userFix != fix) return
        expiry?.cancel()
        expiry = current.launch {
            delay((fix.capturedAtMs + MAPS_MAX_FIX_AGE_MS + 1 - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            store.expireFix()
        }
        val now = SystemClock.elapsedRealtime()
        if (offRoute && lastRerouteMs?.let { now - it < 15_000L } != true) {
            lastRerouteMs = now
            current.launch { store.rerouteActiveNavigation() }
        }
    }

    private fun locationLost() {
        expiry?.cancel()
        waiting?.cancel()
        tracker.stop()
        store.setLocationPermissionGranted(false)
    }

    fun hasPermission() = tracker.hasLocationPermission()

    fun recenter() {
        if (!syncLocation()) {
            if (!hasPermission()) store.onLocationPermissionDenied() else store.onDeviceLocationDisabled()
            return
        }
        waiting?.cancel()
        if (!store.recenterOnUserLocation()) {
            waiting = scope?.launch {
                delay(6_000L)
                store.onLocationWaitSlow()
            }
        }
        tracker.requestFreshFix(MapsLocationFixPolicy(true, AndroidMapsLocationTracker.NETWORK_GRACE_MS))
    }

    fun tryNetwork(shown: MapsUiState) {
        if (store.uiState.value !== shown || !shown.canTryNetwork || !syncLocation() || !store.beginNetworkLookup(shown)) return
        tracker.requestFreshFix(MapsLocationFixPolicy(true, 0L, shareWithBeaconDb = true))
        waiting?.cancel()
        waiting = scope?.launch {
            delay(15_000L)
            store.onLocationWaitSlow()
        }
    }

    fun dismissStatus() {
        if (store.uiState.value.isLocatingUser) {
            waiting?.cancel()
            tracker.cancelFreshFixRequests()
        }
        store.dismissStatusMessage()
    }

    fun search() {
        scope?.launch { store.submitSearch() }
    }

    fun directions(place: MapPlace?, mode: TravelMode) {
        syncLocation()
        if (place == null || store.uiState.value.selectedPlace != place) return
        scope?.launch { store.requestDirectionsToSelected(mode) }
    }

    fun guide(route: RoutePlan?) {
        if (syncLocation()) store.startNavigation(route)
    }

    fun consumeIntent() {
        val intent = pendingIntent ?: return
        val current = scope ?: return
        pendingIntent = null
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            val route = verified.parseTarget()?.firstSegment()?.lowercase() in setOf("directions", "navigate")
            current.launch {
                MapsAgentOpenHandler.apply(store, verified) {
                    if (route) tracker.awaitInitialLocation(15_000L) else tracker.awaitInitialLocation()
                }
            }
            return
        }
        val parsed = MapsIntentParser.parseUri(intent.dataString) ?: return
        current.launch {
            store.handleParsedIntent(parsed) { tracker.awaitInitialLocation(15_000L) }
        }
    }

    fun stop() {
        if (scope == null) return
        scope?.cancel()
        scope = null
        lastRerouteMs = null
        store.retireRequest()
        locationLost()
        tiles.stop()
        remote.disconnect()
    }

    override fun onCleared() {
        stop()
        tracker.close()
        tiles.close()
        database.close()
    }
}

private class LocationDisclosure(val network: MapsUiState? = null)

class MapsActivity : ScreenActionActivity<MapsScreenFrame>() {
    private val task by viewModels<MapsTask>()
    private val store get() = task.store
    private lateinit var contextPublisher: AlphaContextPublisher
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: MapsUiState? = null
    private val screenFrames = MapsScreenFrames()
    private var disclosure by mutableStateOf<LocationDisclosure?>(null)
    private val access by lazy { getSharedPreferences("maps_permission", MODE_PRIVATE) }
    private var displayedStyle: MapTileStyle? = null
    private var foregroundVisit: Any? = null
    private val searchPills = SearchPillFrames<MapsUiState> { it.searchQuery }
    private val placements = MapsPlacements { currentScreen() }
    private val mounted = MutableStateFlow<MapsScreenFrame?>(null)

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        task.permissionPending = false
        if (granted) {
            task.recenterAfterGrant = !isActivityResumed
            if (isActivityResumed) task.recenter()
        } else {
            task.recenterAfterGrant = false
            store.onLocationPermissionDenied()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "maps")
        if (savedInstanceState == null) task.pendingIntent = intent

        setContent {
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                val uiState by store.uiState.collectAsState()
                val contextSnapshot = remember(uiState) { MapsContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot, disclosure) {
                    if (isActivityResumed && disclosure == null) contextPublisher.publish(contextSnapshot)
                    else contextPublisher.clear()
                }
                val shown = uiState
                disclosure?.let { dialog ->
                    val network = dialog.network != null
                    LaunchedEffect(dialog, shown) {
                        if ((network && shown !== dialog.network || !network && shown.locationPermissionGranted) &&
                            disclosure === dialog
                        ) disclosure = null
                    }
                    AlertDialog(
                        onDismissRequest = { disclosure = null },
                        title = { Text(if (network) "Try network location once?" else "Use your location in Maps?") },
                        text = {
                            Text(
                                if (network) {
                                    "BeaconDB can estimate your location from your IP address and nearby Wi-Fi " +
                                        "access point and cell tower identifiers. Maps sends these observations once. " +
                                        "You can keep waiting for GPS instead."
                                } else {
                                    "Maps uses your location for nearby searches and directions. Alpha Cloud and its " +
                                        "map providers receive your searches, search areas and route points. Alpha Cloud " +
                                        "keeps only the kind of request and its result. Maps can also send searches to " +
                                        "OpenStreetMap Nominatim and route points to OSRM. OpenStreetMap and " +
                                        "OpenStreetMap Germany receive requests for the map area you view."
                                },
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                            )
                        },
                        dismissButton = { TextButton(onClick = { disclosure = null }) { Text("Cancel") } },
                        confirmButton = {
                            TextButton(onClick = {
                                if (isActivityResumed && disclosure === dialog) {
                                    disclosure = null
                                    if (dialog.network != null) task.tryNetwork(dialog.network) else askForLocation()
                                }
                            }) { Text(if (network) "Use once" else "Continue") }
                        },
                    )
                }

                BackHandler(enabled = uiState.activeSheet != MapsSheet.NONE || uiState.isNavigating) {
                    when {
                        uiState.isNavigating -> store.stopNavigation()
                        uiState.activeSheet == MapsSheet.DIRECTIONS -> store.clearDirections()
                        else -> store.setActiveSheet(MapsSheet.NONE)
                    }
                }

                val activePlace = uiState.selectedPlace
                val shownRoute = uiState.activeRoute
                MapsScreen(
                    uiState = uiState,
                    tileLoader = task.tiles,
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
                    onSubmitSearch = task::search,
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
                    onRequestDirections = { mode -> task.directions(activePlace, mode) },
                    onStartNavigation = { if (isActivityResumed) task.guide(shownRoute) },
                    onAdvanceNavigationStep = store::advanceNavigationStep,
                    onStopNavigation = store::stopNavigation,
                    onClearDirections = store::clearDirections,
                    onCloseSheet = { store.setActiveSheet(MapsSheet.NONE) },
                    onShareSelectedPlace = { if (activePlace == store.uiState.value.selectedPlace) shareSelectedPlace() },
                    onCallPhone = { if (activePlace != null && activePlace == store.uiState.value.selectedPlace) dialPlacePhone(it) },
                    onCopyPhone = { if (activePlace != null && activePlace == store.uiState.value.selectedPlace) copyPlacePhone(it) },
                    onOpenWebsite = { if (activePlace != null && activePlace == store.uiState.value.selectedPlace) openPlaceWebsite(it) },
                    onDismissStatus = task::dismissStatus,
                    onTryNetwork = {
                        if (isActivityResumed && shown.canTryNetwork && store.uiState.value === shown) {
                            disclosure = LocationDisclosure(shown)
                        }
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        disclosure = null
        task.pendingIntent = intent
        if (isActivityResumed) {
            task.syncLocation()
            task.consumeIntent()
        }
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
        task.start()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        task.syncLocation()
        if (task.recenterAfterGrant) {
            task.recenterAfterGrant = false
            if (task.hasPermission()) task.recenter()
        }
        task.consumeIntent()
    }

    override fun onPause() {
        isActivityResumed = false
        disclosure = null
        displayedState = null
        currentScreen()
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) task.stop()
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        foregroundVisit = if (topResumed) foregroundVisit ?: Any() else null
        searchPills.foregroundChanged(topResumed)
        currentScreen()
    }

    override fun currentScreen(): MapsScreenFrame? {
        val state = displayedState?.takeIf {
            foregroundVisit != null && isActivityResumed && disclosure == null && !task.permissionPending &&
                task.pendingIntent == null && it === store.uiState.value && it.canOfferMapControls()
        }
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

    private fun handleGpsRecenterTap() {
        if (!isActivityResumed || disclosure != null) return
        when (store.uiState.value.locateAction(task.hasPermission(), access.getBoolean("asked", false), task.permissionPending)) {
            LocateAction.IGNORE -> Unit
            LocateAction.EXPLAIN -> disclosure = LocationDisclosure()
            LocateAction.RECENTER -> task.recenter()
            LocateAction.SETTINGS -> {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                task.recenterAfterGrant = runCatching { startActivity(intent) }.isSuccess
                if (!task.recenterAfterGrant) store.showStatusMessage("App settings unavailable.")
            }
        }
    }

    private fun askForLocation() {
        if (task.hasPermission() || task.permissionPending || !isActivityResumed) return
        task.permissionPending = true
        access.edit().putBoolean("asked", true).apply()
        locationPermissionLauncher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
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
        } catch (_: SecurityException) {
            store.showStatusMessage("Sharing location is unavailable.")
        }
    }

    private fun dialPlacePhone(rawPhone: String) {
        val dialable = MapsPlaceContactUtils.sanitizeDialablePhone(rawPhone) ?: return
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialable"))
        try {
            startActivity(dialIntent)
        } catch (_: ActivityNotFoundException) {
            store.showStatusMessage("No phone app available.")
        } catch (_: SecurityException) {
            store.showStatusMessage("This device cannot open the phone app.")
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
        } catch (_: SecurityException) {
            store.showStatusMessage("This device cannot open the website.")
        }
    }
}

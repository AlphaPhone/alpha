package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class MapsSheet {
    NONE,
    SEARCH_RESULTS,
    SAVED_PLACES,
    PLACE_DETAIL,
    DIRECTIONS,
}

sealed interface RerouteOutcome {
    data class Rerouted(val route: RoutePlan) : RerouteOutcome
    data object NoRoute : RerouteOutcome
    data object Unavailable : RerouteOutcome
}

data class MapsUiState(
    val cameraCenter: GeoPoint = GeoPoint(37.7749, -122.4194),
    val zoom: Double = 13.0,
    val userLocation: GeoPoint? = null,
    val userAccuracyMeters: Float? = null,
    val isFollowingUser: Boolean = false,
    val isLocatingUser: Boolean = false,
    val locationPermissionGranted: Boolean = false,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchResults: List<MapPlace> = emptyList(),
    val searchSource: MapsDataSource? = null,
    val searchAttribution: String = "",
    val selectedPlace: MapPlace? = null,
    val savedPlaces: List<SavedPlaceEntry> = emptyList(),
    val activeSheet: MapsSheet = MapsSheet.NONE,
    val travelMode: TravelMode = TravelMode.DRIVE,
    val isLoadingRoute: Boolean = false,
    val activeRoute: RoutePlan? = null,
    val isNavigating: Boolean = false,
    val activeStepIndex: Int = 0,
    val statusMessage: String? = null,
) {
    val homePlace: SavedPlaceEntry?
        get() = savedPlaces.firstOrNull { it.slot == SavedPlaceSlot.HOME }

    val workPlace: SavedPlaceEntry?
        get() = savedPlaces.firstOrNull { it.slot == SavedPlaceSlot.WORK }

    val favoritePlaces: List<SavedPlaceEntry>
        get() = savedPlaces.filter { it.slot == SavedPlaceSlot.FAVORITE }

    val currentNavigationStep: RouteStep?
        get() = activeRoute?.steps?.getOrNull(activeStepIndex)
}

class MapsStore(
    private val remoteService: MapsRemoteService,
    private val persistence: SavedPlacesPersistence = InMemorySavedPlacesPersistence(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _uiState = MutableStateFlow(
        MapsUiState(savedPlaces = persistence.loadAll()),
    )
    val uiState: StateFlow<MapsUiState> = _uiState.asStateFlow()

    private var idCounter = 1L
    internal var requestId = 0L
        private set

    internal fun retireRequest(): Long {
        requestId++
        _uiState.update { if (it.isSearching || it.isLoadingRoute) it.copy(isSearching = false, isLoadingRoute = false) else it }
        return requestId
    }

    fun updateSearchQuery(query: String) {
        if (_uiState.value.searchQuery == query) return
        clearSearch()
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun clearSearch() {
        retireRequest()
        _uiState.update {
            it.copy(
                searchQuery = "",
                searchResults = emptyList(),
                searchSource = null,
                searchAttribution = "",
                activeSheet = if (it.activeSheet == MapsSheet.SEARCH_RESULTS) MapsSheet.NONE else it.activeSheet,
                statusMessage = null,
            )
        }
    }

    suspend fun submitSearch(explicitQuery: String = _uiState.value.searchQuery): List<MapPlace> =
        search(explicitQuery, retireRequest())

    internal suspend fun search(explicitQuery: String, request: Long): List<MapPlace> {
        if (request != requestId) return emptyList()
        val trimmed = explicitQuery.trim()
        if (trimmed.isEmpty()) return emptyList()

        val directCoord = MapsProjection.parseCoordinateQuery(trimmed)
        if (directCoord != null) {
            val pin = MapPlace(
                id = "pin-${nowMs()}-${++idCounter}",
                name = MapsProjection.formatCoordinates(directCoord),
                address = "Pinned coordinates",
                category = "Pin",
                point = directCoord,
            )
            showPlace(pin, centerCamera = true)
            return listOf(pin)
        }

        _uiState.update {
            it.copy(
                searchQuery = trimmed,
                isSearching = true,
                statusMessage = null,
            )
        }
        val near = _uiState.value.userLocation ?: _uiState.value.cameraCenter
        val outcome = try {
            remoteService.searchPlaces(trimmed, near)
        } catch (e: CancellationException) {
            if (request == requestId) _uiState.update { it.copy(isSearching = false) }
            throw e
        } catch (_: Exception) {
            if (request != requestId) return emptyList()
            _uiState.update {
                it.copy(
                    isSearching = false,
                    statusMessage = "Search failed. Check your connection.",
                )
            }
            return emptyList()
        }

        if (request != requestId) return emptyList()
        val firstPoint = outcome.places.firstOrNull()?.point
        _uiState.update { state ->
            state.copy(
                isSearching = false,
                searchResults = outcome.places,
                searchSource = outcome.source,
                searchAttribution = outcome.attribution,
                activeSheet = if (outcome.places.isNotEmpty()) MapsSheet.SEARCH_RESULTS else state.activeSheet,
                cameraCenter = firstPoint ?: state.cameraCenter,
                zoom = if (firstPoint != null) state.zoom.coerceAtLeast(13.5) else state.zoom,
                isFollowingUser = if (firstPoint != null) false else state.isFollowingUser,
                statusMessage = if (outcome.places.isEmpty()) "No places found for \"$trimmed\"." else null,
            )
        }
        return outcome.places
    }

    fun selectPlace(place: MapPlace, centerCamera: Boolean = true) {
        retireRequest()
        showPlace(place, centerCamera)
    }

    private fun showPlace(place: MapPlace, centerCamera: Boolean) {
        _uiState.update { state ->
            state.copy(
                selectedPlace = place,
                activeSheet = MapsSheet.PLACE_DETAIL,
                activeRoute = null,
                isNavigating = false,
                activeStepIndex = 0,
                cameraCenter = if (centerCamera) place.point else state.cameraCenter,
                zoom = if (centerCamera) state.zoom.coerceAtLeast(15.0) else state.zoom,
                isFollowingUser = if (centerCamera) false else state.isFollowingUser,
                statusMessage = null,
            )
        }
    }

    fun dropPin(point: GeoPoint, label: String? = null) {
        if (_uiState.value.isNavigating) return
        val formatted = MapsProjection.formatCoordinates(point)
        val pin = MapPlace(
            id = "pin-${nowMs()}-${++idCounter}",
            name = label?.trim()?.takeIf { it.isNotEmpty() } ?: "Dropped Pin",
            address = formatted,
            category = "Pin",
            point = point,
        )
        selectPlace(pin, centerCamera = true)
    }

    fun selectSavedPlace(entry: SavedPlaceEntry) {
        selectPlace(
            MapPlace(
                id = entry.id,
                name = entry.name,
                address = entry.address,
                category = entry.slot.label,
                point = entry.point,
                providerId = entry.providerId,
            ),
            centerCamera = true,
        )
    }

    fun saveSelectedPlace(slot: SavedPlaceSlot): SavedPlaceEntry? {
        val place = _uiState.value.selectedPlace ?: return null
        val entry = SavedPlaceEntry(
            id = when (slot) {
                SavedPlaceSlot.HOME -> "slot-home"
                SavedPlaceSlot.WORK -> "slot-work"
                SavedPlaceSlot.FAVORITE -> place.id.ifBlank { "fav-${nowMs()}-${++idCounter}" }
            },
            name = place.name,
            address = place.address.ifBlank { MapsProjection.formatCoordinates(place.point) },
            category = place.category,
            slot = slot,
            point = place.point,
            providerId = place.providerId,
            providerPlaceId = place.id,
            updatedEpochMs = nowMs(),
        )
        persistence.upsert(entry)
        val refreshed = persistence.loadAll()
        _uiState.update {
            it.copy(
                savedPlaces = refreshed,
                statusMessage = "Saved as ${slot.label}.",
            )
        }
        return entry
    }

    fun deleteSavedPlace(id: String) {
        persistence.delete(id)
        _uiState.update { it.copy(savedPlaces = persistence.loadAll()) }
    }

    fun isSelectedPlaceFavorite(): Boolean {
        val selected = _uiState.value.selectedPlace ?: return false
        return _uiState.value.savedPlaces.any { saved ->
            saved.id == selected.id ||
                (saved.point.latitude == selected.point.latitude && saved.point.longitude == selected.point.longitude)
        }
    }

    suspend fun requestDirectionsToSelected(
        mode: TravelMode = _uiState.value.travelMode,
        explicitOrigin: GeoPoint? = null,
    ): RoutePlan? = directions(mode, explicitOrigin, retireRequest())

    internal suspend fun directions(mode: TravelMode, explicitOrigin: GeoPoint?, request: Long): RoutePlan? {
        if (request != requestId) return null
        val stateBefore = _uiState.value
        val destination = stateBefore.selectedPlace ?: return null
        val origin = explicitOrigin ?: stateBefore.userLocation ?: stateBefore.cameraCenter
        val sameAsDestination = MapsProjection.haversineMeters(origin, destination.point) < MIN_ROUTE_ORIGIN_DISTANCE_METERS
        if (explicitOrigin == null && stateBefore.userLocation == null && sameAsDestination) {
            _uiState.update {
                it.copy(
                    travelMode = mode,
                    isLoadingRoute = false,
                    activeRoute = null,
                    isNavigating = false,
                    activeSheet = MapsSheet.PLACE_DETAIL,
                    statusMessage = if (it.locationPermissionGranted) {
                        "Waiting for your current location to compute directions."
                    } else {
                        "Enable location access to get directions from your current position."
                    },
                )
            }
            return null
        }
        _uiState.update {
            it.copy(
                travelMode = mode,
                activeRoute = null,
                activeStepIndex = 0,
                isNavigating = false,
                isLoadingRoute = true,
                activeSheet = MapsSheet.DIRECTIONS,
                statusMessage = null,
            )
        }
        val route = try {
            remoteService.fetchRoute(origin, destination.point, mode)
        } catch (e: CancellationException) {
            if (request == requestId) _uiState.update { it.copy(isLoadingRoute = false) }
            throw e
        } catch (_: Exception) {
            if (request != requestId) return null
            _uiState.update {
                it.copy(
                    isLoadingRoute = false,
                    statusMessage = "Unable to compute directions.",
                )
            }
            return null
        }

        if (request != requestId) return null
        _uiState.update { state ->
            state.copy(
                isLoadingRoute = false,
                activeRoute = route,
                activeStepIndex = 0,
                statusMessage = if (route == null) "No route available." else null,
            )
        }
        return route
    }

    suspend fun handleParsedIntent(
        parsed: ParsedMapsIntent,
        awaitLocation: suspend () -> GeoPoint? = { _uiState.value.userLocation },
    ) {
        val preIntentUserLocation = _uiState.value.userLocation
        if (parsed.targetPoint != null && parsed.query.isNullOrBlank()) {
            dropPin(parsed.targetPoint, label = parsed.label)
            if (parsed.zoom != null) {
                focusCamera(parsed.targetPoint, zoom = parsed.zoom)
            }
            if (parsed.startNavigation) {
                startNavigationFromRealLocation(parsed.travelMode, preIntentUserLocation, awaitLocation)
            }
            return
        }
        if (!parsed.query.isNullOrBlank()) {
            if (parsed.targetPoint != null) {
                focusCamera(parsed.targetPoint, zoom = parsed.zoom)
            }
            val results = submitSearch(parsed.query)
            if (parsed.startNavigation) {
                val first = results.firstOrNull() ?: return
                selectPlace(first)
                startNavigationFromRealLocation(parsed.travelMode, preIntentUserLocation, awaitLocation)
            }
        }
    }

    private suspend fun startNavigationFromRealLocation(
        mode: TravelMode,
        preIntentUserLocation: GeoPoint?,
        awaitLocation: suspend () -> GeoPoint?,
    ) {
        val request = requestId
        val origin = preIntentUserLocation ?: _uiState.value.userLocation ?: awaitLocation()
        if (request != requestId) return
        if (origin == null) {
            _uiState.update {
                it.copy(
                    travelMode = mode,
                    isLoadingRoute = false,
                    activeRoute = null,
                    isNavigating = false,
                    activeSheet = MapsSheet.PLACE_DETAIL,
                    statusMessage = if (it.locationPermissionGranted) {
                        "Waiting for your current location to start navigation."
                    } else {
                        "Enable location access to start navigation from your current position."
                    },
                )
            }
            return
        }
        if (_uiState.value.userLocation == null) {
            _uiState.update { it.copy(userLocation = origin) }
        }
        val route = requestDirectionsToSelected(mode, explicitOrigin = origin)
        if (route != null) {
            startNavigation()
        }
    }

    fun startNavigation() {
        val route = _uiState.value.activeRoute ?: return
        val firstPoint = route.geometry.firstOrNull() ?: _uiState.value.cameraCenter
        _uiState.update { state ->
            state.copy(
                isNavigating = true,
                activeStepIndex = 0,
                cameraCenter = state.userLocation ?: firstPoint,
                zoom = state.zoom.coerceAtLeast(16.0),
                isFollowingUser = true,
                activeSheet = MapsSheet.DIRECTIONS,
            )
        }
    }

    fun advanceNavigationStep() {
        _uiState.update { state ->
            val maxIndex = (state.activeRoute?.steps?.size ?: 1) - 1
            if (state.activeStepIndex < maxIndex) {
                val nextIndex = state.activeStepIndex + 1
                val stepPoint = state.activeRoute?.steps?.getOrNull(nextIndex)?.point
                state.copy(
                    activeStepIndex = nextIndex,
                    cameraCenter = stepPoint ?: state.cameraCenter,
                )
            } else {
                state.copy(
                    isNavigating = false,
                    statusMessage = "Arrived at ${state.selectedPlace?.name ?: "destination"}.",
                )
            }
        }
    }

    fun stopNavigation() {
        retireRequest()
        _uiState.update { it.copy(isNavigating = false, isFollowingUser = false) }
    }

    suspend fun rerouteActiveNavigation(explicitOrigin: GeoPoint? = null): RerouteOutcome? {
        val stateBefore = _uiState.value
        val destination = stateBefore.selectedPlace ?: return null
        if (!stateBefore.isNavigating) return null
        val request = retireRequest()
        val origin = explicitOrigin ?: stateBefore.userLocation ?: return null
        if (MapsProjection.haversineMeters(origin, destination.point) < MIN_ROUTE_ORIGIN_DISTANCE_METERS) {
            _uiState.update {
                it.copy(
                    userLocation = origin,
                    isLoadingRoute = false,
                    statusMessage = "Already at ${destination.name}.",
                )
            }
            return stateBefore.activeRoute?.let { RerouteOutcome.Rerouted(it) }
        }
        _uiState.update {
            it.copy(
                userLocation = origin,
                isLoadingRoute = true,
                statusMessage = null,
            )
        }
        val route = try {
            remoteService.fetchRoute(origin, destination.point, stateBefore.travelMode)
        } catch (e: CancellationException) {
            if (request == requestId) _uiState.update { it.copy(isLoadingRoute = false) }
            throw e
        } catch (_: Exception) {
            if (request != requestId) return null
            _uiState.update {
                it.copy(
                    isLoadingRoute = false,
                    statusMessage = "Unable to reroute right now.",
                )
            }
            return RerouteOutcome.Unavailable
        }
        if (request != requestId) return null
        if (route == null) {
            _uiState.update {
                it.copy(
                    isLoadingRoute = false,
                    statusMessage = "No alternate route available.",
                )
            }
            return RerouteOutcome.NoRoute
        }
        var applied = false
        _uiState.update { state ->
            applied = state.isNavigating && state.selectedPlace == destination
            if (!applied) {
                return@update if (state.selectedPlace == destination) state.copy(isLoadingRoute = false) else state
            }
            state.copy(
                userLocation = origin,
                isLoadingRoute = false,
                activeRoute = route,
                activeStepIndex = 0,
                isNavigating = true,
                isFollowingUser = true,
                cameraCenter = origin,
                zoom = state.zoom.coerceAtLeast(16.0),
                activeSheet = MapsSheet.DIRECTIONS,
                statusMessage = "Route updated.",
            )
        }
        return if (applied) RerouteOutcome.Rerouted(route) else null
    }

    fun clearDirections() {
        retireRequest()
        _uiState.update { state ->
            state.copy(
                activeRoute = null,
                isNavigating = false,
                activeStepIndex = 0,
                activeSheet = if (state.selectedPlace != null) MapsSheet.PLACE_DETAIL else MapsSheet.NONE,
            )
        }
    }

    fun setActiveSheet(sheet: MapsSheet) {
        retireRequest()
        _uiState.update { state ->
            state.copy(
                activeSheet = sheet,
                selectedPlace = if (sheet == MapsSheet.NONE) null else state.selectedPlace,
                activeRoute = if (sheet == MapsSheet.NONE) null else state.activeRoute,
                isNavigating = if (sheet == MapsSheet.NONE) false else state.isNavigating,
            )
        }
    }

    fun onUserLocationUpdated(
        point: GeoPoint,
        accuracyMeters: Float?,
        isApproximate: Boolean = false,
    ) {
        _uiState.update { state ->
            val hadLocation = state.userLocation != null
            val shouldSnap = state.isFollowingUser ||
                state.isLocatingUser ||
                (!hadLocation && state.selectedPlace == null && state.searchResults.isEmpty())
            val nextZoom = when {
                !shouldSnap -> state.zoom
                state.isLocatingUser || state.isFollowingUser -> {
                    val recenterZoom = if (isApproximate && (accuracyMeters == null || accuracyMeters > APPROXIMATE_CITY_ACCURACY_METERS)) {
                        APPROXIMATE_RECENTER_ZOOM
                    } else {
                        RECENTER_ZOOM
                    }
                    state.zoom.coerceAtLeast(recenterZoom)
                }
                !hadLocation -> 15.0
                else -> state.zoom
            }
            val nextStep = if (state.isNavigating && state.activeRoute != null) {
                computeNearestUpcomingStep(point, state.activeRoute, state.activeStepIndex)
            } else {
                state.activeStepIndex
            }
            val clearedStatus = if (
                state.statusMessage == FINDING_LOCATION_MESSAGE ||
                state.statusMessage == WAITING_FOR_GPS_MESSAGE ||
                state.statusMessage == DEVICE_LOCATION_OFF_MESSAGE
            ) {
                null
            } else {
                state.statusMessage
            }
            state.copy(
                userLocation = point,
                userAccuracyMeters = accuracyMeters,
                isLocatingUser = false,
                cameraCenter = if (shouldSnap) point else state.cameraCenter,
                zoom = nextZoom,
                activeStepIndex = nextStep,
                statusMessage = clearedStatus,
            )
        }
    }

    fun setLocationPermissionGranted(granted: Boolean) {
        if (!granted && _uiState.value.locationPermissionGranted) retireRequest()
        _uiState.update { state ->
            state.copy(
                userLocation = if (granted) state.userLocation else null,
                userAccuracyMeters = if (granted) state.userAccuracyMeters else null,
                locationPermissionGranted = granted,
                isLocatingUser = if (granted) state.isLocatingUser else false,
                isFollowingUser = if (granted) state.isFollowingUser else false,
            )
        }
    }

    fun onLocationPermissionDenied() {
        setLocationPermissionGranted(false)
        _uiState.update { it.copy(statusMessage = LOCATION_PERMISSION_NEEDED_MESSAGE) }
    }

    fun onDeviceLocationDisabled() {
        _uiState.update {
            it.copy(
                isLocatingUser = false,
                isFollowingUser = false,
                statusMessage = DEVICE_LOCATION_OFF_MESSAGE,
            )
        }
    }

    fun onLocationWaitSlow() {
        _uiState.update { state ->
            if (!state.isLocatingUser || state.userLocation != null) return@update state
            state.copy(statusMessage = WAITING_FOR_GPS_MESSAGE)
        }
    }

    fun recenterOnUserLocation(): Boolean {
        val loc = _uiState.value.userLocation
        if (loc == null) {
            _uiState.update {
                it.copy(
                    isFollowingUser = true,
                    isLocatingUser = true,
                    statusMessage = FINDING_LOCATION_MESSAGE,
                )
            }
            return false
        }
        _uiState.update {
            val nextStatus = if (
                it.statusMessage == FINDING_LOCATION_MESSAGE ||
                it.statusMessage == WAITING_FOR_GPS_MESSAGE ||
                it.statusMessage == DEVICE_LOCATION_OFF_MESSAGE
            ) {
                null
            } else {
                it.statusMessage
            }
            it.copy(
                cameraCenter = loc,
                zoom = it.zoom.coerceAtLeast(RECENTER_ZOOM),
                isFollowingUser = true,
                isLocatingUser = false,
                statusMessage = nextStatus,
            )
        }
        return true
    }

    fun panAndZoom(
        deltaX: Float,
        deltaY: Float,
        zoomFactor: Float,
        renderTileSize: Double = MapsProjection.BASE_TILE_SIZE,
    ) {
        _uiState.update { state ->
            val nextZoom = if (zoomFactor != 1f && zoomFactor > 0f) {
                MapsProjection.clampZoom(state.zoom + kotlin.math.ln(zoomFactor.toDouble()) / kotlin.math.ln(2.0))
            } else {
                state.zoom
            }
            val nextCenter = if (deltaX != 0f || deltaY != 0f) {
                MapsProjection.panCenterByPixels(state.cameraCenter, nextZoom, deltaX, deltaY, renderTileSize)
            } else {
                state.cameraCenter
            }
            val nextStatus = if (
                state.statusMessage == FINDING_LOCATION_MESSAGE ||
                state.statusMessage == WAITING_FOR_GPS_MESSAGE
            ) {
                null
            } else {
                state.statusMessage
            }
            state.copy(
                cameraCenter = nextCenter,
                zoom = nextZoom,
                isFollowingUser = false,
                isLocatingUser = false,
                statusMessage = nextStatus,
            )
        }
    }

    fun zoomBy(delta: Double) {
        _uiState.update { state ->
            state.copy(zoom = MapsProjection.clampZoom(state.zoom + delta))
        }
    }

    fun focusCamera(point: GeoPoint, zoom: Double? = null) {
        _uiState.update { state ->
            state.copy(
                cameraCenter = point,
                zoom = zoom?.let { MapsProjection.clampZoom(it) } ?: state.zoom,
                isFollowingUser = false,
            )
        }
    }

    fun dismissStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun showStatusMessage(message: String) {
        val cleaned = message.trim()
        if (cleaned.isNotEmpty()) {
            _uiState.update { it.copy(statusMessage = cleaned) }
        }
    }

    private fun computeNearestUpcomingStep(
        here: GeoPoint,
        route: RoutePlan,
        currentIndex: Int,
    ): Int {
        if (route.steps.isEmpty()) return 0
        val currentStep = route.steps.getOrNull(currentIndex) ?: return currentIndex
        val distToStep = MapsProjection.haversineMeters(here, currentStep.point)
        return if (distToStep <= 40.0 && currentIndex + 1 < route.steps.size) {
            currentIndex + 1
        } else {
            currentIndex
        }
    }

    companion object {
        const val MIN_ROUTE_ORIGIN_DISTANCE_METERS = 5.0
        const val RECENTER_ZOOM = 15.5
        const val APPROXIMATE_RECENTER_ZOOM = 13.5
        const val APPROXIMATE_CITY_ACCURACY_METERS = 500f
        const val FINDING_LOCATION_MESSAGE = "Finding location..."
        const val WAITING_FOR_GPS_MESSAGE = "Waiting for GPS signal"
        const val DEVICE_LOCATION_OFF_MESSAGE = "Location is off in Settings."
        const val LOCATION_PERMISSION_NEEDED_MESSAGE = "Location permission needed"
    }
}

object MapsPlaceContactUtils {
    private const val MAX_URL_LENGTH = 2_048
    private const val MIN_PHONE_DIGITS = 3
    private const val MAX_PHONE_CHARS = 24
    private val whitespaceRegex = Regex("""\s+""")

    fun sanitizeWebsiteUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return null
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Throwable) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "https" && scheme != "http") return null
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty() || !host.contains('.')) return null
        return uri.toASCIIString()
    }

    fun formatWebsiteHost(safeUrl: String): String {
        val host = try {
            URI(safeUrl).host?.trim().orEmpty()
        } catch (_: Throwable) {
            ""
        }
        return host.removePrefix("www.").ifBlank { safeUrl }
    }

    fun sanitizeDialablePhone(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val cleaned = buildString {
            var sawPlus = false
            for (ch in trimmed) {
                when {
                    ch == '+' && isEmpty() && !sawPlus -> {
                        append('+')
                        sawPlus = true
                    }
                    ch in '0'..'9' -> append(ch)
                }
            }
        }
        val digitsCount = cleaned.count { it in '0'..'9' }
        if (digitsCount < MIN_PHONE_DIGITS || cleaned.length > MAX_PHONE_CHARS) return null
        return cleaned
    }

    fun formatOpeningHours(raw: String?): String? {
        val cleaned = raw.orEmpty()
            .filterNot { it.isISOControl() && it != '\n' && it != '\t' }
            .replace(whitespaceRegex, " ")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }
}

object MapsContextBuilder {
    fun fromState(state: MapsUiState): ForegroundContextSnapshot {
        val selected = state.selectedPlace
        val route = state.activeRoute
        val screen = when {
            state.isNavigating -> "navigation"
            route != null -> "directions"
            selected != null -> "place-detail"
            state.activeSheet == MapsSheet.SAVED_PLACES -> "saved-places"
            state.activeSheet == MapsSheet.SEARCH_RESULTS -> "search-results"
            else -> "map"
        }
        val summary = when {
            state.isNavigating && selected != null -> "Navigating to ${selected.name}"
            route != null && selected != null -> "Directions to ${selected.name} (${MapsProjection.formatDuration(route.durationSeconds)})"
            selected != null -> selected.name
            state.searchQuery.isNotBlank() -> "Map search: ${state.searchQuery}"
            else -> "Map at ${MapsProjection.formatCoordinates(state.cameraCenter)}"
        }
        return ForegroundContextSnapshot(
            view = "maps",
            route = "/maps/$screen",
            screen = screen,
            focusedEntityId = selected?.id,
            summary = summary,
            sensitive = false,
            metadata = buildMap {
                put("zoom", String.format(Locale.US, "%.1f", state.zoom))
                put("savedCount", state.savedPlaces.size.toString())
                put("navigating", state.isNavigating.toString())
                if (selected != null) {
                    put("placeName", selected.name)
                }
                if (route != null) {
                    put("travelMode", route.mode.wireName)
                    put("distance", MapsProjection.formatDistance(route.distanceMeters))
                }
            },
        )
    }
}

object MapsAgentOpenHandler {
    suspend fun apply(
        store: MapsStore,
        verified: VerifiedAgentOpen,
        awaitLocation: suspend () -> GeoPoint? = { store.uiState.value.userLocation },
    ): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "maps")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        val lat = target.queryOrPayload("lat", "latitude")?.toDoubleOrNull()
        val lng = target.queryOrPayload("lng", "lon", "longitude")?.toDoubleOrNull()
        val query = target.queryOrPayload("q", "query", "search")
        val name = target.queryOrPayload("name", "label")
        val address = target.queryOrPayload("address", "formattedAddress")
        val providerPlaceId = target.queryOrPayload("providerPlaceId", "placeId")
        val mode = TravelMode.fromWire(target.queryOrPayload("mode", "travelMode"))

        fun retired(): Boolean {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }

        suspend fun directions(place: MapPlace): Boolean {
            store.selectPlace(place)
            val request = store.requestId
            val origin = store.uiState.value.userLocation ?: awaitLocation()
            if (request != store.requestId) return retired()
            val route = store.directions(mode, origin, request)
            if (store.requestId != request) return retired()
            if (segment == "navigate" && route != null) store.startNavigation()
            val navState = when {
                segment == "navigate" && route != null -> "navigating"
                origin == null -> "awaiting-location"
                route == null -> {
                    verified.reply(false, null, "Unavailable")
                    return false
                }
                else -> "awaiting-confirmation"
            }
            verified.reply(true, """{"view":"maps","action":"$segment","state":"$navState","place":"${BinderJsonCodec.escape(place.name)}"}""", null)
            return true
        }

        suspend fun search(query: String): List<MapPlace>? {
            val request = store.retireRequest()
            if (store.uiState.value.userLocation == null) {
                val fix = awaitLocation()
                if (request != store.requestId) return null
                if (fix != null) store.onUserLocationUpdated(fix, accuracyMeters = null, isApproximate = true)
            }
            return store.search(query, request).takeIf { request == store.requestId }
        }

        when (segment) {
            "saved" -> {
                store.setActiveSheet(MapsSheet.SAVED_PLACES)
                verified.reply(true, """{"view":"maps","sheet":"saved"}""", null)
                return true
            }
            "search" -> {
                val searchQuery = query?.takeIf { it.isNotBlank() } ?: name?.takeIf { it.isNotBlank() }
                if (searchQuery.isNullOrBlank()) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
                }
                val found = search(searchQuery) ?: return retired()
                verified.reply(true, """{"view":"maps","query":"${BinderJsonCodec.escape(searchQuery)}","count":${found.size}}""", null)
                return true
            }
            "directions", "navigate" -> {
                if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                    val point = GeoPoint(MapsProjection.clampLatitude(lat), MapsProjection.normalizeLongitude(lng))
                    val targetPlace = MapPlace(
                        id = providerPlaceId?.trim()?.takeIf { it.isNotEmpty() } ?: "agent-${point.latitude}-${point.longitude}",
                        name = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Destination",
                        address = address?.trim()?.takeIf { it.isNotEmpty() } ?: MapsProjection.formatCoordinates(point),
                        category = "Destination",
                        point = point,
                    )
                    return directions(targetPlace)
                }
                val navQuery = query?.takeIf { it.isNotBlank() }
                    ?: name?.takeIf { it.isNotBlank() }
                    ?: address?.takeIf { it.isNotBlank() }
                if (!navQuery.isNullOrBlank()) {
                    val found = search(navQuery) ?: return retired()
                    found.firstOrNull()?.let { return directions(it) }
                }
                verified.reply(false, null, "NotFound")
                return false
            }
            "reroute", "recalculate" -> {
                val current = store.uiState.value
                if (!current.isNavigating || current.selectedPlace == null) {
                    verified.reply(false, """{"view":"maps","action":"reroute","error":"NotNavigating"}""", "NotNavigating")
                    return false
                }
                val request = store.retireRequest()
                val origin = awaitLocation() ?: current.userLocation
                if (request != store.requestId) return retired()
                if (origin == null) {
                    verified.reply(
                        false,
                        """{"view":"maps","action":"reroute","state":"awaiting-location"}""",
                        "LocationUnavailable",
                    )
                    return false
                }
                when (store.rerouteActiveNavigation(explicitOrigin = origin)) {
                    is RerouteOutcome.Rerouted -> {
                        verified.reply(true, """{"view":"maps","action":"reroute","state":"navigating"}""", null)
                        return true
                    }
                    RerouteOutcome.NoRoute -> verified.reply(false, null, "NotFound")
                    RerouteOutcome.Unavailable -> verified.reply(false, null, "Unavailable")
                    null -> verified.reply(false, """{"view":"maps","action":"reroute","error":"NotNavigating"}""", "NotNavigating")
                }
                return false
            }
            "stop", "stop-navigation", "cancel-navigation" -> {
                val current = store.uiState.value
                if (!current.isNavigating) {
                    verified.reply(false, """{"view":"maps","action":"stop","error":"NotNavigating"}""", "NotNavigating")
                    return false
                }
                store.stopNavigation()
                verified.reply(true, """{"view":"maps","action":"stop","state":"stopped"}""", null)
                return true
            }
            "place", null -> {
                if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                    val point = GeoPoint(MapsProjection.clampLatitude(lat), MapsProjection.normalizeLongitude(lng))
                    val targetPlace = MapPlace(
                        id = providerPlaceId?.trim()?.takeIf { it.isNotEmpty() } ?: "agent-${point.latitude}-${point.longitude}",
                        name = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Selected Place",
                        address = address?.trim()?.takeIf { it.isNotEmpty() } ?: MapsProjection.formatCoordinates(point),
                        category = "Place",
                        point = point,
                    )
                    store.selectPlace(targetPlace, centerCamera = true)
                    verified.reply(true, """{"view":"maps","action":"place"}""", null)
                    return true
                }
                val placeQuery = query?.takeIf { it.isNotBlank() }
                    ?: if (segment == "place") name?.takeIf { it.isNotBlank() } ?: address?.takeIf { it.isNotBlank() } else null
                if (!placeQuery.isNullOrBlank()) {
                    val found = search(placeQuery) ?: return retired()
                    if (segment == "place") {
                        found.firstOrNull()?.let { store.selectPlace(it, centerCamera = true) }
                    }
                    verified.reply(true, """{"view":"maps","query":"${BinderJsonCodec.escape(placeQuery)}","count":${found.size}}""", null)
                    return true
                }
                verified.reply(true, """{"view":"maps"}""", null)
                return true
            }
            else -> {
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return false
            }
        }
    }
}

package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.PublicWebLink
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.SelectedObjectContext
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import org.json.JSONException
import org.json.JSONObject

private const val MAX_SAVED = 200
private const val TEMPORARY_NAME = "Name updated. Tap Save to keep this place."
internal const val MAX_PLACE_NAME = 300
private const val UNREADABLE = "Saved places could not be read. Existing data has not been replaced."
private const val NOT_CHANGED = "Saved places could not be changed."

internal fun validPlaceName(raw: String) =
    raw.length <= MAX_PLACE_NAME && raw.isNotBlank() && raw.none { it.isISOControl() }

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

class MapsSearchPane internal constructor(
    internal val size: MapsPlacement.Resize = MapsPlacement.Resize.HALF,
    internal val visit: Any = Any(),
)

data class MapsUiState(
    val cameraCenter: GeoPoint = GeoPoint(37.7749, -122.4194),
    val zoom: Double = 13.0,
    val userFix: MapsLocationFix? = null,
    val cameraFromFix: Boolean = false,
    val autoCenterOnFirstFix: Boolean = true,
    val routeFromFix: Boolean = false,
    val beyondTurn: Boolean = false,
    val isFollowingUser: Boolean = false,
    val isLocatingUser: Boolean = false,
    val locationPermissionGranted: Boolean = false,
    val searchQuery: String = "",
    val searchPane: MapsSearchPane? = null,
    val isSearching: Boolean = false,
    val searchResults: List<MapPlace> = emptyList(),
    val searchSource: MapsDataSource? = null,
    val searchAttribution: String = "",
    val selectedPlace: MapPlace? = null,
    val savedPlaces: List<SavedPlaceEntry> = emptyList(),
    val savedReadable: Boolean = true,
    val activeSheet: MapsSheet = MapsSheet.NONE,
    val travelMode: TravelMode = TravelMode.DRIVE,
    val isLoadingRoute: Boolean = false,
    val activeRoute: RoutePlan? = null,
    val isNavigating: Boolean = false,
    val activeStepIndex: Int = 0,
    val statusMessage: String? = null,
    val cloudSurface: MapsCloudSurface? = null,
    val viewportCopyright: String = "",
) {
    // spec/app/maps/index.md, "A finger held still on the map for half a second drops a pin there, never during guidance"
    internal val canHoldMap: Boolean
        get() = !isNavigating && !isLoadingRoute && activeSheet != MapsSheet.DIRECTIONS

    internal val canGoBack: Boolean
        get() = isNavigating || activeSheet != MapsSheet.NONE || searchPane != null || isSearching || searchQuery.isNotEmpty()

    internal val emptyMapSearch: Boolean
        get() = activeSheet == MapsSheet.NONE && selectedPlace == null && activeRoute == null && canOfferMapControls() &&
            searchQuery.isEmpty() && searchResults.isEmpty()

    val userLocation: GeoPoint? get() = userFix?.point
    val userAccuracyMeters: Float? get() = userFix?.accuracyMeters

    val homePlace: SavedPlaceEntry?
        get() = savedPlaces.firstOrNull { it.slot == SavedPlaceSlot.HOME }

    val workPlace: SavedPlaceEntry?
        get() = savedPlaces.firstOrNull { it.slot == SavedPlaceSlot.WORK }

    val favoritePlaces: List<SavedPlaceEntry>
        get() = savedPlaces.filter { it.slot == SavedPlaceSlot.FAVORITE }

    // spec/app/maps/connection.md, "Google's content is drawn only on Google's own map, whose only credit is the Google Maps badge"
    internal val hasGoogleRasterMap: Boolean
        get() = cloudSurface?.drawsGoogleMap == true

    internal val usesCloudRasterMap: Boolean
        get() = cloudSurface?.drawsCloudMap == true

    internal val googleMapMissing: Boolean
        get() = !hasGoogleRasterMap && (
            cloudSurface?.google == true ||
                selectedPlace?.google == true ||
                activeRoute?.google == true ||
                (activeSheet == MapsSheet.SEARCH_RESULTS && searchResults.any { it.google })
            )

    internal fun canDrawPlaceOnMap(place: MapPlace?): Boolean =
        place != null && !place.unverifiedReference && (
            if (place.google) hasGoogleRasterMap && place.providerId == cloudSurface?.providerId
            else place.canKeepOrShare
        )

    internal fun canRequestDirections(place: MapPlace? = selectedPlace): Boolean =
        place != null && !place.unverifiedReference &&
            (!place.google || (hasGoogleRasterMap && place.providerId == cloudSurface?.providerId))

    internal fun supportsGuidance(route: RoutePlan? = activeRoute): Boolean =
        route != null && route.supportsGuidanceOn(if (hasGoogleRasterMap) cloudSurface?.providerId else null)

    // spec/app/maps/index.md, "The card shares the place or the arrival time, opens its website, or opens it in the phone's maps app"
    internal fun showsPlace(shown: MapPlace?) =
        activeSheet == MapsSheet.PLACE_DETAIL && shown != null && shown === selectedPlace

    internal fun mayExport(shown: MapPlace?) = showsPlace(shown) && shown?.canKeepOrShare == true

    // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    internal fun mayName(place: MapPlace) = savedReadable && mayExport(place) &&
        (savedEntry(place) != null || (place.localPin && savedPlaces.size < MAX_SAVED))

    internal fun savedEntry(place: MapPlace, slot: SavedPlaceSlot? = null) = savedPlaces.firstOrNull {
        (slot == null || slot == it.slot) && it.providerId == place.providerId &&
            !place.unverifiedReference && it.providerId.isGoogleProvider() == place.google && when {
                place.savedId != null && slot == null -> it.id == place.savedId
                place.providerId.isBlank() -> it.point == place.point
                else -> place.id.isNotBlank() && it.providerPlaceId.ifBlank { it.id } == place.id
            }
    }

    val currentNavigationStep: RouteStep?
        get() = activeRoute?.steps?.getOrNull(activeStepIndex)
}

internal enum class LocateAction { IGNORE, EXPLAIN, SETTINGS, RECENTER }

internal fun MapsUiState.locateAction(granted: Boolean, asked: Boolean, prompting: Boolean): LocateAction = when {
    prompting || isLocatingUser -> LocateAction.IGNORE
    granted -> LocateAction.RECENTER
    asked -> LocateAction.SETTINGS
    else -> LocateAction.EXPLAIN
}

internal val MapsUiState.canTryNetwork: Boolean
    get() = locationPermissionGranted && isLocatingUser && userFix == null &&
        statusMessage == MapsStore.WAITING_FOR_GPS_MESSAGE && !isNavigating

/** Account changes retire the map even when the resident stops. A custody marker cannot authorize a request. */
internal class MapsVisits(
    private val resident: () -> ResidentSession?,
    private val custody: () -> String?,
) {
    class Visit(val session: ResidentSession?, val owner: String?) {
        fun matches(next: Visit) = session === next.session && owner == next.owner
        fun gainsSession(next: Visit) = session == null && owner != null && next.session?.ownerScope == owner
    }

    private fun read(): Visit {
        val session = resident()
        return Visit(session, session?.ownerScope ?: custody())
    }

    private val active = MutableStateFlow(read())
    val current = active.asStateFlow()

    fun accepts(visit: Visit): Boolean = visit === active.value && visit.matches(read())

    fun workIsCurrent(): Boolean {
        val visit = active.value
        val next = read()
        return visit.matches(next) || visit.gainsSession(next)
    }

    fun refresh(store: MapsStore, leaving: Boolean = false, beforeReset: () -> Unit): Boolean {
        val previous = active.value
        val next = read()
        if (previous.matches(next) && !(leaving && previous.owner == null)) return false
        if (!previous.gainsSession(next)) {
            beforeReset()
            store.forgetVisit()
        }
        active.value = next
        return true
    }
}

class MapsStore(
    private val remoteService: MapsRemoteService,
    private val persistence: SavedPlacesPersistence = InMemorySavedPlacesPersistence(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val cancelFinder: () -> Unit = {},
) {
    // spec/app/maps/index.md, "A saved list that cannot be read is never written over, and a change is told only once it reads back"
    private fun readSaved(): List<SavedPlaceEntry>? = try {
        persistence.loadAll()
    } catch (_: RuntimeException) {
        null
    }

    private val _uiState = MutableStateFlow(
        readSaved()?.let { MapsUiState(savedPlaces = it) }
            ?: MapsUiState(savedReadable = false, statusMessage = UNREADABLE),
    )
    val uiState: StateFlow<MapsUiState> = _uiState.asStateFlow()

    internal fun currentLocation(): GeoPoint? = uiState.value.run {
        userFix?.takeIf { locationPermissionGranted && it.fresh(elapsedMs()) }?.point
    }

    internal fun guidanceLocation(): GeoPoint? = uiState.value.run {
        userFix?.takeIf { locationPermissionGranted && it.canGuide(elapsedMs()) }?.point
    }

    private var idCounter = 1L
    internal var requestId = 0L
        private set

    private var categoryJob: Job? = null
    internal var previewOnFix = false
        private set
    private var routingFromFix = false

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    private fun invalidateRequest() {
        requestId++
        previewOnFix = false
        routingFromFix = false
        val pending = categoryJob
        categoryJob = null
        pending?.cancel()
    }

    internal fun retireRequest(): Long {
        invalidateRequest()
        _uiState.update { if (it.isSearching || it.isLoadingRoute) it.copy(isSearching = false, isLoadingRoute = false) else it }
        return requestId
    }

    internal fun forgetVisit() {
        invalidateRequest()
        _uiState.update {
            MapsUiState(savedPlaces = it.savedPlaces, savedReadable = it.savedReadable,
                statusMessage = if (it.savedReadable) null else UNREADABLE)
        }
    }

    internal fun setCloudSurface(surface: MapsCloudSurface?) {
        _uiState.update { state ->
            if (state.cloudSurface == surface) state
            else state.copy(
                cloudSurface = surface,
                viewportCopyright = if (state.cloudSurface?.providerId == surface?.providerId) state.viewportCopyright else "",
            )
        }
    }

    internal fun clearViewportCopyright() {
        _uiState.update { state ->
            if (state.viewportCopyright.isEmpty()) state
            else state.copy(viewportCopyright = "")
        }
    }

    internal fun setViewportCopyright(providerId: String, copyright: String?) {
        val cleaned = copyright?.trim().orEmpty()
        _uiState.update { state ->
            if (state.cloudSurface?.providerId != providerId || state.viewportCopyright == cleaned) state
            else state.copy(viewportCopyright = cleaned)
        }
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    internal fun openSearchPane(before: MapsUiState): MapsUiState? =
        if (!before.emptyMapSearch || before.searchPane != null) null
        else replaceScreenState(before, before.copy(searchPane = MapsSearchPane()), retire = false)

    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    internal fun resizeSearch(before: MapsUiState, size: MapsPlacement.Resize): MapsUiState? {
        val pane = before.searchPane ?: return null
        if (before.activeSheet != MapsSheet.NONE || !before.canOfferMapControls() || pane.size.next != size) return null
        return replaceScreenState(before, before.copy(searchPane = MapsSearchPane(size, pane.visit)), retire = false)
    }

    fun updateSearchQuery(query: String) {
        replaceSearchOnScreen(uiState.value, query)
    }

    fun clearSearch() {
        clearSearchOnScreen(uiState.value)
    }

    internal fun replaceSearchOnScreen(before: MapsUiState, query: String): MapsUiState? =
        changeSearch(before, query, reset = query != before.searchQuery)

    internal fun clearSearchOnScreen(before: MapsUiState): MapsUiState? =
        changeSearch(before, "", reset = true)

    // spec/app/maps/index.md, "Typing searches once the owner pauses for 350 milliseconds, and Enter searches at once"
    private fun changeSearch(before: MapsUiState, query: String, reset: Boolean): MapsUiState? {
        if (before.isNavigating) return null
        val next = if (reset) before.newSearch(query) else before.withoutFinder()
        return replaceScreenState(before, next, retire = reset)?.also { cancelFinder() }
    }

    private fun replaceScreenState(before: MapsUiState, updated: MapsUiState, retire: Boolean = true): MapsUiState? {
        if (_uiState.value !== before) return null
        val after = if (updated == before) before else updated
        if (!_uiState.compareAndSet(before, after)) return null
        if (retire) invalidateRequest()
        return after
    }

    private fun MapsUiState.withoutFinder() = copy(
        isLocatingUser = false,
        isFollowingUser = false,
        autoCenterOnFirstFix = false,
        statusMessage = null,
    )

    private fun MapsUiState.newSearch(query: String, fetching: Boolean = false) = withoutFinder().copy(
        isSearching = fetching,
        isLoadingRoute = false,
        searchQuery = query,
        searchResults = emptyList(),
        searchSource = null,
        searchAttribution = "",
        activeSheet = if (activeSheet == MapsSheet.SEARCH_RESULTS) MapsSheet.NONE else activeSheet,
    )

    private fun MapsUiState.withoutPlace(sheet: MapsSheet = MapsSheet.NONE) = copy(
        activeSheet = sheet,
        searchPane = null,
        selectedPlace = null,
        activeRoute = null,
        routeFromFix = false,
        beyondTurn = false,
        activeStepIndex = 0,
        isNavigating = false,
        statusMessage = statusMessage?.takeUnless { it == TEMPORARY_NAME },
    )

    // spec/app/maps/index.md, "A query another app hands to Maps opens as a search, never over navigation"
    internal fun openSearch(query: String, fetching: Boolean = false, pane: MapsSearchPane? = null) {
        if (uiState.value.isNavigating) return
        _uiState.update { it.withoutPlace().newSearch(query.trim(), fetching).copy(searchPane = pane) }
        cancelFinder()
    }

    suspend fun submitSearch(
        explicitQuery: String = _uiState.value.searchQuery,
        searchCenter: GeoPoint? = null,
    ): List<MapPlace> {
        if (uiState.value.isNavigating) return emptyList()
        return search(explicitQuery, retireRequest(), searchCenter, pane = uiState.value.searchPane)
    }

    internal suspend fun search(
        explicitQuery: String,
        request: Long,
        searchCenter: GeoPoint? = null,
        pane: MapsSearchPane? = null,
        category: MapsCategoryProvider? = null,
    ): List<MapPlace> {
        if (request != requestId || uiState.value.isNavigating) return emptyList()
        val trimmed = explicitQuery.trim()
        if (trimmed.isEmpty()) {
            clearSearch()
            return emptyList()
        }

        val directCoord = MapsProjection.parseCoordinateQuery(trimmed)
        openSearch(if (directCoord == null) trimmed else "", fetching = directCoord == null, pane = pane)
        if (directCoord != null) {
            val pin = MapPlace(
                id = "pin-${nowMs()}-${++idCounter}",
                name = MapsProjection.formatCoordinates(directCoord),
                address = "Pinned coordinates",
                category = "Pin",
                localPin = true,
                point = directCoord,
            )
            showPlace(pin, centerCamera = true)
            return listOf(pin)
        }

        val outcome = try {
            val near = searchCenter ?: currentLocation() ?: _uiState.value.takeUnless { it.cameraFromFix }?.cameraCenter
            val area = near?.let { MapsSearchArea(it, trimmed) }
                ?.takeIf { searchCenter != null || it.categorySearch }
            when {
                category != null -> coroutineScope {
                    if (request != requestId) throw CancellationException("Maps search ended")
                    val pending = coroutineContext.job
                    categoryJob = pending
                    try {
                        category.lookup(trimmed, near)
                    } finally {
                        if (categoryJob === pending) categoryJob = null
                    }
                }
                area == null -> remoteService.searchPlaces(trimmed, near)
                else -> remoteService.searchAround(area)
            }
        } catch (e: CancellationException) {
            if (request == requestId) _uiState.update { it.copy(isSearching = false) }
            throw e
        } catch (failure: Exception) {
            if (request != requestId) return emptyList()
            _uiState.update {
                it.copy(
                    isSearching = false,
                    statusMessage = if (failure is MapsCloudWaiting) null else "Search failed. Check your connection.",
                )
            }
            return emptyList()
        }

        if (request != requestId) return emptyList()
        val firstPoint = outcome.places.firstOrNull()?.takeIf { _uiState.value.canDrawPlaceOnMap(it) }?.point
        _uiState.update { state ->
            state.copy(
                isSearching = false,
                searchResults = outcome.places,
                searchSource = outcome.source,
                searchAttribution = outcome.attribution,
                activeSheet = if (outcome.places.isNotEmpty()) MapsSheet.SEARCH_RESULTS else state.activeSheet,
                cameraCenter = firstPoint ?: state.cameraCenter,
                zoom = if (firstPoint != null) state.zoom.coerceAtLeast(13.5) else state.zoom,
                cameraFromFix = firstPoint == null && state.cameraFromFix,
                isFollowingUser = if (firstPoint != null) false else state.isFollowingUser,
                statusMessage = if (outcome.places.isEmpty()) "No places found for \"$trimmed\"." else null,
            )
        }
        return outcome.places
    }

    fun selectPlace(place: MapPlace, centerCamera: Boolean = true) {
        if (uiState.value.isNavigating) return
        if (uiState.value.isSearching) clearSearch() else retireRequest()
        showPlace(place, centerCamera)
    }

    // spec/app/maps/index.md, "A place's details are read from its provider once it is on the card, and shown only while it still is"
    internal suspend fun selectAgentPlace(place: MapPlace): MapPlace? {
        selectPlace(place)
        if (!place.unverifiedReference) return place
        val activeGoogleProvider = uiState.value.cloudSurface?.takeIf { it.drawsGoogleMap }?.providerId
        if (place.google && activeGoogleProvider == null) return place
        val generic = place.providerId.isEmpty() || place.providerId == "eliza-cloud"
        val allowedOpen = place.providerId in openPlaceProviders
        val allowedGoogle = activeGoogleProvider != null && (place.providerId == activeGoogleProvider || place.providerId.isGoogleProvider())
        if (!generic && !allowedOpen && !allowedGoogle) return place
        val request = requestId
        val before = uiState.value
        val verified = try {
            remoteService.readPlace(place.id, activeGoogleProvider)
        } catch (_: MapsCloudWaiting) {
            return null
        }
        if (request != requestId || !uiState.value.showsPlace(before.selectedPlace)) return null
        val current = uiState.value
        val providerMatches = when {
            verified == null -> false
            verified.google -> current.hasGoogleRasterMap &&
                verified.providerId == current.cloudSurface?.providerId &&
                (generic || place.providerId == verified.providerId || place.providerId.isGoogleProvider())
            else -> verified.providerId in openPlaceProviders && (generic || verified.providerId == place.providerId)
        }
        if (verified == null || !current.canRequestDirections(verified) || !providerMatches ||
            verified.id != place.id || verified.point != place.point
        ) {
            showStatusMessage("Could not verify this place. Directions are unavailable.")
            return place
        }
        showPlace(verified, centerCamera = current.cameraCenter == before.cameraCenter && current.zoom == before.zoom)
        return verified
    }

    private fun showPlace(place: MapPlace, centerCamera: Boolean) {
        val recenter = centerCamera && _uiState.value.canDrawPlaceOnMap(place)
        _uiState.update { state ->
            state.copy(
                selectedPlace = place,
                searchPane = null,
                activeSheet = MapsSheet.PLACE_DETAIL,
                activeRoute = null,
                isNavigating = false,
                activeStepIndex = 0,
                cameraCenter = if (recenter) place.point else state.cameraCenter,
                cameraFromFix = !recenter && state.cameraFromFix,
                zoom = if (recenter) state.zoom.coerceAtLeast(15.0) else state.zoom,
                isFollowingUser = if (centerCamera) false else state.isFollowingUser,
                statusMessage = null,
            )
        }
    }

    internal fun holdMap(point: GeoPoint) {
        if (uiState.value.canHoldMap) dropPin(point)
    }

    fun dropPin(point: GeoPoint, label: String? = null) {
        if (_uiState.value.isNavigating) return
        val formatted = MapsProjection.formatCoordinates(point)
        val pin = MapPlace(
            id = "pin-${nowMs()}-${++idCounter}",
            name = label?.trim()?.takeIf { it.isNotEmpty() } ?: "Dropped Pin",
            address = formatted,
            category = "Pin",
            localPin = true,
            point = point,
        )
        selectPlace(pin, centerCamera = true)
    }

    fun selectSavedPlace(entry: SavedPlaceEntry) {
        selectPlace(
            MapPlace(
                id = entry.providerPlaceId.ifBlank { entry.id },
                savedId = entry.id,
                name = entry.name,
                category = entry.slot.label,
                point = entry.point,
                providerId = entry.providerId,
                unverifiedReference = entry.unverifiedReference,
            ),
            centerCamera = true,
        )
    }

    fun saveSelectedPlace(slot: SavedPlaceSlot): SavedPlaceEntry? {
        val state = _uiState.value
        val place = state.selectedPlace?.takeIf { state.mayExport(it) } ?: return null
        if (!state.savedReadable || !place.point.valid()) return null
        if (!validPlaceName(place.name)) {
            showStatusMessage("A place name needs 1 to $MAX_PLACE_NAME characters on one line.")
            return null
        }
        val previous = if (slot == SavedPlaceSlot.FAVORITE) state.savedEntry(place, slot)
            else state.savedPlaces.firstOrNull { it.slot == slot }
        if (previous == null && state.savedPlaces.size >= MAX_SAVED) {
            _uiState.update { it.copy(statusMessage = "Saved places are full. Remove one before adding another.") }
            return null
        }
        val entry = SavedPlaceEntry(
            id = previous?.id ?: java.util.UUID.randomUUID().toString(),
            name = place.name,
            slot = slot,
            point = place.point,
            providerId = place.providerId,
            providerPlaceId = place.id,
            updatedEpochMs = nowMs(),
        )
        val expected = state.savedPlaces.filterNot { it.id == entry.id } + entry
        val saved = changeSaved(expected, "Place saved on this device.") { persistence.upsert(entry) }
        return entry.takeIf { saved }
    }

    // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    internal fun nameSelectedPlace(shown: MapPlace, raw: String): Boolean {
        val state = _uiState.value
        if (!state.mayName(shown) || !validPlaceName(raw)) return false
        val name = raw.trim()
        val saved = state.savedEntry(shown)
        if (saved != null) {
            val entry = saved.copy(name = name, updatedEpochMs = nowMs())
            val expected = state.savedPlaces.map { if (it.id == entry.id) entry else it }
            if (!changeSaved(expected, "Saved place renamed.") { persistence.upsert(entry) }) return false
        }
        _uiState.update {
            if (!it.showsPlace(shown)) it else it.copy(
                selectedPlace = shown.copy(name = name),
                statusMessage = if (saved == null) TEMPORARY_NAME else it.statusMessage,
            )
        }
        return true
    }

    fun deleteSavedPlace(id: String) {
        val state = _uiState.value
        if (!state.savedReadable || state.savedPlaces.none { it.id == id }) return
        changeSaved(state.savedPlaces.filterNot { it.id == id }, "Place removed from saved.") { persistence.delete(id) }
    }

    private fun changeSaved(expected: List<SavedPlaceEntry>, message: String, write: () -> Unit): Boolean {
        val wrote = try {
            write()
            true
        } catch (_: RuntimeException) {
            false
        }
        val refreshed = readSaved()
        val ok = wrote && refreshed != null && refreshed.size == expected.size && refreshed.toSet() == expected.toSet()
        _uiState.update {
            if (refreshed == null) it.copy(savedReadable = false, statusMessage = UNREADABLE)
            else {
                val shown = it.selectedPlace
                val missing = shown?.savedId != null && refreshed.none { row -> row.id == shown.savedId }
                it.copy(savedPlaces = refreshed, selectedPlace = if (missing) shown?.copy(savedId = null) else shown,
                    statusMessage = if (ok) message else NOT_CHANGED)
            }
        }
        return ok
    }

    fun isSelectedPlaceFavorite(): Boolean {
        val selected = _uiState.value.selectedPlace ?: return false
        return _uiState.value.savedEntry(selected) != null
    }

    suspend fun requestDirectionsToSelected(
        mode: TravelMode = _uiState.value.travelMode,
        explicitOrigin: GeoPoint? = null,
    ): RoutePlan? {
        if (uiState.value.isNavigating) return null
        return directions(mode, explicitOrigin, retireRequest())
    }

    // spec/app/maps/navigation.md, "A failed request keeps the route already shown"
    internal suspend fun directions(mode: TravelMode, explicitOrigin: GeoPoint?, request: Long): RoutePlan? {
        if (request != requestId) return null
        val stateBefore = _uiState.value
        val destination = stateBefore.selectedPlace ?: return null
        if (stateBefore.isNavigating || !stateBefore.canRequestDirections(destination)) return null
        val current = currentLocation()
        val origin = explicitOrigin ?: current ?: stateBefore.cameraCenter
        val fromFix = origin == current
        val sameAsDestination = MapsProjection.haversineMeters(origin, destination.point) < MIN_ROUTE_ORIGIN_DISTANCE_METERS
        if (!origin.valid() || !destination.point.valid() || sameAsDestination ||
            (explicitOrigin == null && current == null && stateBefore.cameraFromFix)
        ) {
            _uiState.update {
                it.copy(
                    travelMode = it.activeRoute?.mode ?: mode,
                    isLoadingRoute = false,
                    activeSheet = if (it.activeRoute != null) MapsSheet.DIRECTIONS else MapsSheet.PLACE_DETAIL,
                    statusMessage = if (it.locationPermissionGranted) {
                        "Move the map to choose a different starting point."
                    } else {
                        "Move the map to a starting point or enable location access."
                    },
                )
            }
            return null
        }
        _uiState.update {
            it.copy(
                travelMode = it.activeRoute?.mode ?: mode,
                isLoadingRoute = true,
                activeSheet = MapsSheet.DIRECTIONS,
                statusMessage = null,
            )
        }
        routingFromFix = fromFix
        val route = try {
            remoteService.fetchRoute(origin, destination.point, mode)
        } catch (e: CancellationException) {
            if (request == requestId) _uiState.update { it.copy(isLoadingRoute = false) }
            throw e
        } catch (failure: Exception) {
            if (request != requestId) return null
            _uiState.update {
                it.copy(
                    isLoadingRoute = false,
                    statusMessage = if (failure is MapsCloudWaiting) null else "Unable to compute directions.",
                )
            }
            return null
        } finally {
            if (request == requestId) routingFromFix = false
        }

        if (request != requestId) return null
        if (route == null || !route.validPreview || route.mode != mode ||
            (stateBefore.supportsGuidance(stateBefore.activeRoute) && !stateBefore.supportsGuidance(route))
        ) {
            _uiState.update {
                it.copy(
                    isLoadingRoute = false,
                    statusMessage = if (it.activeRoute == null) "No route available." else "No new route. Keeping the previous one.",
                )
            }
            return null
        }
        _uiState.update { state ->
            state.copy(
                isLoadingRoute = false,
                travelMode = mode,
                activeRoute = route,
                routeFromFix = fromFix,
                activeStepIndex = 0,
                statusMessage = when {
                    !state.supportsGuidance(route) -> PREVIEW_ONLY_MESSAGE
                    !fromFix -> "Preview from the selected starting point."
                    else -> null
                },
            )
        }
        return route
    }

    suspend fun handleParsedIntent(parsed: ParsedMapsIntent) {
        if (uiState.value.isNavigating) return
        retireRequest()
        if (parsed.targetPoint != null && parsed.query.isNullOrBlank()) {
            dropPin(parsed.targetPoint, label = parsed.label)
            if (parsed.zoom != null) {
                focusCamera(parsed.targetPoint, zoom = parsed.zoom)
            }
            if (parsed.startNavigation) {
                previewFromPhone(parsed.travelMode)
            }
            return
        }
        if (!parsed.query.isNullOrBlank()) {
            if (parsed.targetPoint != null) {
                focusCamera(parsed.targetPoint, zoom = parsed.zoom)
            }
            val results = submitSearch(parsed.query, searchCenter = parsed.targetPoint)
            if (parsed.startNavigation) {
                val first = results.firstOrNull() ?: return
                selectPlace(first)
                previewFromPhone(parsed.travelMode)
            }
        }
    }

    private suspend fun previewFromPhone(mode: TravelMode) {
        if (!uiState.value.canRequestDirections(uiState.value.selectedPlace)) return
        val origin = currentLocation() ?: return awaitingLocation(mode)
        directions(mode, origin, requestId)
    }

    internal suspend fun previewWithFix() {
        if (!previewOnFix || uiState.value.activeSheet != MapsSheet.PLACE_DETAIL) return
        val origin = currentLocation() ?: return
        previewOnFix = false
        directions(uiState.value.travelMode, origin, requestId)
    }

    internal fun awaitingLocation(mode: TravelMode) {
        previewOnFix = true
        _uiState.update {
            it.copy(
                travelMode = mode,
                activeSheet = MapsSheet.PLACE_DETAIL,
                statusMessage = if (it.locationPermissionGranted) {
                    "Waiting for your current location to preview directions."
                } else {
                    "Move the map to a starting point or enable location access."
                },
            )
        }
    }

    fun startNavigation(shown: RoutePlan? = uiState.value.activeRoute): Boolean {
        val state = uiState.value
        if (shown == null || state.activeRoute !== shown || state.isSearching || state.isLoadingRoute || state.isNavigating ||
            state.activeSheet != MapsSheet.DIRECTIONS || shown.mode != state.travelMode || state.selectedPlace == null
        ) return false
        if (!state.canRequestDirections(state.selectedPlace) || !state.supportsGuidance(shown) || !state.routeFromFix) {
            showStatusMessage(PREVIEW_ONLY_MESSAGE)
            return false
        }
        val here = guidanceLocation()
        if (here == null) {
            showStatusMessage(PRECISE_GUIDANCE_MESSAGE)
            return false
        }
        if (shown.progress(0, state.selectedPlace.point, requireNotNull(state.userFix), elapsedMs()) == GuidanceProgress.STRAYED) {
            showStatusMessage("Your starting point changed. Request directions again.")
            return false
        }
        return replaceScreenState(state, state.copy(
            isNavigating = true,
            beyondTurn = false,
            activeStepIndex = 0,
            cameraCenter = here,
            cameraFromFix = true,
            zoom = state.zoom.coerceAtLeast(16.0),
            isFollowingUser = true,
            statusMessage = null,
        )) != null
    }

    fun advanceNavigationStep() {
        val shown = uiState.value
        if (shown.isNavigating && shown.activeStepIndex == shown.activeRoute?.steps?.lastIndex) retireRequest()
        _uiState.update { state ->
            if (!state.isNavigating) return@update state
            val maxIndex = (state.activeRoute?.steps?.size ?: 1) - 1
            if (state.activeStepIndex < maxIndex) {
                val nextIndex = state.activeStepIndex + 1
                val stepPoint = state.activeRoute?.steps?.getOrNull(nextIndex)?.point
                state.copy(
                    activeStepIndex = nextIndex,
                    beyondTurn = false,
                    cameraCenter = stepPoint ?: state.cameraCenter,
                )
            } else {
                state.copy(
                    isNavigating = false,
                    isFollowingUser = false,
                    statusMessage = "Guidance ended.",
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
        val origin = guidanceLocation() ?: return RerouteOutcome.Unavailable
        if (explicitOrigin != null && explicitOrigin != origin) return RerouteOutcome.Unavailable
        if (MapsProjection.haversineMeters(origin, destination.point) < MIN_ROUTE_ORIGIN_DISTANCE_METERS) {
            _uiState.update {
                it.copy(
                    isLoadingRoute = false,
                    statusMessage = "Already at ${destination.name}.",
                )
            }
            return stateBefore.activeRoute?.let { RerouteOutcome.Rerouted(it) }
        }
        _uiState.update {
            it.copy(
                isLoadingRoute = true,
                statusMessage = null,
            )
        }
        val route = try {
            remoteService.fetchRoute(origin, destination.point, stateBefore.travelMode)
        } catch (e: CancellationException) {
            if (request == requestId) _uiState.update { it.copy(isLoadingRoute = false) }
            throw e
        } catch (failure: Exception) {
            if (request != requestId) return null
            _uiState.update {
                it.copy(
                    isLoadingRoute = false,
                    statusMessage = if (failure is MapsCloudWaiting) null else "Unable to reroute right now.",
                )
            }
            return RerouteOutcome.Unavailable
        }
        if (request != requestId) return null
        if (route == null || !stateBefore.supportsGuidance(route) || route.mode != stateBefore.travelMode || guidanceLocation() == null) {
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
                isLoadingRoute = false,
                activeRoute = route,
                activeStepIndex = 0,
                isNavigating = true,
                isFollowingUser = true,
                cameraCenter = state.userLocation ?: origin,
                cameraFromFix = true,
                routeFromFix = true,
                beyondTurn = false,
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
                isFollowingUser = false,
                routeFromFix = false,
                activeSheet = if (state.selectedPlace != null) MapsSheet.PLACE_DETAIL else MapsSheet.NONE,
            )
        }
    }

    // spec/app/maps/index.md, "Back leaves one mode: navigation to its directions, directions to the place, the place to the search, the search to the map"
    internal fun goBack() {
        val shown = uiState.value
        when {
            shown.isNavigating -> stopNavigation()
            shown.activeSheet == MapsSheet.DIRECTIONS -> clearDirections()
            shown.activeSheet == MapsSheet.PLACE_DETAIL && shown.searchResults.isNotEmpty() -> {
                retireRequest()
                _uiState.update { it.withoutPlace(MapsSheet.SEARCH_RESULTS) }
            }
            shown.activeSheet == MapsSheet.PLACE_DETAIL || shown.activeSheet == MapsSheet.SAVED_PLACES ->
                setActiveSheet(MapsSheet.NONE)
            shown.searchPane != null -> {
                replaceScreenState(shown, shown.newSearch("").copy(searchPane = null))?.let { cancelFinder() }
            }
            shown.canGoBack -> clearSearch()
        }
    }

    fun setActiveSheet(sheet: MapsSheet) {
        retireRequest()
        _uiState.update { state ->
            if (sheet == MapsSheet.NONE) state.withoutPlace() else state.copy(
                activeSheet = sheet,
                searchPane = null,
                statusMessage = state.statusMessage?.takeUnless { it == TEMPORARY_NAME && sheet != MapsSheet.PLACE_DETAIL },
            )
        }
    }

    fun onUserLocationUpdated(
        point: GeoPoint,
        accuracyMeters: Float?,
        isApproximate: Boolean = false,
        capturedAtMs: Long = elapsedMs(),
        recenterOnce: Boolean = false,
        onArrival: (MapPlace) -> Unit = {},
    ): Boolean {
        val fix = MapsLocationFix(point, accuracyMeters, isApproximate, capturedAtMs)
        val now = elapsedMs()
        val previous = uiState.value
        if (!previous.locationPermissionGranted || !fix.fresh(now) ||
            previous.userFix?.let { it.capturedAtMs > capturedAtMs } == true
        ) return false
        val route = previous.activeRoute
        val progress = if (previous.isNavigating && route != null && previous.selectedPlace != null) {
            route.progress(previous.activeStepIndex, previous.selectedPlace.point, fix, now)
        } else null
        if (progress == GuidanceProgress.ARRIVED) {
            retireRequest()
            val arriving = uiState.value
            previous.selectedPlace?.let(onArrival)
            if (uiState.value !== arriving) return false
        }
        _uiState.update { state ->
            val hadLocation = state.userLocation != null
            val shouldSnap = recenterOnce || state.isFollowingUser ||
                state.isLocatingUser ||
                (!hadLocation && state.autoCenterOnFirstFix && state.selectedPlace == null && state.searchResults.isEmpty())
            val nextZoom = when {
                !shouldSnap -> state.zoom
                recenterOnce || state.isLocatingUser || state.isFollowingUser -> {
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
            val passed = progress == GuidanceProgress.PASSED || progress == GuidanceProgress.BEYOND && state.beyondTurn
            val nextStep = if (passed && route != null && state.activeStepIndex < route.steps.lastIndex) {
                state.activeStepIndex + 1
            } else state.activeStepIndex
            val notice = when {
                progress == GuidanceProgress.UNUSABLE -> PRECISE_GUIDANCE_MESSAGE
                progress == GuidanceProgress.ARRIVED -> "Arrived at ${state.selectedPlace?.name ?: "destination"}."
                state.statusMessage == FINDING_LOCATION_MESSAGE || state.statusMessage == WAITING_FOR_GPS_MESSAGE ||
                    state.statusMessage == CHECKING_NETWORK_MESSAGE ||
                    state.statusMessage == PRECISE_GUIDANCE_MESSAGE || state.statusMessage == DEVICE_LOCATION_OFF_MESSAGE -> null
                else -> state.statusMessage
            }
            state.copy(
                userFix = fix,
                isLocatingUser = false,
                cameraCenter = if (shouldSnap) point else state.cameraCenter,
                cameraFromFix = shouldSnap || state.cameraFromFix,
                zoom = nextZoom,
                activeStepIndex = nextStep,
                isNavigating = state.isNavigating && progress != GuidanceProgress.ARRIVED,
                isFollowingUser = state.isFollowingUser && progress != GuidanceProgress.ARRIVED,
                beyondTurn = progress == GuidanceProgress.BEYOND && !passed,
                statusMessage = notice,
            )
        }
        return progress == GuidanceProgress.STRAYED && !previous.isLoadingRoute
    }

    fun expireFix() {
        if (uiState.value.userFix?.fresh(elapsedMs()) == false) {
            if (uiState.value.isNavigating) {
                _uiState.update { it.copy(userFix = null, beyondTurn = false, statusMessage = PRECISE_GUIDANCE_MESSAGE) }
            } else forgetLocation(available = uiState.value.locationPermissionGranted)
        }
    }

    fun setLocationPermissionGranted(granted: Boolean) {
        if (!granted) {
            previewOnFix = false
            if (uiState.value.locationPermissionGranted || uiState.value.userFix != null) forgetLocation(false)
        } else {
            _uiState.update { it.copy(locationPermissionGranted = true) }
        }
    }

    internal fun releaseGuidanceFix() = forgetLocation(uiState.value.locationPermissionGranted, keepDirections = true)

    private fun forgetLocation(available: Boolean, keepDirections: Boolean = false) {
        if (uiState.value.isNavigating || routingFromFix || (!available && categoryJob != null)) retireRequest()
        _uiState.update { state ->
            val discardRoute = !keepDirections && (state.routeFromFix || state.isNavigating)
            state.copy(
                userFix = null,
                cameraCenter = if (state.cameraFromFix) {
                    state.selectedPlace?.takeIf { state.canDrawPlaceOnMap(it) }?.point ?: MapsUiState().cameraCenter
                } else state.cameraCenter,
                cameraFromFix = false,
                locationPermissionGranted = available,
                isLocatingUser = false,
                isFollowingUser = false,
                isNavigating = false,
                beyondTurn = false,
                activeRoute = if (discardRoute) null else state.activeRoute,
                routeFromFix = keepDirections && state.routeFromFix,
                activeStepIndex = if (keepDirections) state.activeStepIndex else 0,
                activeSheet = if (state.activeSheet == MapsSheet.DIRECTIONS && !state.isLoadingRoute && (discardRoute || state.activeRoute == null)) {
                    if (state.selectedPlace != null) MapsSheet.PLACE_DETAIL else MapsSheet.NONE
                } else state.activeSheet,
            )
        }
    }

    fun onLocationPermissionDenied() {
        setLocationPermissionGranted(false)
        _uiState.update { it.copy(statusMessage = LOCATION_PERMISSION_NEEDED_MESSAGE) }
    }

    fun onDeviceLocationDisabled() {
        setLocationPermissionGranted(false)
        _uiState.update {
            it.copy(
                isLocatingUser = false,
                isFollowingUser = false,
                statusMessage = DEVICE_LOCATION_OFF_MESSAGE,
            )
        }
    }

    internal fun beginNetworkLookup(shown: MapsUiState): Boolean {
        if (_uiState.value !== shown || !shown.canTryNetwork) return false
        return _uiState.compareAndSet(shown, shown.copy(statusMessage = CHECKING_NETWORK_MESSAGE))
    }

    fun onLocationWaitSlow() {
        _uiState.update { state ->
            if (!state.isLocatingUser || state.userLocation != null) return@update state
            state.copy(statusMessage = WAITING_FOR_GPS_MESSAGE)
        }
    }

    fun recenterOnUserLocation(): Boolean {
        val loc = currentLocation()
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
                it.statusMessage == CHECKING_NETWORK_MESSAGE ||
                it.statusMessage == DEVICE_LOCATION_OFF_MESSAGE
            ) {
                null
            } else {
                it.statusMessage
            }
            it.copy(
                cameraCenter = loc,
                cameraFromFix = true,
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
        previewOnFix = false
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
                state.statusMessage == WAITING_FOR_GPS_MESSAGE ||
                state.statusMessage == CHECKING_NETWORK_MESSAGE
            ) {
                null
            } else {
                state.statusMessage
            }
            state.copy(
                cameraCenter = nextCenter,
                cameraFromFix = state.cameraFromFix && nextCenter == state.cameraCenter,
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
                cameraFromFix = false,
                zoom = zoom?.let { MapsProjection.clampZoom(it) } ?: state.zoom,
                isFollowingUser = false,
            )
        }
    }

    fun dismissStatusMessage() {
        previewOnFix = false
        _uiState.update {
            it.copy(
                statusMessage = null,
                isLocatingUser = false,
                isFollowingUser = it.isFollowingUser && !it.isLocatingUser,
                autoCenterOnFirstFix = it.autoCenterOnFirstFix && !it.isLocatingUser,
            )
        }
    }

    fun showStatusMessage(message: String) {
        val cleaned = message.trim()
        if (cleaned.isNotEmpty()) {
            _uiState.update { it.copy(statusMessage = cleaned) }
        }
    }

    companion object {
        const val PREVIEW_ONLY_MESSAGE = "Route preview only. Turn guidance is unavailable."
        const val PRECISE_GUIDANCE_MESSAGE = "Turn guidance needs a precise, up-to-date location."
        const val MIN_ROUTE_ORIGIN_DISTANCE_METERS = 5.0
        const val RECENTER_ZOOM = 15.5
        const val APPROXIMATE_RECENTER_ZOOM = 13.5
        const val APPROXIMATE_CITY_ACCURACY_METERS = 500f
        const val FINDING_LOCATION_MESSAGE = "Finding location…"
        const val WAITING_FOR_GPS_MESSAGE = "Waiting for GPS signal"
        const val CHECKING_NETWORK_MESSAGE = "Checking network location…"
        const val DEVICE_LOCATION_OFF_MESSAGE = "Location is off in Settings."
        const val LOCATION_PERMISSION_NEEDED_MESSAGE = "Location permission needed"
    }
}

object MapsPlaceContactUtils {
    private val whitespaceRegex = Regex("""\s+""")
    private val extensionSuffix = Regex("""(?:ext\.?|x|;ext=)\s*[0-9]{1,10}$""", RegexOption.IGNORE_CASE)

    fun sanitizeWebsiteUrl(raw: String?): String? = PublicWebLink.parse(raw, allowHttp = true)?.url

    fun formatWebsiteHost(safeUrl: String): String =
        PublicWebLink.parse(safeUrl, allowHttp = true)?.host?.removePrefix("www.") ?: safeUrl

    // spec/app/maps/index.md, "The card shares the place or the arrival time, opens its website, or opens it in the phone's maps app"
    data class PlaceNumber(val digits: String, val mainOnly: Boolean)

    fun sanitizeDialablePhone(raw: String?): String? = placeNumber(raw)?.digits

    fun placeNumber(raw: String?): PlaceNumber? {
        if (raw == null || raw.length !in 3..96 || raw.any { it.isISOControl() }) return null
        val value = raw.trim()
        val line = value.replace(extensionSuffix, "")
        val base = line.removePrefix("+")
        if (base.any { it !in '0'..'9' && it !in "().- " && !it.isWhitespace() }) return null
        val digits = base.filter { it in '0'..'9' }
        if (digits.length !in 3..15) return null
        return PlaceNumber(if (value.startsWith('+')) "+$digits" else digits, line != value)
    }

    fun formatOpeningHours(raw: String?): String? {
        val cleaned = raw.orEmpty()
            .filterNot { it.isISOControl() && it != '\n' && it != '\t' }
            .replace(whitespaceRegex, " ")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }
}

// spec/app/maps/index.md, "While Maps is in front the agent is told what it shows, a place, a route or a search, by a handle that names it on this phone only"
class MapsContextBuilder {
    private data class Selection(val place: MapPlace, val directions: Boolean, val route: RoutePlan?, val fromFix: Boolean)

    private var previous: Selection? = null
    private var handle = ""
    private var revision = 0L

    private fun selection(state: MapsUiState): SelectedObjectContext? {
        val directions = state.isNavigating || state.activeSheet == MapsSheet.DIRECTIONS
        val place = state.selectedPlace?.takeIf {
            (directions || state.activeSheet == MapsSheet.PLACE_DETAIL) && !it.unverifiedReference &&
                !state.isLoadingRoute && !state.isSearching
        }
        if (place == null) {
            previous = null
            return null
        }
        val route = state.activeRoute?.takeIf { directions && it.validPreview && it.mode == state.travelMode }
        val shown = Selection(place, directions, route, route != null && state.routeFromFix)
        if (previous?.place != place) handle = "maps_${UUID.randomUUID()}"
        if (previous != shown) revision++
        previous = shown
        // A route from the phone may only identify its destination.
        val showRoute = route != null && !shown.fromFix && route.mode != TravelMode.TRANSIT
        return SelectedObjectContext(if (showRoute) "map-route" else "map-place", handle, revision.toString())
    }

    fun fromState(state: MapsUiState): ForegroundContextSnapshot {
        val screen = if (state.isNavigating) "navigation" else when (state.activeSheet) {
            MapsSheet.NONE -> "map"
            MapsSheet.SEARCH_RESULTS -> "search-results"
            MapsSheet.SAVED_PLACES -> "saved-places"
            MapsSheet.PLACE_DETAIL -> "place-detail"
            MapsSheet.DIRECTIONS -> "directions"
        }
        return ForegroundContextSnapshot(
            view = "maps",
            route = "/maps/$screen",
            screen = screen,
            summary = "Maps",
            selectedObject = selection(state),
        )
    }
}

object MapsAgentOpenHandler {
    suspend fun apply(store: MapsStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "maps")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val segment = target.firstSegment()?.lowercase(Locale.ROOT)
        if (store.uiState.value.isNavigating && segment !in setOf(
                null, "reroute", "recalculate", "stop", "stop-navigation", "cancel-navigation",
            )
        ) {
            verified.reply(false, null, "AlreadyNavigating")
            return false
        }
        val query = target.queryOrPayload("q", "query", "search")
        val name = target.queryOrPayload("name", "label")
        val address = target.queryOrPayload("address", "formattedAddress")
        var providerPlaceId: String? = null
        var provider = ""

        fun refuse(): Boolean {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }

        var mode = TravelMode.DRIVE
        val point = if (segment in setOf(null, "search", "directions", "navigate", "place")) {
            val payload = try {
                target.payloadJson?.takeIf { it.isNotBlank() }?.let { JSONObject(it) }
            } catch (_: JSONException) {
                return refuse()
            }
            fun values(vararg keys: String) = keys.flatMap { key ->
                listOfNotNull(target.queryParams[key], payload?.opt(key)?.toString())
            }
            val ids = values("providerPlaceId", "placeId").distinct()
            val providers = values("provider", "providerId").distinct()
            if (ids.size > 1 || providers.size > 1 || (ids + providers).any { it.isBlank() || it != it.trim() } ||
                listOf("providerPlaceId", "placeId", "provider", "providerId").any { payload?.has(it) == true && payload.opt(it) !is String }
            ) return refuse()
            providerPlaceId = ids.singleOrNull()
            provider = providers.singleOrNull().orEmpty()
            if (segment == "directions" || segment == "navigate") {
                val modes = values("mode", "travelMode").map { TravelMode.fromWire(it) ?: return refuse() }.distinct()
                if (modes.size > 1) return refuse()
                mode = modes.firstOrNull() ?: TravelMode.DRIVE
            }
            fun coordinates(vararg keys: String) = values(*keys).map { it.toDoubleOrNull() }.distinct()

            val latitudes = coordinates("lat", "latitude")
            val longitudes = coordinates("lng", "lon", "longitude")
            if (latitudes.isEmpty() && longitudes.isEmpty()) null else {
                val lat = latitudes.singleOrNull() ?: return refuse()
                val lng = longitudes.singleOrNull() ?: return refuse()
                val supplied = GeoPoint(lat, lng)
                if (!supplied.valid()) return refuse()
                if (segment == "search" || providerPlaceId != null || provider.isNotEmpty()) supplied else {
                    GeoPoint(MapsProjection.clampLatitude(lat), MapsProjection.normalizeLongitude(lng))
                }
            }
        } else null

        val referenced = providerPlaceId != null || provider.isNotEmpty()
        if (referenced && (point == null || providerPlaceId == null || segment == "search")) return refuse()
        val localCoordinates = providerPlaceId?.takeIf { it.startsWith("coordinates:") }
            ?.let { MapsProjection.parseCoordinateQuery(it.substringAfter(':')) }
        val googleAllowed = provider.isGoogleProvider() && store.uiState.value.hasGoogleRasterMap
        val unresolved = referenced && (!provider.isGoogleProvider() || googleAllowed) &&
            !((provider.isEmpty() || provider == "coordinates") && point != null && point == localCoordinates)

        suspend fun directions(destination: MapPlace): Boolean {
            val place = if (referenced) store.selectAgentPlace(destination) ?: return refuse()
                else destination.also { store.selectPlace(it) }
            if (!store.uiState.value.canRequestDirections(place)) {
                verified.reply(false, null, "Unavailable")
                return false
            }
            val request = store.requestId
            val origin = store.currentLocation()
            val route = if (origin == null) null else store.directions(mode, origin, request)
            if (store.requestId != request) return refuse()
            val navState = when {
                origin == null -> {
                    store.awaitingLocation(mode)
                    "awaiting-location"
                }
                route == null || !store.uiState.value.supportsGuidance(route) || !store.uiState.value.routeFromFix -> {
                    verified.reply(false, null, "Unavailable")
                    return false
                }
                else -> "awaiting-confirmation"
            }
            verified.reply(true, """{"view":"maps","action":"$segment","state":"$navState","place":"${BinderJsonCodec.escape(place.name)}"}""", null)
            return true
        }

        suspend fun search(query: String, center: GeoPoint? = null): List<MapPlace>? {
            val request = store.retireRequest()
            val nearby = segment == "search" && target.payloadString("intent") == "place-near"
            val requiresFix = center == null && (nearby || MapsSearchArea.amenityFor(query) != null)
            val anchor = if (requiresFix) store.currentLocation() else center
            if (requiresFix && anchor == null) {
                store.openSearch(query)
                store.showStatusMessage("Current location unavailable. Choose a search area.")
                verified.reply(false, null, "LocationUnavailable")
                return null
            }
            val pin = MapsProjection.parseCoordinateQuery(query)
            if (anchor != null && pin != null && !MapsSearchArea(anchor, query).contains(pin)) {
                refuse()
                return null
            }
            val places = store.search(query, request, anchor)
            if (request != store.requestId) {
                refuse()
                return null
            }
            if (places.isEmpty() && store.uiState.value.searchSource == null) {
                verified.reply(false, null, "Unavailable")
                return null
            }
            return places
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
                val found = search(searchQuery, point) ?: return false
                verified.reply(true, """{"view":"maps","query":"${BinderJsonCodec.escape(searchQuery)}","count":${found.size}}""", null)
                return true
            }
            "directions", "navigate" -> {
                if (point != null) {
                    val targetPlace = MapPlace(
                        id = providerPlaceId ?: "agent-${point.latitude}-${point.longitude}",
                        name = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Destination",
                        address = address?.trim()?.takeIf { it.isNotEmpty() } ?: MapsProjection.formatCoordinates(point),
                        category = "Destination",
                        point = point,
                        providerId = provider,
                        unverifiedReference = unresolved,
                    )
                    return directions(targetPlace)
                }
                val navQuery = query?.takeIf { it.isNotBlank() }
                    ?: name?.takeIf { it.isNotBlank() }
                    ?: address?.takeIf { it.isNotBlank() }
                if (!navQuery.isNullOrBlank()) {
                    val found = search(navQuery) ?: return false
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
                val origin = store.guidanceLocation()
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
                if (store.uiState.value.isNavigating && (point != null || query != null)) return refuse()
                if (point != null) {
                    val targetPlace = MapPlace(
                        id = providerPlaceId ?: "agent-${point.latitude}-${point.longitude}",
                        name = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Selected Place",
                        address = address?.trim()?.takeIf { it.isNotEmpty() } ?: MapsProjection.formatCoordinates(point),
                        category = "Place",
                        point = point,
                        providerId = provider,
                        unverifiedReference = unresolved,
                    )
                    if (store.selectAgentPlace(targetPlace) == null) return refuse()
                    verified.reply(true, """{"view":"maps","action":"place"}""", null)
                    return true
                }
                val placeQuery = query?.takeIf { it.isNotBlank() }
                    ?: if (segment == "place") name?.takeIf { it.isNotBlank() } ?: address?.takeIf { it.isNotBlank() } else null
                if (!placeQuery.isNullOrBlank()) {
                    val found = search(placeQuery) ?: return false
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

package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapsGuidanceTest {
    private var now = 100_000L
    private val start = GeoPoint(0.0, 0.0)
    private val end = GeoPoint(0.0, MapsProjection.normalizeLongitude(0.01))
    private val route = RoutePlan(
        TravelMode.DRIVE, 1_100.0, 100.0, listOf(start, end),
        listOf(
            RouteStep("Continue east", "depart", 550.0, start),
            RouteStep("Continue", "straight", 550.0, GeoPoint(0.0, 0.005)),
            RouteStep("Arrive", "arrive", 0.0, end),
        ),
        "Test", MapsDataSource.ALPHA_CLOUD,
    )
    private var response = route
    private var delay: CompletableDeferred<Unit>? = null
    private var requests = 0
    private var results: CompletableDeferred<MapsSearchOutcome>? = null
    private val remote = object : MapsRemoteService {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override suspend fun searchPlaces(query: String, near: GeoPoint?) =
            results?.await() ?: MapsSearchOutcome(emptyList(), MapsDataSource.ALPHA_CLOUD, "")

        override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan {
            requests++
            delay?.await()
            return response
        }
    }
    private val store = MapsStore(remote, elapsedMs = { now })
    private val state get() = store.uiState.value
    private val navigate = VerifiedAgentOpen("alpha://maps/navigate?lat=0&lng=0.01", null, 0, null, null)

    private suspend fun preview() {
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(start, 10f)
        assertTrue(MapsAgentOpenHandler.apply(store, navigate))
        assertEquals(response, state.activeRoute)
        assertFalse(state.isNavigating)
    }

    private fun owner(letter: Char, epoch: Long = 1) = requireNotNull(ResidentSession.read(
        """{"state":"running","ownerScope":"${letter.toString().repeat(64)}","epoch":$epoch}""",
    ))

    // spec/app/maps/index.md, "A query another app hands to Maps opens as a search, never over navigation"
    @Test
    fun directionsSearchWithdrawsTheOldStartAndCannotReplaceANewerJourney() = runTest {
        preview()
        val old = requireNotNull(state.activeRoute)
        val gate = CompletableDeferred<MapsSearchOutcome>()
        results = gate
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            store.handleParsedIntent(ParsedMapsIntent(query = "Museum Square", startNavigation = true))
        }
        assertTrue(state.isSearching)
        assertNull(state.activeRoute)
        assertNull(state.selectedPlace)
        assertFalse(store.startNavigation(old))
        store.dropPin(end, "Chosen instead")
        assertEquals("", state.searchQuery)
        assertEquals(route, store.requestDirectionsToSelected())
        assertTrue(store.startNavigation())
        val guiding = state
        val late = MapPlace("old", "Museum Square", point = GeoPoint(0.0, 0.02))
        gate.complete(MapsSearchOutcome(listOf(late), MapsDataSource.ALPHA_CLOUD, ""))
        pending.await()
        assertTrue(store.submitSearch("0,0.02").isEmpty())
        store.updateSearchQuery("Delayed keystroke")
        store.clearSearch()
        store.selectPlace(late)
        assertTrue(state === guiding)
        assertEquals(2, requests)
    }

    @Test
    fun anAgentSearchStartsWithoutLocationAndBackRejectsTheLateResult() = runTest {
        store.dropPin(end)
        assertEquals(route, store.requestDirectionsToSelected(explicitOrigin = start))
        val gate = CompletableDeferred<MapsSearchOutcome>()
        results = gate
        val ask = VerifiedAgentOpen("alpha://maps/search?q=Monument", null, 0, null, null)
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            MapsAgentOpenHandler.apply(store, ask)
        }
        assertTrue(state.isSearching)
        assertNull(state.activeRoute)
        assertEquals("Monument", state.searchQuery)
        assertTrue(state.canGoBack)
        store.goBack()
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(start, 10f)
        store.previewWithFix()
        gate.complete(MapsSearchOutcome(listOf(MapPlace("old", "Monument", point = end)), MapsDataSource.ALPHA_CLOUD, ""))
        assertFalse(pending.await())
        assertFalse(state.canGoBack)
        assertEquals("", state.searchQuery)
        assertNull(state.selectedPlace)

        val completion = CompletableDeferred<MapsSearchOutcome>()
        results = completion
        val fresh = async(start = CoroutineStart.UNDISPATCHED) { store.submitSearch("Museum") }
        assertTrue(state.isSearching)
        now += 30_001L
        store.expireFix()
        assertNull(state.userFix)
        assertTrue(state.isSearching)
        val museum = MapPlace("new", "Museum", point = end)
        completion.complete(MapsSearchOutcome(listOf(museum), MapsDataSource.ALPHA_CLOUD, ""))
        assertEquals(listOf(museum), fresh.await())
        assertEquals(listOf(museum), state.searchResults)
    }

    // spec/app/maps/index.md, "Back leaves one mode: navigation to its directions, directions to the place, the place to the search, the search to the map"
    @Test
    fun backRestoresTheAnsweredSearchThenClearsItsMarkersAndAttribution() = runTest {
        val place = MapPlace("museum", "Museum Square", point = end)
        val answer = MapsSearchOutcome(listOf(place), MapsDataSource.ALPHA_CLOUD, "Source")
        results = CompletableDeferred(answer)
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(start, 10f)
        store.selectPlace(store.submitSearch("Museum Square").single())
        assertEquals(route, store.requestDirectionsToSelected())
        assertTrue(store.startNavigation())
        store.goBack()
        assertFalse(state.isNavigating)
        assertEquals(MapsSheet.DIRECTIONS, state.activeSheet)
        assertEquals(route, state.activeRoute)
        store.goBack()
        assertEquals(MapsSheet.PLACE_DETAIL, state.activeSheet)
        assertEquals(place, state.selectedPlace)
        assertNull(state.activeRoute)
        store.goBack()
        assertEquals(MapsSheet.SEARCH_RESULTS, state.activeSheet)
        assertNull(state.selectedPlace)
        assertEquals(answer.places, state.searchResults)
        assertEquals("Museum Square", state.searchQuery)
        assertEquals("Source", state.searchAttribution)
        store.goBack()
        assertEquals(MapsSheet.NONE, state.activeSheet)
        assertFalse(state.canGoBack)
        assertTrue(state.searchResults.isEmpty())
        assertEquals("", state.searchQuery)
        assertNull(state.searchSource)
        assertEquals("", state.searchAttribution)
    }

    @Test
    fun rotationPreservesGuidanceButAnotherOwnerClearsTheWholeVisitAndKeepsDevicePins() = runTest {
        var session = owner('a')
        val visits = MapsVisits({ session }, { null })
        val first = visits.current.value
        store.dropPin(start, "Device favorite")
        val pin = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        store.updateSearchQuery("Old destination")
        preview()
        assertTrue(store.startNavigation())
        val navigating = state
        val turn = requireNotNull(navigating.spokenTurn(first))
        assertEquals("Continue east", turn.words(start))
        assertNull(navigating.copy(activeRoute = route.copy(google = true)).spokenTurn(first))
        assertNull(navigating.copy(selectedPlace = requireNotNull(state.selectedPlace).copy(google = true)).spokenTurn(first))
        assertNull(navigating.copy(isNavigating = false).spokenTurn(first))
        assertFalse(visits.refresh(store) { error("rotation must not retire the same visit") })
        assertTrue(state === navigating)
        assertTrue(visits.accepts(first))
        session = owner('b')
        assertFalse(visits.accepts(first))
        var retired = false
        assertTrue(visits.refresh(store) { retired = true })
        assertTrue(retired)
        assertEquals(MapsUiState(savedPlaces = listOf(pin)), state)
        assertFalse(store.startNavigation(navigating.activeRoute))
        assertFalse(visits.accepts(first))
        assertTrue(visits.accepts(visits.current.value))
    }

    @Test
    fun unchangedMapCannotRetainAnEarlierOwnersDirectAction() = runTest {
        var session = owner('a')
        val visits = MapsVisits({ session }, { null })
        val frames = MapsScreenFrames()
        val pills = SearchPillFrames<MapsUiState> { it.searchQuery }
        pills.foregroundChanged(true)
        pills.placed(MountedSearchPill { SearchPillDrawing("", clearVisible = false, emptyHintVisible = true) }, true)
        val buttons = mapOf<MapsPlacement.Target, Any>(MapsPlacement.Button.OPEN_SEARCH to Any())
        fun frame() = requireNotNull(frames.capture(state, MapTileStyle.LIGHT, pills.capture(state), buttons, visits.current.value))
        val caller = Any()
        val actions = ScreenActions<Any, MapsScreenFrame> { store.mapsScreenSurface(it, frames) { _, _ -> true } }
        val shown = frame()
        val open = requireNotNull(actions.offer(caller, shown)).targets.single { it.label == MapsPlacement.Button.OPEN_SEARCH.label }
        assertTrue(shown === frame())
        session = owner('b')
        assertTrue(visits.refresh(store) {})
        assertFalse(shown === frame())
        assertFalse(actions.perform(caller, frame(), open.id, ScreenInput.Press) == true)
        assertEquals(MapsUiState(), state)
    }

    @Test
    fun changingOwnerWhileResidentIsStoppedRetiresTheManualPreviewAndAnonymousReturnsForgetSearch() = runTest {
        var scope: String? = owner('a').ownerScope
        val visits = MapsVisits({ null }, { scope })
        store.dropPin(end)
        assertEquals(route, store.requestDirectionsToSelected(explicitOrigin = start))
        store.setLocationPermissionGranted(false)
        assertEquals(route, state.activeRoute)
        scope = owner('b').ownerScope
        assertTrue(visits.refresh(store) {})
        assertEquals(MapsUiState(), state)
        scope = null
        assertTrue(visits.refresh(store) {})
        val guest = visits.current.value
        store.updateSearchQuery("Offline")
        assertFalse(visits.refresh(store) {})
        assertEquals("Offline", state.searchQuery)
        assertTrue(visits.refresh(store, leaving = true) {})
        assertFalse(visits.accepts(guest))
        assertEquals(MapsUiState(), state)
    }

    @Test
    fun startingTheResidentForTheSameOwnerKeepsIncomingDirectionsButRetiresTheOldFrame() = runTest {
        val resident = owner('a')
        var session: ResidentSession? = null
        val visits = MapsVisits({ session }, { resident.ownerScope })
        val initial = visits.current.value
        val gate = CompletableDeferred<Unit>()
        delay = gate
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(start, 10f)
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            store.handleParsedIntent(requireNotNull(MapsIntentParser.parseUri("google.navigation:q=0,0.01")))
        }
        assertTrue(state.isLoadingRoute)
        val pin = requireNotNull(state.selectedPlace)
        session = resident
        assertTrue(visits.workIsCurrent())
        assertFalse(visits.accepts(initial))
        assertTrue(visits.refresh(store) { error("starting the resident cancelled manual directions") })
        assertFalse(visits.accepts(initial))
        assertTrue(visits.accepts(visits.current.value))
        gate.complete(Unit)
        pending.await()
        assertEquals(pin, state.selectedPlace)
        assertEquals(route, state.activeRoute)
        assertFalse(state.isNavigating)
        session = owner('a', 2)
        assertFalse(visits.workIsCurrent())
        assertTrue(visits.refresh(store) {})
        assertEquals(MapsUiState(), state)
    }

    @Test
    fun disconnectAndSameOwnerRebindRejectLateLocationAndRouteWork() = runTest {
        var session: ResidentSession? = owner('a')
        val visits = MapsVisits({ session }, { null })
        val old = visits.current.value
        assertTrue(MapsAgentOpenHandler.apply(store, navigate))
        assertEquals(end, state.selectedPlace?.point)
        session = null
        assertTrue(visits.refresh(store) {})
        session = owner('a')
        assertTrue(visits.refresh(store) {})
        assertFalse(visits.accepts(old))
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(start, 10f)
        store.previewWithFix()
        assertNull(state.selectedPlace)
        assertEquals(0, requests)
        store.dropPin(end)
        val gate = CompletableDeferred<Unit>()
        delay = gate
        val previous = async(start = CoroutineStart.UNDISPATCHED) { store.requestDirectionsToSelected(explicitOrigin = start) }
        assertTrue(state.isLoadingRoute)
        session = owner('a', 2)
        assertTrue(visits.refresh(store) {})
        store.updateSearchQuery("New visit")
        gate.complete(Unit)
        assertNull(previous.await())
        assertEquals(MapsUiState(searchQuery = "New visit", autoCenterOnFirstFix = false), state)
    }

    @Test
    fun unavailableGuidanceNeverOffersOrPromisesStartAndMalformedRoutesAreDiscarded() = runTest {
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(start, 10f)
        val previews = listOf(
            route.copy(source = MapsDataSource.DIRECT_GEODESIC),
            route.copy(google = true),
            route.copy(steps = emptyList()),
            route.copy(geometry = listOf(start, start)),
        )
        val malformed = listOf(
            route.copy(geometry = emptyList()),
            route.copy(distanceMeters = Double.NaN),
            route.copy(geometry = listOf(start, GeoPoint(100.0, 3.0))),
            route.copy(mode = TravelMode.WALK),
        )
        for (candidate in previews + malformed) {
            response = candidate
            var receipt: Pair<String?, String?>? = null
            val ask = VerifiedAgentOpen(
                "alpha://maps/navigate?lat=0&lng=0.01", "id", 1, "ticket", null,
                AgentOpenReplySink { _, _, body, error -> receipt = body to error },
            )
            assertFalse(MapsAgentOpenHandler.apply(store, ask))
            assertEquals(null to "Unavailable", receipt)
            assertEquals(candidate.takeIf { it in previews }, state.activeRoute)
            assertEquals(candidate.google, state.googleMapMissing)
            val frames = MapsScreenFrames()
            val actions = ScreenActions<Any, MapsScreenFrame> { store.mapsScreenSurface(it, frames) { _, _ -> null } }
            val frame = frames.capture(state, MapTileStyle.LIGHT, null, mapOf(MapsPlacement.Button.CLOSE_DIRECTIONS to Any()))
            assertTrue(actions.offer(Any(), frame)?.targets.orEmpty().none { it.label == "Start navigation" })
            assertFalse(store.startNavigation())
            store.handleParsedIntent(requireNotNull(MapsIntentParser.parseUri("google.navigation:q=0,0.01")))
            assertFalse(store.startNavigation())
            assertFalse(state.isNavigating)
        }
    }

    @Test
    fun unavailableMapCannotDispatchAnUnintendedRoute() = runTest {
        for (place in listOf(
            MapPlace("google", "Park", point = end, providerId = "google"),
            MapPlace("unverified", "Park", point = end, unverifiedReference = true),
        )) {
            store.selectPlace(place)
            assertNull(store.requestDirectionsToSelected(explicitOrigin = start))
            assertEquals(place, state.selectedPlace)
            assertEquals(MapsSheet.PLACE_DETAIL, state.activeSheet)
        }
        assertEquals(0, requests)
    }

    // spec/app/maps/navigation.md, "A failed request keeps the route already shown"
    // spec/app/maps/index.md, "A finger held still on the map for half a second drops a pin there, never during guidance"
    @Test
    fun failedModeChangeKeepsTheOriginalRouteAndGuidanceCannotBeReplacedByATapOrMissingMap() = runTest {
        preview()
        fun holdKeepsRoute() {
            val before = state
            store.holdMap(start)
            assertTrue(state === before)
        }
        holdKeepsRoute()
        val gate = CompletableDeferred<Unit>()
        delay = gate
        val pending = async(start = CoroutineStart.UNDISPATCHED) { store.requestDirectionsToSelected(TravelMode.WALK) }
        holdKeepsRoute()
        assertTrue(state.activeRoute === route)
        assertTrue(state.isLoadingRoute)
        assertFalse(store.startNavigation())
        gate.complete(Unit)
        assertNull(pending.await())
        assertFalse(state.isLoadingRoute)
        response = route.copy(mode = TravelMode.WALK, source = MapsDataSource.DIRECT_GEODESIC)
        assertNull(store.requestDirectionsToSelected(TravelMode.WALK))
        assertTrue(state.activeRoute === route)
        assertEquals(TravelMode.DRIVE, state.travelMode)
        assertTrue(store.startNavigation())
        holdKeepsRoute()
        val count = requests
        assertNull(store.requestDirectionsToSelected(TravelMode.WALK))
        assertEquals(count, requests)
        response = route.copy(google = true)
        assertEquals(RerouteOutcome.NoRoute, store.rerouteActiveNavigation())
        assertTrue(state.activeRoute === route)
        assertTrue(state.isNavigating)
        store.goBack()
        holdKeepsRoute()
        store.goBack()
        store.holdMap(start)
        assertEquals(start, state.selectedPlace?.point)
        assertTrue(state.selectedPlace?.localPin == true)
        assertNull(state.activeRoute)
    }

    @Test
    fun deniedLocationAllowsViewingTheDestinationAndAnExplicitStartingPoint() = runTest {
        var result: String? = null
        val ask = VerifiedAgentOpen(
            "alpha://maps/directions?lat=0&lng=0.01", "id", 1, "ticket", null,
            AgentOpenReplySink { _, _, body, _ -> result = body },
        )
        assertTrue(MapsAgentOpenHandler.apply(store, ask))
        assertTrue(result.orEmpty().contains("awaiting-location"))
        assertEquals(0, requests)
        assertEquals(end, state.selectedPlace?.point)
        assertEquals(route, store.requestDirectionsToSelected(explicitOrigin = start))
        store.onDeviceLocationDisabled()
        assertEquals(route, state.activeRoute)
        assertNull(state.userLocation)
        assertFalse(store.startNavigation())
    }

    @Test
    fun revocationOrLosingTheProviderDropsGuidanceRouteAndPreciseLocationIncludingLateFixes() = runTest {
        repeat(2) { attempt ->
            preview()
            assertTrue(store.startNavigation())
            if (attempt == 0) store.setLocationPermissionGranted(false) else store.onDeviceLocationDisabled()
            store.onUserLocationUpdated(start, 4f)
            assertFalse(state.isNavigating)
            assertFalse(state.isFollowingUser)
            assertNull(state.userLocation)
            assertNull(state.activeRoute)
            assertEquals(MapsSheet.PLACE_DETAIL, state.activeSheet)
            assertEquals(end, state.cameraCenter)
            assertEquals(end, state.selectedPlace?.point)
            assertNull(store.rerouteActiveNavigation())
        }
    }

    @Test
    fun revocationWhileRoutingInvalidatesPendingReplyAndOfflineRerouteKeepsRealRoute() = runTest {
        preview()
        assertTrue(store.startNavigation())
        response = route.copy(source = MapsDataSource.DIRECT_GEODESIC)
        assertEquals(RerouteOutcome.NoRoute, store.rerouteActiveNavigation())
        assertTrue(state.activeRoute === route)
        response = route
        val gate = CompletableDeferred<Unit>()
        delay = gate
        val pending = async(start = CoroutineStart.UNDISPATCHED) { store.rerouteActiveNavigation() }
        assertTrue(state.isLoadingRoute)
        store.onLocationPermissionDenied()
        gate.complete(Unit)
        assertNull(pending.await())
        assertNull(state.activeRoute)
        assertFalse(state.isLoadingRoute)
        assertNull(state.userLocation)
        assertFalse(state.isNavigating)
    }

    // spec/app/maps/index.md, "Arriving with Maps away is told once on the phone"
    @Test
    fun staleFixWaitsWithoutAdvancingAndOnlyTheFirstPreciseArrivalCanNotify() = runTest {
        preview()
        assertTrue(store.startNavigation())
        val arrivals = mutableListOf<MapPlace>()
        val destination = requireNotNull(state.selectedPlace)
        now += 30_001L
        store.expireFix()
        assertTrue(state.isNavigating)
        assertNull(state.userLocation)
        assertEquals(route, state.activeRoute)
        assertEquals(0, state.activeStepIndex)
        assertEquals(MapsStore.PRECISE_GUIDANCE_MESSAGE, state.statusMessage)
        store.onUserLocationUpdated(end, 31f) { arrivals += it }
        assertTrue(arrivals.isEmpty())
        store.onUserLocationUpdated(end, 5f) {
            assertTrue(state.isNavigating)
            arrivals += it
        }
        store.onUserLocationUpdated(end, 5f) { arrivals += it }
        assertEquals(listOf(destination), arrivals)
        assertFalse(state.isNavigating)
    }

    // spec/app/maps/index.md, "The phone guides with the screen off only for the journey that just started"
    @Test
    fun retirementDuringArrivalDoesNotWriteTheFixOrDestinationIntoANewVisit() = runTest {
        preview()
        assertTrue(store.startNavigation())
        store.onUserLocationUpdated(end, 5f) { store.forgetVisit() }
        assertNull(state.userLocation)
        assertNull(state.selectedPlace)
        assertNull(state.activeRoute)
        assertNull(state.statusMessage)
    }

    @Test
    fun leavingWithoutServiceReleasesTheFixAndRequiresAnExplicitStartOnReturn() = runTest {
        preview()
        assertTrue(store.startNavigation())
        store.stopNavigation()
        store.releaseGuidanceFix()
        assertFalse(state.isNavigating)
        assertNull(state.userLocation)
        assertEquals(route, state.activeRoute)
        assertFalse(store.startNavigation())
        store.onUserLocationUpdated(start, 10f)
        assertFalse(state.isNavigating)
        assertTrue(store.startNavigation())
        store.setLocationPermissionGranted(false)
        assertNull(state.activeRoute)
        assertNull(state.userLocation)
        assertFalse(state.isNavigating)
    }

    @Test
    fun fixesRequireFreshMonotonicAccuratePositionsAtStartAtRerouteAndWhenFollowing() = runTest {
        preview()
        now += 30_001L
        assertFalse(store.startNavigation())
        store.expireFix()
        assertNull(state.userLocation)
        assertNull(state.activeRoute)
        preview()
        assertTrue(store.startNavigation())
        store.onUserLocationUpdated(start, 7f, isApproximate = true)
        assertEquals(0, state.activeStepIndex)
        assertEquals(RerouteOutcome.Unavailable, store.rerouteActiveNavigation())
        store.onUserLocationUpdated(start, 51f)
        assertEquals(0, state.activeStepIndex)
        store.onUserLocationUpdated(start, 5f, capturedAtMs = now + 5_001L)
        assertEquals(0, state.activeStepIndex)
        store.onUserLocationUpdated(start, 50f)
        assertEquals(1, state.activeStepIndex)
        store.onUserLocationUpdated(end, 31f)
        assertTrue(state.isNavigating)
        store.onUserLocationUpdated(end, 30f)
        assertFalse(state.isNavigating)
        assertFalse(state.isFollowingUser)
        assertTrue(state.statusMessage.orEmpty().startsWith("Arrived"))
    }

    @Test
    fun beyondNeedsTwoSuccessiveFixesAndAnOffRouteFixCannotAdvanceTheTurn() = runTest {
        preview()
        assertTrue(store.startNavigation())
        val beyond = GeoPoint(0.0, 0.001)
        store.onUserLocationUpdated(beyond, 5f)
        assertEquals(0, state.activeStepIndex)
        assertTrue(store.onUserLocationUpdated(GeoPoint(0.001, 0.001), 4f))
        store.onUserLocationUpdated(beyond, 5f)
        assertEquals(0, state.activeStepIndex)
        now++
        store.onUserLocationUpdated(beyond, 5f)
        assertEquals(1, state.activeStepIndex)
        assertFalse(state.beyondTurn)
    }

    @Test
    fun locationDisclosureRunsOnlyForAnOwnerTapAndDenialRoutesSubsequentTapsToSettings() {
        assertEquals(LocateAction.EXPLAIN, state.locateAction(granted = false, asked = false, prompting = false))
        assertEquals(LocateAction.IGNORE, state.locateAction(granted = false, asked = true, prompting = true))
        assertEquals(LocateAction.SETTINGS, state.locateAction(granted = false, asked = true, prompting = false))
        assertEquals(LocateAction.RECENTER, state.locateAction(granted = true, asked = false, prompting = false))
        assertFalse(state.canTryNetwork)
        store.setLocationPermissionGranted(true)
        store.recenterOnUserLocation()
        assertEquals(LocateAction.IGNORE, state.locateAction(granted = true, asked = true, prompting = false))
        assertFalse(state.canTryNetwork)
    }

    @Test
    fun onlyCurrentInformedNetworkFallbackCanStartOnceAndFixRevocationOrDismissCancelsTheOffer() {
        store.setLocationPermissionGranted(true)
        store.recenterOnUserLocation()
        assertFalse(store.beginNetworkLookup(state))
        store.onLocationWaitSlow()
        val shown = state
        assertTrue(shown.canTryNetwork)
        assertFalse(store.beginNetworkLookup(shown.copy()))
        assertTrue(store.beginNetworkLookup(shown))
        assertFalse(store.beginNetworkLookup(shown))
        assertFalse(state.canTryNetwork)
        store.onLocationWaitSlow()
        val retry = state
        store.dismissStatusMessage()
        assertFalse(store.beginNetworkLookup(retry))
        assertFalse(state.isLocatingUser)
        store.recenterOnUserLocation()
        store.onLocationWaitSlow()
        val pending = state
        store.onUserLocationUpdated(start, 12f)
        assertFalse(store.beginNetworkLookup(pending))
        assertFalse(state.canTryNetwork)
        store.forgetVisit()
        store.setLocationPermissionGranted(true)
        store.recenterOnUserLocation()
        store.onLocationWaitSlow()
        assertTrue(store.beginNetworkLookup(state))
        store.onUserLocationUpdated(start, 900f, isApproximate = true)
        assertNull(state.statusMessage)
        store.onLocationPermissionDenied()
        assertFalse(store.beginNetworkLookup(shown))
    }

    // spec/app/maps/index.md, "Losing the location ends what held it"
    @Test
    fun losingLocationForgetsAFixBehindCardsThatCannotRecenterTheMap() = runTest {
        val centers = mutableListOf<GeoPoint?>()
        val observer = object : MapsRemoteService by remote {
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                centers.add(near)
                return remote.searchPlaces(query, near)
            }
        }
        val maps = MapsStore(observer, elapsedMs = { now })
        for (place in listOf(
            MapPlace("one", "Park", point = end, providerId = "google"),
            MapPlace("two", "Cafe", point = end, unverifiedReference = true),
        )) {
            maps.setLocationPermissionGranted(true)
            maps.onUserLocationUpdated(start, 5f)
            maps.recenterOnUserLocation()
            maps.selectPlace(place)
            assertEquals(start, maps.uiState.value.cameraCenter)
            assertTrue(maps.uiState.value.cameraFromFix)
            maps.setLocationPermissionGranted(false)
            assertEquals(MapsUiState().cameraCenter, maps.uiState.value.cameraCenter)
            maps.setActiveSheet(MapsSheet.NONE)
            maps.submitSearch("Monument")
            assertEquals(MapsUiState().cameraCenter, centers.last())
        }
    }

    // spec/app/maps/index.md, "Typing searches once the owner pauses for 350 milliseconds, and Enter searches at once"
    @Test
    fun ownerAndAssistantSearchChangesRetireTheFinderBeforeALateFixCanMoveTheMap() = runTest {
        suspend fun checkEdit(expected: String, edit: suspend (MapsStore, MapsUiState) -> Unit) {
            var cancellations = 0
            val maps = MapsStore(remote, elapsedMs = { now }, cancelFinder = { cancellations++ })
            maps.updateSearchQuery("Museum")
            maps.setLocationPermissionGranted(true)
            val stale = maps.uiState.value
            assertFalse(maps.recenterOnUserLocation())
            maps.onLocationWaitSlow()
            assertTrue(maps.beginNetworkLookup(maps.uiState.value))
            val checking = maps.uiState.value
            val count = cancellations
            assertNull(maps.clearSearchOnScreen(stale))
            assertNull(maps.replaceSearchOnScreen(stale, "Wrong visit"))
            assertEquals(count, cancellations)
            assertTrue(checking === maps.uiState.value)
            edit(maps, checking)
            val edited = maps.uiState.value
            assertEquals(count + 1, cancellations)
            assertEquals(expected, edited.searchQuery)
            assertFalse(edited.isLocatingUser)
            assertFalse(edited.isFollowingUser)
            maps.onLocationWaitSlow()
            maps.onUserLocationUpdated(start, 6f)
            val after = maps.uiState.value
            assertEquals(edited.statusMessage, after.statusMessage)
            assertEquals(expected, after.searchQuery)
            assertEquals(checking.cameraCenter, after.cameraCenter)
            assertEquals(checking.zoom, after.zoom, 0.0)
            assertTrue(maps.recenterOnUserLocation())
            assertEquals(start, maps.uiState.value.cameraCenter)
        }
        checkEdit("Museum Lane") { maps, _ -> maps.updateSearchQuery("Museum Lane") }
        checkEdit("") { maps, _ -> maps.clearSearch() }
        checkEdit("Museum") { maps, _ -> maps.submitSearch() }
        checkEdit("Square") { maps, shown -> assertTrue(maps.replaceSearchOnScreen(shown, "Square") != null) }
        checkEdit("") { maps, shown -> assertTrue(maps.clearSearchOnScreen(shown) != null) }
    }

    @Test
    fun clearingDuringTheFirstQuietLocationReadKeepsTheCameraUntilAnExplicitRecenter() {
        store.setLocationPermissionGranted(true)
        val initial = state.cameraCenter
        store.clearSearch()
        store.onUserLocationUpdated(start, 6f)
        assertEquals(initial, state.cameraCenter)
        assertTrue(store.recenterOnUserLocation())
        assertEquals(start, state.cameraCenter)
        store.forgetVisit()
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(end, 6f)
        assertEquals(end, state.cameraCenter)
    }

    @Test
    fun ageAndAccuracyBoundariesMatchTheGuidanceModel() {
        fun fix(age: Long, accuracy: Float = 50f) = MapsLocationFix(start, accuracy, false, now - age)
        assertTrue(fix(30_000).canGuide(now))
        assertTrue(fix(-5_000).canGuide(now))
        assertFalse(fix(30_001).canGuide(now))
        assertFalse(fix(-5_001).canGuide(now))
        assertFalse(fix(0, -1f).canGuide(now))
        assertFalse(fix(0, Float.NaN).canGuide(now))
        assertFalse(fix(0).copy(accuracyMeters = null).canGuide(now))
    }
}

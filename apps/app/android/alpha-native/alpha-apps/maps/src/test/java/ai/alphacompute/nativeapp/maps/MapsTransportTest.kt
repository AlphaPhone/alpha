package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import androidx.compose.ui.geometry.Rect
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapsTransportTest {
    private val origin = GeoPoint(36.0, -122.0)
    private val target = GeoPoint(37.0, -121.0)

    // spec/app/maps/index.md, ""Use my location" locates once when allowed, asks when it may, and otherwise opens Settings"
    @Test
    fun reviewedRecenterTakesOneLiveFixOrCancelsAndCanRecover() = runTest {
        val requests = ReviewedRecenter()
        var current = true
        fun waitForFix() = async(start = CoroutineStart.UNDISPATCHED) { requests.next(100L) { current } }
        val first = waitForFix()
        assertNull(requests.next(100L) { true })
        assertNull(requests.take(null, 110L))
        assertNull(requests.take(100L, 110L))
        assertNull(requests.take(120L, 110L))
        assertFalse(first.isCompleted)
        current = false
        assertNull(requests.take(105L, 110L))
        assertNull(first.await())
        assertNull(waitForFix().await())
        current = true
        val paused = waitForFix()
        requests.cancel()
        assertNull(paused.await())
        assertNull(requests.take(110L, 112L))
        val timedOut = waitForFix()
        assertNull(requests.take(110L, 3_000_000_101L))
        assertNull(timedOut.await())
        val cancelled = waitForFix()
        cancelled.cancel()
        assertNull(requests.take(110L, 112L))
        cancelled.join()
        val boundary = waitForFix()
        val last = requireNotNull(requests.take(3_000_000_100L, 3_000_000_100L))
        assertTrue(last.complete(null))
        assertNull(boundary.await())
        val resumed = waitForFix()
        val reading = requireNotNull(requests.take(110L, 112L))
        assertNull(requests.take(111L, 112L))
        val centered = MapsUiState(cameraCenter = target)
        assertTrue(reading.complete(centered))
        assertTrue(resumed.await() === centered)
    }

    // spec/app/maps/index.md, ""Use my location" locates once when allowed, asks when it may, and otherwise opens Settings"
    @Test
    fun recenterRequiresTheVisibleDotAndTheSameGrantedMapEvenAfterReview() = runTest {
        val canvas = Rect(0f, 0f, 400f, 800f)
        val top = Rect(0f, 0f, 400f, 370f)
        val bottom = Rect(0f, 430f, 400f, 800f)
        assertTrue(visibleCenter(canvas, top, bottom, 430f))
        assertFalse(visibleCenter(canvas, null, bottom, 430f))
        assertFalse(visibleCenter(canvas, Rect(0f, 0f, 400f, 371f), bottom, 430f))
        assertFalse(visibleCenter(canvas, top, Rect(0f, 429f, 400f, 800f), 430f))
        assertFalse(visibleCenter(canvas, top, bottom, 429f))

        val store = MapsStore(HybridMapsRemoteService(Probe { null }, Fallback()), elapsedMs = { 1_000L })
        val pills = SearchPillFrames<MapsUiState> { it.searchQuery }
        pills.foregroundChanged(true)
        pills.placed(MountedSearchPill {
            SearchPillDrawing("", clearVisible = false, emptyHintVisible = true)
        }, true)
        val screens = MapsScreenFrames()
        var visit = categoryOwner()
        var map = Any()
        var granted: Boolean? = false
        var complete = true
        var visible = true
        var held = false
        var dot: MapsLocationFix? = null
        fun draw(): MapsScreenFrame {
            val state = store.uiState.value
            val targets = buildSet<MapsPlacement.Target> {
                add(state.searchPane?.size?.next ?: MapsPlacement.Button.OPEN_SEARCH)
                if (complete) add(MapsPlacement.Credits(map))
                if (visible) add(MapsPlacement.Recenter(map, dot, granted))
            }
            return requireNotNull(screens.capture(state, MapTileStyle.LIGHT, pills.capture(state),
                targets.associateWith { it }, visit, held = held))
        }
        var presses = 0
        val caller = Any()
        val actions = ScreenActions<Any, MapsScreenFrame> { before ->
            store.mapsScreenSurface(before, screens, recenter = { frame, button ->
                presses++
                store.onUserLocationUpdated(target, 16f, true, 999L, recenterOnce = true)
                val moved = store.uiState.value
                assertEquals(target, moved.cameraCenter)
                assertFalse(moved.isFollowingUser)
                assertFalse(draw().centeredFrom(frame, button))
                dot = moved.userFix?.copy()
                assertFalse(draw().centeredFrom(frame, button))
                dot = moved.userFix
                val same = map
                map = Any()
                assertFalse(draw().centeredFrom(frame, button))
                map = same
                granted = null
                assertFalse(draw().centeredFrom(frame, button))
                granted = false
                true.takeIf { draw().centeredFrom(frame, button) }
            }) { _, _ -> null }
        }
        fun recenter() = actions.offer(caller, draw())?.targets?.singleOrNull { it.label == RECENTER_LABEL }
        assertNull(recenter())
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(origin, 4f, true, 500L)
        val stale = requireNotNull(recenter())
        granted = null
        assertEquals(false, actions.perform(caller, draw(), stale.id, ScreenInput.Press))
        assertNull(recenter())
        granted = false
        complete = false
        assertNull(recenter())
        complete = true
        visible = false
        assertNull(recenter())
        visible = true
        held = true
        assertNull(recenter())
        held = false
        val old = requireNotNull(recenter())
        visit = categoryOwner()
        assertEquals(false, actions.perform(caller, draw(), old.id, ScreenInput.Press))
        assertEquals(0, presses)
        requireNotNull(store.openSearchPane(store.uiState.value))
        assertNull(recenter())
        requireNotNull(store.resizeSearch(store.uiState.value, MapsPlacement.Resize.FULL))
        assertNull(recenter())
        requireNotNull(store.resizeSearch(store.uiState.value, MapsPlacement.Resize.PEEK))
        val action = requireNotNull(recenter())
        assertEquals(true, actions.perform(caller, draw(), action.id, ScreenInput.Press))
        assertEquals(false, actions.perform(caller, draw(), action.id, ScreenInput.Press))
        assertEquals(1, presses)
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    @Test
    fun aCategoryCompletingBeforeFirstDrawStillNeedsTheOriginalSheetQueryAndRequest() = runTest {
        val gate = CompletableDeferred<Unit>()
        val remote = HybridMapsRemoteService(Probe { request ->
            if (request.method == "GET") CloudProxyResponse(request.callId, 200, ready) else {
                gate.await()
                CloudProxyResponse(request.callId, 200, categoryReply(shop))
            }
        }, Fallback())
        val provider = requireNotNull(remote.categories(categoryOwner()))
        val store = MapsStore(remote)
        val pane = requireNotNull(store.openSearchPane(store.uiState.value)?.searchPane)
        val request = store.retireRequest()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            store.search("coffee", request, pane = pane, category = provider)
        }
        val loading = store.uiState.value
        assertTrue(loading.isSearching)
        gate.complete(Unit)
        assertEquals("N123", result.await().single().id)
        val loaded = store.uiState.value
        assertEquals(MapsSheet.SEARCH_RESULTS, loaded.activeSheet)
        assertTrue(store.matchesMountedState(loading, loaded, request))
        assertFalse(store.matchesMountedState(loading, loaded.copy(searchPane = MapsSearchPane()), request))
        assertFalse(store.matchesMountedState(loading, loaded.copy(searchQuery = "food"), request))
        store.clearSearch()
        assertFalse(store.matchesMountedState(loading, loaded, request))
    }

    private fun categoryOwner(): MapsVisits.Visit {
        val session = requireNotNull(ResidentSession.read(
            """{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":7}""",
        ))
        return MapsVisits.Visit(session, session.ownerScope)
    }

    private val credit = "© OpenStreetMap contributors (ODbL). Search: Nominatim. Routing: GraphHopper."
    private val ready = """{"available":true,"providerId":"osm","attribution":"$credit","capabilities":{"search":true}}"""
    private val shop = """{"id":"N123","name":"Shop","providerId":"osm","coordinate":{"latitude":37.775,"longitude":-122.419},
        "attribution":"$credit","fetchedAt":1700000000000}"""
    private fun categoryReply(rows: String = "") = """{"providerId":"osm","attribution":"$credit","places":[$rows]}"""

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    @Test
    fun categoryRowsAreBoundToTheirOpenProviderAndPlace() = runTest {
        var answer = categoryReply()
        val fallback = Fallback()
        val remote = HybridMapsRemoteService(Probe {
            CloudProxyResponse(it.callId, 200, if (it.method == "GET") ready else answer)
        }, fallback)
        val provider = requireNotNull(remote.categories(categoryOwner()))
        val way = shop.replace("N123", "W123")
        val relation = shop.replace("N123", "R123")
        answer = categoryReply("$shop,$way,$relation,$shop")
        val found = provider.lookup("coffee", null)
        assertEquals(credit, found.attribution)
        assertEquals(listOf("N123", "W123", "R123"), found.places.map { it.id })
        assertTrue(found.places.all { it.canKeepOrShare && it.canRequestDirections })
        val first = found.places.first()
        assertFalse(mapResultKey(0, first) == mapResultKey(1, first))
        for (wrong in listOf(
            "null", "{}", shop.replace("providerId", "unrelated"),
            shop.replace("\"osm\"", "null"), shop.replace("\"osm\"", "17"), shop.replace("osm", " "),
            shop.replace("osm", "google"), shop.replace("osm", "other"), shop.replace("osm", "osm\",\"provider\":\"other"),
            shop.replace(credit, "Google Maps"), shop.replace(credit, ""), shop.replace(credit, "Other credit"),
            shop.replace("N123", "N0"), shop.replace("N123", "near"), shop.replace("N123", "N123\",\"placeId\":\"W123"),
            shop.replace("37.775", "91"), shop.replace("Shop", "Elsewhere"),
        )) {
            answer = categoryReply("$shop,$wrong")
            assertTrue(wrong, runCatching { provider.lookup("coffee", null) }.isFailure)
        }
        assertEquals(0, fallback.calls)
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    @Test
    fun retiringASearchCancelsItsPendingDispatchWithoutCancellingTheOwner() = runTest {
        for (retire in listOf<(MapsStore) -> Unit>(
            { it.goBack() }, { it.clearSearch() }, { it.updateSearchQuery("new") },
            { it.setLocationPermissionGranted(false) }, { it.forgetVisit() },
        )) {
            val gate = CompletableDeferred<Unit>()
            var queued = false
            var sent = 0
            val fallback = Fallback()
            val remote = HybridMapsRemoteService(Probe { request ->
                if (request.method == "GET") CloudProxyResponse(request.callId, 200, ready) else {
                    queued = true
                    gate.await()
                    sent++
                    CloudProxyResponse(request.callId, 200, categoryReply(shop))
                }
            }, fallback)
            val provider = requireNotNull(remote.categories(categoryOwner()))
            val store = MapsStore(remote)
            store.setLocationPermissionGranted(true)
            val pane = requireNotNull(store.openSearchPane(store.uiState.value)?.searchPane)
            val pending = launch(start = CoroutineStart.UNDISPATCHED) {
                store.search("coffee", store.retireRequest(), pane = pane, category = provider)
            }
            assertTrue(queued && store.uiState.value.isSearching)
            retire(store)
            val next = store.uiState.value
            gate.complete(Unit)
            pending.join()
            assertTrue(pending.isCancelled)
            assertEquals(0, sent)
            assertTrue(next === store.uiState.value && !next.isSearching && next.searchResults.isEmpty())
            assertEquals(0, fallback.calls)
        }
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    @Test
    fun visibleSearchDropsDisconnectedCategoriesAndChecksEachNewBindingOnce() = runTest {
        val owner = categoryOwner()
        val bindings = MutableStateFlow<Any?>(null)
        val delayed = CompletableDeferred<Unit>()
        var reads = 0
        var connects = 0
        val probe = object : MapsCloudBrokerProbe {
            override val bindingIdentity get() = bindings.value
            override val isConnected get() = bindingIdentity != null
            override fun connect() { connects++ }
            override fun disconnect() = Unit
            override suspend fun request(request: CloudProxyRequest, timeoutMs: Long): CloudProxyResponse {
                assertEquals("GET", request.method)
                assertEquals(MapsCloudContract.PATH_CAPABILITIES, request.path)
                assertTrue(request.resident === owner.session)
                if (++reads == 2) delayed.await()
                return CloudProxyResponse(request.callId, 200, ready)
            }
        }
        val remote = HybridMapsRemoteService(probe, Fallback())
        var shown: MapsCategoryProvider? = null
        val watcher = launch { remote.watchCategories(owner, bindings) { shown = it } }
        try {
            testScheduler.runCurrent()
            assertEquals(1, connects)
            assertEquals(0, reads)
            bindings.value = Any()
            testScheduler.runCurrent()
            val first = requireNotNull(shown)
            assertTrue(first.available())
            assertEquals(1, reads)
            bindings.value = null
            assertFalse(first.available())
            testScheduler.runCurrent()
            assertNull(shown)
            assertEquals(2, connects)
            bindings.value = Any()
            testScheduler.runCurrent()
            assertEquals(2, reads)
            assertNull(shown)
            bindings.value = Any()
            testScheduler.runCurrent()
            val replacement = requireNotNull(shown)
            delayed.complete(Unit)
            testScheduler.runCurrent()
            assertTrue(shown === replacement && replacement.available() && !first.available())
            assertEquals(3, reads)
        } finally {
            watcher.cancel()
        }
        watcher.join()
        bindings.value = Any()
        testScheduler.runCurrent()
        assertEquals(3, reads)
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    @Test
    fun aCategoryAnswerAfterBrokerReplacementIsNotAccepted() = runTest {
        val gate = CompletableDeferred<Unit>()
        val probe = Probe { request ->
            if (request.method == "GET") CloudProxyResponse(request.callId, 200, ready) else {
                gate.await()
                CloudProxyResponse(request.callId, 200, categoryReply(shop))
            }
        }
        val remote = HybridMapsRemoteService(probe, Fallback())
        val provider = requireNotNull(remote.categories(categoryOwner()))
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { provider.lookup("coffee", null) }
        }
        probe.bindingIdentity = Any()
        gate.complete(Unit)
        assertTrue(pending.await().isFailure)
        assertFalse(provider.available())
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    @Test
    fun categoryCoverageAndSearchUseTheSameSignedProviderWithoutFallback() = runTest {
        val owner = categoryOwner()
        val calls = mutableListOf<CloudProxyRequest>()
        val fallback = Fallback()
        var answer = ready
        val remote = HybridMapsRemoteService(Probe {
            calls.add(it)
            CloudProxyResponse(it.callId, 200, answer)
        }, fallback)
        assertNull(remote.categories(MapsVisits.Visit(null, owner.owner)))
        assertTrue(calls.isEmpty())
        for (wrong in listOf("{}", ready.replace("true", "false"), ready.replace("osm", "google"),
            ready.replace("search", "map"), ready.replace("true", "\"true\""),
            ready.replace(credit, ""), ready.replace(credit, "Google Maps"))
        ) {
            answer = wrong
            assertNull(remote.categories(owner))
        }
        answer = ready
        val provider = requireNotNull(remote.categories(owner))
        assertEquals("GET", calls.last().method)
        assertNull(calls.last().bodyJson)
        answer = categoryReply()
        for ((category, query) in MapsPlacement.Category.entries.zip(
            listOf("coffee", "food", "gas station", "pharmacy", "groceries", "gym")
        )) {
            assertEquals(query, category.query)
            provider.lookup(query, null)
            assertEquals("POST", calls.last().method)
            assertEquals(MapsCloudContract.PATH_PLACES_SEARCH, calls.last().path)
            assertEquals(MapsJsonCodec.buildCloudSearchBody(query, null), calls.last().bodyJson)
        }
        assertTrue(calls.all { it.resident === owner.session })
        answer = categoryReply().replace("osm", "other")
        assertTrue(runCatching { provider.lookup("coffee", origin) }.isFailure)
        remote.disconnect()
        assertFalse(provider.available())
        val sent = calls.size
        assertTrue(runCatching { provider.lookup("coffee", origin) }.isFailure)
        assertEquals(sent, calls.size)
        assertEquals(0, fallback.calls)
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    // spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface"
    @Test
    fun onlyTheCurrentEmptySheetAndDrawnMapOfferCategoriesAndCredits() = runTest {
        val owner = categoryOwner()
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<CloudProxyRequest>()
        val remote = HybridMapsRemoteService(Probe { request ->
            calls.add(request)
            if (request.method == "GET") CloudProxyResponse(request.callId, 200, ready) else {
                release.await()
                CloudProxyResponse(request.callId, 200, categoryReply())
            }
        }, Fallback())
        val provider = requireNotNull(remote.categories(owner))
        var stops = 0
        val store = MapsStore(remote, cancelFinder = { stops++ })
        val pills = SearchPillFrames<MapsUiState> { it.searchQuery }
        var text = ""
        pills.foregroundChanged(true)
        pills.placed(MountedSearchPill {
            SearchPillDrawing(text, clearVisible = text.isNotEmpty(), emptyHintVisible = text.isEmpty())
        }, true)
        val frames = MapsScreenFrames()
        val info = MapsPlacement.Credits(Any())
        var visible = true
        var visit = owner
        var served = true
        var held = false
        fun draw(): MapsScreenFrame {
            val state = store.uiState.value
            val pane = state.searchPane
            val targets = buildSet<MapsPlacement.Target> {
                if (visible) add(info)
                frames.credits?.let { add(MapsPlacement.CloseCredits(it)) }
                if (pane == null) add(MapsPlacement.Button.OPEN_SEARCH) else {
                    add(pane.size.next)
                    if (visible) add(MapsPlacement.Category.GAS)
                }
            }
            return requireNotNull(frames.capture(state, MapTileStyle.LIGHT, pills.capture(state),
                targets.associateWith { it }, visit, provider = provider.takeIf { served }, held = held))
        }
        val caller = Any()
        val actions = ScreenActions<Any, MapsScreenFrame> { before ->
            store.mapsScreenSurface(before, frames, { frame, category ->
                launch(start = CoroutineStart.UNDISPATCHED) {
                    store.search(category.query, store.retireRequest(), pane = frame.state.searchPane, category = frame.provider)
                }
                true
            }) { expected, matches ->
                text = expected.searchQuery
                true.takeIf { matches(draw()) }
            }
        }
        fun offer() = requireNotNull(actions.offer(caller, draw()))
        fun id(label: String) = offer().targets.single { it.label == label }.id
        suspend fun press(label: String): Boolean? {
            val action = id(label)
            return actions.perform(caller, draw(), action, ScreenInput.Press)
        }
        assertTrue(offer().targets.none { it.label == "Gas" })
        assertEquals(true, press("Search Maps"))
        assertEquals("maps-search", offer().layer)
        val stale = id("Gas")
        assertEquals(true, press("Raise the search"))
        assertEquals(false, actions.perform(caller, draw(), stale, ScreenInput.Press))
        assertEquals(true, press("Lower the search"))
        assertTrue(offer().targets.none { it.label == "Gas" })
        assertEquals(true, press("Show half the search"))
        assertEquals(true, press("Map credits"))
        assertEquals("maps-credits", offer().layer)
        assertEquals(listOf("Map credits"), offer().targets.map { it.label })
        val close = id("Map credits")
        assertEquals(true, press("Map credits"))
        assertEquals(true, press("Map credits"))
        assertEquals(false, actions.perform(caller, draw(), close, ScreenInput.Press))
        assertEquals(true, press("Map credits"))
        assertEquals(0, stops)
        assertTrue(store.uiState.value.autoCenterOnFirstFix)
        visible = false
        assertTrue(offer().targets.none { it.label == "Gas" || it.label == "Map credits" })
        visible = true
        served = false
        assertTrue(offer().targets.none { it.label == "Gas" })
        served = true
        val paused = id("Gas")
        held = true
        assertEquals(false, actions.perform(caller, draw(), paused, ScreenInput.Press))
        assertTrue(offer().targets.none { it.label == "Gas" || it.label == "Map credits" || it.label == "Raise the search" })
        held = false
        val account = id("Gas")
        visit = categoryOwner()
        assertEquals(false, actions.perform(caller, draw(), account, ScreenInput.Press))
        assertTrue(offer().targets.none { it.label == "Gas" })
        visit = owner
        val edited = id("Gas")
        text = "Private"
        store.updateSearchQuery(text)
        assertEquals(false, actions.perform(caller, draw(), edited, ScreenInput.Press))
        assertTrue(offer().targets.none { it.label == "Gas" || it.label.contains(text) })
        store.clearSearch()
        text = ""
        val before = stops
        assertEquals(true, press("Gas"))
        assertEquals("gas station", store.uiState.value.searchQuery)
        assertTrue(store.uiState.value.isSearching)
        assertEquals(before + 1, stops)
        assertFalse(store.uiState.value.autoCenterOnFirstFix)
        assertNull(actions.offer(caller, draw()))
        assertEquals(1, calls.count { it.method == "POST" })
        store.goBack()
        release.complete(Unit)
        assertNull(store.uiState.value.searchPane)
        assertTrue(store.uiState.value.searchQuery.isEmpty())
    }

    // spec/app/maps/index.md, "A saved list that cannot be read is never written over, and a change is told only once it reads back"
    @Test
    fun unreadableSavedListsStayProtectedAcrossVisitsAndReadbackControlsTheNotice() {
        val remote = HybridMapsRemoteService(Probe { null }, Fallback())
        val memory = InMemorySavedPlacesPersistence()
        var unreadable = true
        var written = 0
        var discard = false
        val db = object : SavedPlacesPersistence by memory {
            override fun loadAll(): List<SavedPlaceEntry> {
                check(!unreadable)
                return memory.loadAll()
            }
            override fun upsert(place: SavedPlaceEntry) {
                written++
                if (!discard) memory.upsert(place)
            }
            override fun delete(id: String) {
                written++
                if (!discard) memory.delete(id)
            }
        }
        val restoredUnreadable = MapsStore(remote, db)
        assertFalse(restoredUnreadable.uiState.value.savedReadable)
        assertEquals("Saved places could not be read. Existing data has not been replaced.", restoredUnreadable.uiState.value.statusMessage)
        unreadable = false
        restoredUnreadable.forgetVisit()
        restoredUnreadable.dropPin(origin)
        assertNull(restoredUnreadable.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        assertEquals(0, written)

        val store = MapsStore(remote, db)
        store.dropPin(origin, "Here")
        discard = true
        assertNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        assertEquals("Saved places could not be changed.", store.uiState.value.statusMessage)
        discard = false
        val saved = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        assertEquals("Place saved on this device.", store.uiState.value.statusMessage)
        discard = true
        store.deleteSavedPlace(saved.id)
        assertEquals("Saved places could not be changed.", store.uiState.value.statusMessage)
        assertEquals(listOf(saved), store.uiState.value.savedPlaces)
        unreadable = true
        store.deleteSavedPlace(saved.id)
        assertFalse(store.uiState.value.savedReadable)
        val prior = written
        store.deleteSavedPlace(saved.id)
        assertNull(store.saveSelectedPlace(SavedPlaceSlot.HOME))
        assertEquals(prior, written)
        assertEquals(listOf(saved), memory.loadAll())
    }

    // spec/app/maps/index.md, "Every saved place is saved once and has a name"
    @Test
    fun providerIdsAreScopedAndNeverReplaceOtherProvidersOrDeviceSlots() {
        val db = InMemorySavedPlacesPersistence()
        val stored = SavedPlaceEntry("slot-home", "Stored", SavedPlaceSlot.HOME, origin, "osm", "different")
        db.upsert(stored)
        val remote = HybridMapsRemoteService(Probe { null }, Fallback())
        val store = MapsStore(remote, db)
        for (provider in listOf("osm", "regional")) {
            val cafe = MapPlace("slot-home", "Cafe", point = target, providerId = provider)
            store.selectPlace(cafe)
            assertFalse(store.isSelectedPlaceFavorite())
            val kept = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
            assertEquals("slot-home", kept.providerPlaceId)
            assertTrue(kept.id != stored.id)
            assertEquals(kept.id, store.saveSelectedPlace(SavedPlaceSlot.FAVORITE)?.id)
        }
        val restored = MapsStore(remote, db)
        assertEquals(stored, restored.uiState.value.homePlace)
        val favorites = restored.uiState.value.favoritePlaces
        assertEquals(2, favorites.size)
        restored.selectSavedPlace(favorites.first())
        assertTrue(restored.isSelectedPlaceFavorite())
        restored.deleteSavedPlace(favorites.first().id)
        assertFalse(restored.isSelectedPlaceFavorite())
        assertEquals("Place removed from saved.", restored.uiState.value.statusMessage)
        assertTrue(restored.saveSelectedPlace(SavedPlaceSlot.FAVORITE) != null)
        assertTrue(restored.isSelectedPlaceFavorite())
        assertEquals(3, db.loadAll().size)
    }

    // spec/app/maps/places.md, "Naming a place saves it, or renames it where it already is in the list"
    @Test
    fun aFullSavedListAllowsRemovalAndPreservesEveryOtherPlace() {
        val db = InMemorySavedPlacesPersistence()
        repeat(200) {
            db.upsert(SavedPlaceEntry("fav-$it", "Old $it", SavedPlaceSlot.FAVORITE, origin, "osm", "old-$it"))
        }
        val store = MapsStore(HybridMapsRemoteService(Probe { null }, Fallback()), db)
        store.dropPin(target)
        assertNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        assertEquals("Saved places are full. Remove one before adding another.", store.uiState.value.statusMessage)
        assertEquals(200, db.loadAll().size)
        store.deleteSavedPlace("fav-199")
        assertTrue(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE) != null)
        assertEquals(200, db.loadAll().size)
    }

    // spec/app/maps/places.md, "A saved place keeps its name, its coordinates and the provider's identity of it, and nothing else"
    @Test
    fun savingAndReopeningAResultKeepsItsIdentityWithoutProviderDetails() {
        val db = InMemorySavedPlacesPersistence()
        val remote = HybridMapsRemoteService(Probe { null }, Fallback())
        val store = MapsStore(remote, db)
        val place = MapPlace(
            id = "node-1", name = "Cafe", address = "1 Market Street", category = "Coffee",
            point = target, providerId = "osm", phone = "+12025550123",
            website = "https://example.org", openingHours = "08:00-16:00",
        )
        store.selectPlace(place)
        val saved = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.WORK))
        assertEquals(place, store.uiState.value.selectedPlace)
        val restored = MapsStore(remote, db)
        restored.selectSavedPlace(requireNotNull(restored.uiState.value.workPlace))
        val reopened = requireNotNull(restored.uiState.value.selectedPlace)
        assertEquals(saved.id, reopened.savedId)
        assertEquals(place.name, reopened.name)
        assertEquals(place.point, reopened.point)
        assertEquals(place.id, reopened.id)
        assertEquals(place.providerId, reopened.providerId)
        assertEquals("", reopened.address)
        assertEquals(SavedPlaceSlot.WORK.label, reopened.category)
        assertNull(reopened.phone)
        assertNull(reopened.website)
        assertNull(reopened.openingHours)
    }

    // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    @Test
    fun nameLimitProtectsBothDirectSavesAndRenamesWithoutTruncatingOrReplacing() {
        val db = InMemorySavedPlacesPersistence()
        val store = MapsStore(HybridMapsRemoteService(Probe { null }, Fallback()), db)
        val limit = "x".repeat(300)
        store.dropPin(target, limit + "y")
        val pin = requireNotNull(store.uiState.value.selectedPlace)
        assertNull(store.saveSelectedPlace(SavedPlaceSlot.HOME))
        assertTrue(db.loadAll().isEmpty())
        assertFalse(store.nameSelectedPlace(pin, limit + " "))
        assertFalse(store.nameSelectedPlace(pin, "\nGate"))
        assertTrue(store.nameSelectedPlace(pin, limit))
        val saved = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.HOME))
        assertEquals(limit, saved.name)
        store.selectSavedPlace(saved)
        val reopened = requireNotNull(store.uiState.value.selectedPlace)
        assertFalse(store.nameSelectedPlace(reopened, limit + "y"))
        assertEquals(listOf(saved), db.loadAll())
        assertEquals(limit, store.uiState.value.selectedPlace?.name)
    }

    // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    @Test
    fun namingTheShownPinIsTemporaryUntilSaveAndRenamingCannotTargetAnotherCard() {
        val db = InMemorySavedPlacesPersistence()
        val store = MapsStore(HybridMapsRemoteService(Probe { null }, Fallback()), db)
        store.dropPin(target)
        val pin = requireNotNull(store.uiState.value.selectedPlace)
        assertFalse(store.nameSelectedPlace(pin, " "))
        assertTrue(store.nameSelectedPlace(pin, "  Gate  "))
        assertEquals("Gate", store.uiState.value.selectedPlace?.name)
        assertTrue(db.loadAll().isEmpty())
        assertEquals("Name updated. Tap Save to keep this place.", store.uiState.value.statusMessage)
        store.setActiveSheet(MapsSheet.NONE)
        assertEquals(null, store.uiState.value.statusMessage)
        assertEquals(null, store.uiState.value.selectedPlace)
        store.dropPin(target)
        assertTrue(store.nameSelectedPlace(requireNotNull(store.uiState.value.selectedPlace), "Gate"))
        val saved = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        assertEquals("Gate", saved.name)
        store.selectSavedPlace(saved)
        val shown = requireNotNull(store.uiState.value.selectedPlace)
        assertTrue(store.nameSelectedPlace(shown, "West gate"))
        assertEquals("West gate", db.loadAll().single().name)
        assertEquals(saved.id, db.loadAll().single().id)
        assertEquals("Saved place renamed.", store.uiState.value.statusMessage)
        assertFalse(store.nameSelectedPlace(shown, "Old edit"))
        val fresh = requireNotNull(store.uiState.value.selectedPlace)
        store.setActiveSheet(MapsSheet.DIRECTIONS)
        assertFalse(store.nameSelectedPlace(fresh, "Wrong sheet"))
        store.selectPlace(MapPlace("different", "Cafe", point = origin, providerId = "osm"))
        assertFalse(store.nameSelectedPlace(fresh, "Wrong place"))
        assertFalse(store.nameSelectedPlace(requireNotNull(store.uiState.value.selectedPlace), "Unsaved"))
        assertEquals("West gate", db.loadAll().single().name)
    }

    @Test
    fun landmarkSearchKeepsTheRequestedAreaWithoutRestrictingOrdinaryPlaceSearches() = runTest {
        val ferryBuilding = GeoPoint(37.7955, -122.3937)
        val near = """{"name":"Market Cafe","lat":"37.7951","lon":"-122.3934"}"""
        val far = """{"name":"Coffee County","lat":"31.55","lon":"-82.85"}"""
        val urls = mutableListOf<String>()
        val gateway = object : MapsHttpGateway {
            override suspend fun getText(url: String): String {
                urls += url
                return if (urls.size == 1) "[$far,$near]" else "[$far]"
            }
        }
        val store = MapsStore(remoteService = HybridMapsRemoteService(Probe { null }, gateway))
        val local = store.submitSearch("coffee", searchCenter = ferryBuilding)
        assertEquals(listOf("Market Cafe"), local.map { it.name })
        assertEquals(local.single().point, store.uiState.value.cameraCenter)
        assertTrue(urls.single().contains("&bounded=1"))
        assertTrue(urls.single().contains("q=%5Bcafe%5D"))
        assertTrue(urls.single().contains("viewbox=-122.40370,37.80550,-122.38370,37.78550"))
        assertEquals("coffee", store.uiState.value.searchQuery)
        assertEquals("Blue Bottle Coffee", MapsSearchArea(ferryBuilding, "Blue Bottle Coffee").nominatimQuery)

        assertTrue(store.submitSearch("coffee", searchCenter = ferryBuilding).isEmpty())
        assertEquals(2, urls.size)
        assertTrue(store.uiState.value.searchResults.isEmpty())
        assertEquals(local.single().point, store.uiState.value.cameraCenter)

        val global = store.submitSearch("Coffee County")
        assertEquals("Coffee County", global.single().name)
        assertFalse(urls.last().contains("&bounded=1"))
    }

    @Test
    fun explicitSearchAcceptsNearbyResultsAcrossTheDateLine() = runTest {
        val urls = mutableListOf<String>()
        val gateway = object : MapsHttpGateway {
            override suspend fun getText(url: String): String {
                urls += url
                return """[{"name":"Across","lat":"1.0","lon":"-179.97"},
                    {"name":"Far","lat":"1.0","lon":"0.0"},
                    {"name":"Cafe","lat":"1.0","lon":"-179.999"}]"""
            }
        }
        val remote = HybridMapsRemoteService(Probe { null }, gateway)
        val store = MapsStore(remoteService = remote)
        val result = store.submitSearch("pier", searchCenter = GeoPoint(1.0, 179.95))
        assertEquals(listOf("Across", "Cafe"), result.map { it.name })
        assertFalse(urls.single().contains("viewbox="))
        val coffee = remote.searchAround(MapsSearchArea(GeoPoint(1.0, 179.999), "coffee"))
        assertEquals(listOf("Cafe"), coffee.places.map { it.name })
        assertEquals(2, urls.size)
        assertTrue(urls.last().endsWith("&q=coffee"))
    }

    @Test
    fun agentCategoryNeedsAFreshFixOrAnchorButManualAndNamedSearchStillWork() = runTest {
        var now = 100_000L
        val requested = mutableListOf<String>()
        val remote = HybridMapsRemoteService(Probe { request ->
            requested += request.path
            CloudProxyResponse(request.callId, 200, """{"places":[]}""")
        }, Fallback())
        val store = MapsStore(remoteService = remote, elapsedMs = { now })
        val errors = mutableListOf<String?>()
        suspend fun ask(query: String, payload: String? = null): Boolean {
            val open = VerifiedAgentOpen(
                uri = "alpha://maps/search?q=$query",
                claimId = "test",
                ticket = 1,
                nonce = null,
                payload = payload,
                replySink = AgentOpenReplySink { _, _, _, error -> errors += error },
            )
            return MapsAgentOpenHandler.apply(store, open)
        }
        assertFalse(ask("CoFfee"))
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(origin, 10f)
        assertEquals(origin, store.currentLocation())
        now += MAPS_MAX_FIX_AGE_MS + 1
        assertFalse(ask("coffee"))
        assertFalse(ask("coffee%20near%20me"))
        val nearby = """{"intent":"place-near"}"""
        assertFalse(ask("gallery", nearby))
        assertEquals(List(4) { "LocationUnavailable" }, errors)
        assertTrue(requested.isEmpty())
        assertTrue(ask("gallery&lat=36&lng=-122", nearby))
        assertTrue(ask("Coffee%20County"))
        assertTrue(ask("coffee&lat=36&lng=-122"))
        store.submitSearch("coffee")
        assertEquals(4, requested.size)
    }

    @Test
    fun onlyOutOfAreaCloudMatchesUseBoundedFallback() = runTest {
        val far = """{"name":"Coffee County","coordinate":{"latitude":31.55,"longitude":-82.85}}"""
        val local = """{"name":"Local cafe","coordinate":{"latitude":36.001,"longitude":-122.002}}"""
        var body = """{"places":[$far]}"""
        val urls = mutableListOf<String>()
        val gateway = object : MapsHttpGateway {
            override suspend fun getText(url: String): String {
                urls += url
                return """[{"name":"Nearby cafe","lat":"36.002","lon":"-122.003"}]"""
            }
        }
        val remote = HybridMapsRemoteService(Probe { CloudProxyResponse(it.callId, 200, body) }, gateway)
        val store = MapsStore(remoteService = remote)
        assertEquals("Nearby cafe", store.submitSearch("coffee", origin).single().name)
        assertTrue(urls.single().contains("&bounded=1"))
        assertEquals("Coffee County", store.submitSearch("Coffee County").single().name)
        body = """{"places":[$far,$local]}"""
        assertEquals("Local cafe", store.submitSearch("coffee", origin).single().name)
        body = """{"places":[]}"""
        assertTrue(store.submitSearch("coffee", origin).isEmpty())
        assertEquals(MapsDataSource.ALPHA_CLOUD, store.uiState.value.searchSource)
        assertEquals(1, urls.size)
        var current = true
        val retired = HybridMapsRemoteService(Probe {
            current = false
            CloudProxyResponse(it.callId, 200, """{"places":[$far]}""")
        }, gateway, isCurrent = { current })
        assertTrue(runCatching { retired.searchAround(MapsSearchArea(origin, "coffee")) }.exceptionOrNull() is CancellationException)
        assertEquals(1, urls.size)
    }

    @Test
    fun polarAnchorAndResultsKeepTheirGeographicLatitudeAcrossProviders() = runTest {
        val urls = mutableListOf<String>()
        val gateway = object : MapsHttpGateway {
            override suspend fun getText(url: String): String {
                urls += url
                return """[{"name":"Pier","lat":"89.9","lon":"3"}]"""
            }
        }
        var cloud = true
        val remote = HybridMapsRemoteService(Probe {
            if (cloud) CloudProxyResponse(it.callId, 200,
                """{"places":[{"name":"Pier","coordinate":{"latitude":89.9,"longitude":3}}]}""")
            else null
        }, gateway)
        val store = MapsStore(remoteService = remote)
        val intent = requireNotNull(MapsIntentParser.parseUri("geo:89.9,3?q=pier"))
        store.handleParsedIntent(intent)
        assertEquals(GeoPoint(89.9, 3.0), store.uiState.value.searchResults.single().point)
        assertTrue(urls.isEmpty())
        cloud = false
        store.handleParsedIntent(intent)
        assertEquals(GeoPoint(89.9, 3.0), store.uiState.value.searchResults.single().point)
        assertTrue(urls.single().contains("viewbox=2.75000,90.00000,3.25000,89.65000&bounded=1"))
    }

    @Test
    fun searchDropsInvalidProviderCoordinatesBeforeTheyCanWrapIntoTheArea() {
        val cloud = requireNotNull(MapsJsonCodec.parseCloudSearchResponse(
            """{"places":[
                {"name":"Wrapped","coordinate":{"latitude":36,"longitude":238}},
                {"name":"Clamped","coordinate":{"latitude":91,"longitude":-122}},
                {"name":"Local","coordinate":{"latitude":36,"longitude":-122}}
            ]}""",
        ))
        val osm = MapsJsonCodec.parseNominatimSearchResponse(
            """[{"name":"Wrapped","lat":"36","lon":"238"},
                {"name":"Clamped","lat":"-91","lon":"-122"},
                {"name":"Invalid","lat":"NaN","lon":"-122"},
                {"name":"Local","lat":"36","lon":"-122"}]""",
            near = null,
        )
        for (rows in listOf(cloud.places, osm)) {
            assertEquals(listOf("Local"), rows.map { it.name })
            assertEquals(origin, rows.single().point)
        }
    }

    // spec/app/maps/index.md, "The card shares the place or the arrival time, opens its website, or opens it in the phone's maps app"
    @Test
    fun googleSaveShareAndCopyStayOffAcrossMixedResultsAndStaleCardActions() = runTest {
        val coordinates = """{"latitude":36,"longitude":-122}"""
        val remote = HybridMapsRemoteService(Probe { request ->
            CloudProxyResponse(request.callId, 200, """{"places":[
                {"id":"g","providerId":"google","name":"Gallery","phone":"+12025550123","coordinate":$coordinates},
                {"id":"o","name":"Cafe","coordinate":$coordinates}
            ],"providerId":"osm"}""")
        }, Fallback())
        val saved = InMemorySavedPlacesPersistence()
        val store = MapsStore(remote, saved)
        val (google, open) = store.submitSearch("landmarks")
        assertEquals("osm", open.providerId)
        assertEquals("+12025550123", google.phone)
        assertTrue(store.uiState.value.googleMapMissing)
        store.selectPlace(open)
        assertFalse(store.uiState.value.googleMapMissing)
        assertTrue(store.uiState.value.mayExport(open))
        val cafe = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        store.selectPlace(google)
        assertTrue(store.uiState.value.googleMapMissing)
        assertFalse(store.uiState.value.mayExport(open))
        assertFalse(store.uiState.value.mayExport(google))
        assertFalse(store.isSelectedPlaceFavorite())
        for (slot in SavedPlaceSlot.entries) assertNull(store.saveSelectedPlace(slot))
        assertEquals(listOf(cafe), saved.loadAll())
        store.selectPlace(open)
        store.setActiveSheet(MapsSheet.SAVED_PLACES)
        assertFalse(store.uiState.value.mayExport(open))
        assertNull(store.saveSelectedPlace(SavedPlaceSlot.HOME))
        store.dropPin(origin)
        assertFalse(store.uiState.value.googleMapMissing)
        assertTrue(store.uiState.value.mayExport(store.uiState.value.selectedPlace))
        assertTrue(store.saveSelectedPlace(SavedPlaceSlot.HOME) != null)
    }

    private val signedDestination = """{"latitude":37.12345678,"longitude":-121.98765439}"""
    private val details = """{"providerId":"osm","attribution":"OpenStreetMap","place":{
        "id":"node-37","name":"Park","coordinate":$signedDestination,"providerId":"osm",
        "attribution":"OpenStreetMap","fetchedAt":12345}}"""

    private fun handoff(segment: String = "navigate", id: String = "node-37", extra: String = "") =
        VerifiedAgentOpen(
            "alpha://maps/$segment?lat=37.12345678&lng=-121.98765439&providerPlaceId=$id&name=Old", "claim", 1, "ticket",
            """{"providerPlaceId":"$id","lat":37.12345678,"lng":-121.98765439$extra}""",
        )

    // spec/app/maps/index.md, "Directions open from a place's card with a provider working, once its details are verified, and start from the phone when location is allowed"
    @Test
    fun signedDestinationIsReadByIdBeforeItsExactPointCanRequestDirections() = runTest {
        val calls = mutableListOf<CloudProxyRequest>()
        val from = """{"latitude":36,"longitude":-122}"""
        val to = """{"latitude":37.123457,"longitude":-121.987654}"""
        val fallback = Fallback()
        val store = MapsStore(HybridMapsRemoteService(Probe {
            calls += it
            val body = when (it.path) {
                MapsCloudContract.PATH_PLACES_DETAILS -> details
                MapsCloudContract.PATH_ROUTES -> """{"providerId":"osm","routes":[{"mode":"drive","from":$from,"to":$to,
                    "distanceMeters":123456,"durationSeconds":9000,"geometry":[$from,$to],
                    "steps":[{"instruction":"Continue","coordinate":$from,"distanceMeters":123456}]}]}"""
                else -> error("Unexpected request")
            }
            CloudProxyResponse(it.callId, 200, body)
        }, fallback), elapsedMs = { 1_000L })
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(origin, 8f)
        assertTrue(MapsAgentOpenHandler.apply(store, handoff()))
        assertEquals(listOf(MapsCloudContract.PATH_PLACES_DETAILS, MapsCloudContract.PATH_ROUTES), calls.map { it.path })
        assertEquals("""{"id":"node-37"}""", calls.first().bodyJson)
        assertTrue(store.uiState.value.activeRoute?.supportsGuidance == true)
        assertFalse(store.uiState.value.isNavigating)
        assertTrue(MapsAgentOpenHandler.apply(store, handoff("place", extra = ""","provider":"eliza-cloud"""")))
        val place = requireNotNull(store.uiState.value.selectedPlace)
        assertEquals("Park", place.name)
        assertEquals("osm", place.providerId)
        assertEquals(GeoPoint(37.12345678, -121.98765439), place.point)
        assertTrue(place.canRequestDirections)
        assertEquals(3, calls.size)
        assertEquals(3, calls.map {
            assertEquals("POST", it.method)
            java.util.UUID.fromString(org.json.JSONObject(it.headersJson).getString("Idempotency-Key"))
        }.distinct().size)
        assertEquals(0, fallback.calls)
    }

    // spec/app/maps/navigation.md, "Only the newest request's answer is taken, and a route has at least one turn"
    @Test
    fun unknownConflictingAndMismatchedDetailsNeverSendCoordinatesOrAskForAFix() = runTest {
        val fallback = Fallback()
        val requests = mutableListOf<String>()
        var response = details
        val store = MapsStore(HybridMapsRemoteService(Probe {
            requests += it.path
            CloudProxyResponse(it.callId, 200, response)
        }, fallback))
        for (body in listOf(
            "{}", """{"place":null}""", details.replace("osm", "google"), details.replace("osm", "other"),
            details.replaceFirst("osm", "osm-nominatim"), details.replace("OpenStreetMap", "Google Maps"),
            details.replace("node-37", "node-38"), details.replace("37.12345678", "37.12345679"),
            details.replaceFirst(""""id":""", """"provider":"google","id":"""),
            details.replaceFirst(""""id":""", """"providerPlaceId":"other","id":"""),
        )) {
            response = body
            assertFalse(MapsAgentOpenHandler.apply(store, handoff()))
            val card = requireNotNull(store.uiState.value.selectedPlace)
            assertFalse(card.canRequestDirections)
            assertFalse(card.canKeepOrShare)
        }
        response = details
        assertFalse(MapsAgentOpenHandler.apply(store, handoff(extra = ""","provider":"osm-nominatim"""")))
        assertTrue(requests.isNotEmpty() && requests.all { it == MapsCloudContract.PATH_PLACES_DETAILS })
        requests.clear()
        for (invalid in listOf(
            handoff(extra = ""","provider":"google""""), handoff(extra = ""","provider":"unknown""""),
            handoff(extra = ""","placeId":"wrong""""), handoff(extra = ""","provider":"osm","providerId":"google""""),
            handoff(id = "maps_00000000-0000-4000-8000-000000000001"), handoff(id = "not/valid"),
        )) assertFalse(MapsAgentOpenHandler.apply(store, invalid))
        assertTrue(requests.isEmpty())
        assertEquals(0, fallback.calls)
    }

    // spec/app/maps/index.md, "A place's details are read from its provider once it is on the card, and shown only while it still is"
    @Test
    fun aLateDetailCannotReplaceTheNextSelectionOrLeaveTheAccountVisit() = runTest {
        for (retire in listOf(false, true)) {
            val waiting = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val fallback = Fallback()
            val service = HybridMapsRemoteService(Probe {
                waiting.complete(Unit)
                release.await()
                CloudProxyResponse(it.callId, 200, details)
            }, fallback)
            val store = MapsStore(service)
            val reply = async { MapsAgentOpenHandler.apply(store, handoff()) }
            waiting.await()
            assertFalse(requireNotNull(store.uiState.value.selectedPlace).canRequestDirections)
            if (retire) {
                service.disconnect()
                store.forgetVisit()
                service.connect()
            } else store.dropPin(origin)
            release.complete(Unit)
            if (retire) {
                assertTrue(runCatching { reply.await() }.exceptionOrNull() is CancellationException)
                assertNull(store.uiState.value.selectedPlace)
            } else {
                assertFalse(reply.await())
                assertEquals(origin, store.uiState.value.selectedPlace?.point)
            }
            assertEquals(0, fallback.calls)
        }
    }

    // spec/app/maps/index.md, "The place on the card is saved under a name, renamed under another, or forgotten"
    @Test
    fun providerAliasesAndHandoffsDoNotTurnCloudContentIntoALocalPin() = runTest {
        val db = InMemorySavedPlacesPersistence()
        val cloudPlace = SavedPlaceEntry("cloud-1", "Cloud Place", SavedPlaceSlot.FAVORITE, origin, "eliza-cloud-google")
        db.upsert(cloudPlace)
        val store = MapsStore(HybridMapsRemoteService(Probe { null }, Fallback()), db)
        store.selectSavedPlace(cloudPlace)
        assertTrue(store.isSelectedPlaceFavorite())
        assertFalse(store.uiState.value.mayExport(store.uiState.value.selectedPlace))
        assertNull(store.saveSelectedPlace(SavedPlaceSlot.HOME))
        for (route in listOf("place", "navigate")) {
            for (provider in listOf(null, "google-places", "GOOGLE_MAPS", "eliza-cloud-google", "eliza-cloud")) {
                val intent = VerifiedAgentOpen(
                    "alpha://maps/$route?lat=36&lng=-122&providerPlaceId=remote", null, 1, null,
                    provider?.let { """{"provider":"$it"}""" },
                )
                assertEquals(route == "place", MapsAgentOpenHandler.apply(store, intent))
                val place = requireNotNull(store.uiState.value.selectedPlace)
                assertFalse(place.canRequestDirections)
                assertEquals("remote", place.id)
                assertFalse(place.canKeepOrShare)
                assertNull(store.saveSelectedPlace(SavedPlaceSlot.WORK))
            }
        }
        for ((reference, allowed) in listOf("36,-122" to true, "35,-120" to false)) {
            val intent = VerifiedAgentOpen(
                "alpha://maps/place?lat=36&lng=-122&providerPlaceId=coordinates:$reference", null, 1, null, null,
            )
            assertTrue(MapsAgentOpenHandler.apply(store, intent))
            assertEquals(allowed, requireNotNull(store.uiState.value.selectedPlace).canKeepOrShare)
        }
        assertEquals(listOf(cloudPlace), db.loadAll())
        store.deleteSavedPlace(cloudPlace.id)
        assertTrue(db.loadAll().isEmpty())
        store.handleParsedIntent(requireNotNull(MapsIntentParser.parseUri("google.navigation:q=36,-122")))
        assertTrue(requireNotNull(store.uiState.value.selectedPlace).canKeepOrShare)
    }

    // spec/app/maps/connection.md, "Google's content is drawn only on Google's own map, whose only credit is the Google Maps badge"
    @Test
    fun googleEnvelopeOrItemRequiresItsOwnRasterWhileAnOpenRouteRemainsDrawable() {
        for (field in listOf("\"providerId\":\"eliza-cloud-google\"", "\"attribution\":\"Google Maps\"")) {
            val data = """{"places":[{"providerId":"osm","name":"Park","coordinate":{"latitude":36,"longitude":-122}}],$field}"""
            val place = requireNotNull(MapsJsonCodec.parseCloudSearchResponse(data)).places.single()
            assertFalse(place.canKeepOrShare)
            assertTrue(MapsUiState(selectedPlace = place).googleMapMissing)
        }
        fun route(envelope: String, row: String) = requireNotNull(MapsJsonCodec.parseCloudRouteResponse(
            """{"providerId":"$envelope","routes":[{"providerId":"$row","mode":"walk","distanceMeters":12,"durationSeconds":2,"steps":[],
                "from":{"latitude":36,"longitude":-122},"to":{"latitude":37,"longitude":-121},
                "geometry":[{"latitude":36,"longitude":-122},{"latitude":37,"longitude":-121}]}]}""",
            origin, target, TravelMode.WALK,
        ))
        assertTrue(MapsUiState(activeRoute = route("google", "osm")).googleMapMissing)
        assertTrue(MapsUiState(activeRoute = route("osm", "google")).googleMapMissing)
        assertFalse(MapsUiState(activeRoute = route("osm", "osm")).googleMapMissing)
    }

    // spec/app/maps/navigation.md, "Only the newest request's answer is taken, and a route has at least one turn"
    @Test
    fun cloudRequiresTheRequestedModeAndEveryTurnIncludingItsOwnCoordinateAndDistance() {
        val step = """{"instruction":"Continue","coordinate":{"latitude":36,"longitude":-122},"distanceMeters":10}"""
        val json = """{"routes":[{"mode":"walk","distanceMeters":20,"durationSeconds":8,
            "from":{"latitude":36,"longitude":-122},"to":{"latitude":37,"longitude":-121},
            "geometry":[{"latitude":36,"longitude":-122},{"latitude":37,"longitude":-121}],"steps":[$step,$step]}]}"""
        fun parse(body: String) = MapsJsonCodec.parseCloudRouteResponse(body, origin, target, TravelMode.WALK)
        val route = requireNotNull(parse(json))
        assertEquals(2, route.steps.size)
        assertTrue(route.supportsGuidance)
        val mixed = requireNotNull(parse(json.replaceFirst(""""instruction":""", """"providerId":"google","instruction":""")))
        assertTrue(mixed.google)
        assertFalse(mixed.supportsGuidance)
        for (bad in listOf(
            json.replace("walk", "drive"),
            json.replace("from", "missingFrom"),
            json.replace("to", "missingTo"),
            json.replaceFirst(":36", ":37"),
            json.replaceFirst(":-122", ":-121"),
            json.replaceFirst(":37", ":36"),
            json.replaceFirst(":37", ":37.000001"),
            json.replaceFirst(":-121", ":-122"),
            json.replaceFirst(":36", ":\"36\""),
            json.replaceFirst(":-121", ":181"),
            json.replace(""""mode":"walk",""", ""),
            json.replace(":20", ":-1"),
            json.replace(":8", ":-1"),
            json.replace(":20", ":\"20\""),
            json.replace(""":37,"longitude":-121}]""", """:91,"longitude":-121}]"""),
            json.replaceFirst(step, "null"),
            json.replaceFirst("Continue", " "),
            json.replaceFirst("coordinate", "missing"),
            json.replaceFirst(step, step.replace("-122", "181")),
            json.replaceFirst(":10", ":-1"),
            json.replaceFirst(":10", ":null"),
            json.replaceFirst(step, step.replace("distanceMeters", "missing")),
        )) assertNull(bad, parse(bad))
    }

    @Test
    fun onlyTheEchoOfTheRoundedRequestCanStartGuidance() = runTest {
        val start = GeoPoint(36.01234567, -122.87654321)
        val end = GeoPoint(37.12345678, -121.98765439)
        val from = """{"latitude":36.012346,"longitude":-122.876543}"""
        val to = """{"latitude":37.123457,"longitude":-121.987654}"""
        var destination = """{"latitude":38.123457,"longitude":-121.987654}"""
        val fallback = Fallback()
        val requests = mutableListOf<String?>()
        val service = HybridMapsRemoteService(Probe {
            requests += it.bodyJson
            val reply = """{"routes":[{"mode":"drive","from":$from,"to":$destination,"distanceMeters":123456,
                "durationSeconds":9000,"geometry":[$from,$destination],
                "steps":[{"instruction":"Continue","coordinate":$from,"distanceMeters":123456}]}]}"""
            CloudProxyResponse(it.callId, 200, reply)
        }, fallback)
        val store = MapsStore(service, elapsedMs = { 1_000L })
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(start, 8f)
        store.dropPin(end)
        val estimate = requireNotNull(store.requestDirectionsToSelected())
        assertEquals(MapsDataSource.DIRECT_GEODESIC, estimate.source)
        assertFalse(store.startNavigation())
        assertEquals("""{"from":$from,"to":$to,"mode":"drive"}""", requests.single())
        destination = to
        assertEquals(MapsDataSource.ALPHA_CLOUD, store.requestDirectionsToSelected()?.source)
        assertTrue(store.startNavigation())
        assertEquals(1, fallback.calls)
    }

    @Test
    fun genericCloudRowsFromStorageRemainRemovableWithoutReusingTheirCoordinates() = runTest {
        val db = InMemorySavedPlacesPersistence()
        val genericCloud = SavedPlaceEntry("cloud-generic", "Cloud Place", SavedPlaceSlot.FAVORITE, origin, "eliza-cloud")
        assertFalse(genericCloud.canDrawMarker)
        assertFalse(genericCloud.copy(providerId = "ELIZA-CLOUD").canDrawMarker)
        assertFalse(genericCloud.copy(providerId = "eliza-cloud-google").canDrawMarker)
        assertTrue(genericCloud.copy(providerId = "osm").canDrawMarker)
        assertTrue(genericCloud.copy(providerId = "").canDrawMarker)
        db.upsert(genericCloud)
        var calls = 0
        val fallback = Fallback()
        val store = MapsStore(HybridMapsRemoteService(Probe { calls++; null }, fallback), db)
        store.selectSavedPlace(store.uiState.value.savedPlaces.single())
        val place = requireNotNull(store.uiState.value.selectedPlace)
        assertTrue(place.unverifiedReference)
        assertFalse(store.uiState.value.mayExport(place))
        assertFalse(store.uiState.value.mayName(place))
        assertNull(store.requestDirectionsToSelected(explicitOrigin = target))
        assertEquals(0, calls)
        assertEquals(0, fallback.calls)
        store.deleteSavedPlace(genericCloud.id)
        assertTrue(db.loadAll().isEmpty())
    }

    @Test
    fun malformedCloudCanFallBackOnlyToCompleteMatchingOsrmDirections() = runTest {
        val step = """{"mode":"walking","distance":7,"maneuver":{"type":"depart","location":[-122,36]}}"""
        val json = """{"code":"Ok","routes":[{"legs":[{"steps":[$step,$step]}],
            "geometry":{"type":"LineString","coordinates":[[-122,36],[-121,37]]},"distance":14,"duration":6}]}"""
        var body = json
        var calls = 0
        val http = object : MapsHttpGateway {
            override suspend fun getText(url: String) = body.also { calls++ }
        }
        val service = HybridMapsRemoteService(Probe { CloudProxyResponse(it.callId, 200, """{"routes":[{}]}""") }, http)
        val route = requireNotNull(service.fetchRoute(origin, target, TravelMode.WALK))
        assertEquals(MapsDataSource.OPENSTREETMAP, route.source)
        assertEquals(14.0, route.distanceMeters, 0.0)
        assertEquals(2, route.steps.size)
        assertTrue(route.supportsGuidance)
        assertEquals(1, calls)
        assertNull(service.fetchRoute(GeoPoint(91.0, 0.0), target, TravelMode.WALK))
        assertFalse(requireNotNull(service.fetchRoute(origin, target, TravelMode.TRANSIT)).supportsGuidance)
        assertEquals(1, calls)
        for (bad in listOf(
            json.replace("Ok", "NoRoute"),
            json.replace(""""distance":14,""", ""),
            json.replace(":6", ":-1"),
            json.replace("[-121,37]", "[-181,37]"),
            json.replaceFirst("walking", "driving"),
            json.replaceFirst("walking", "unknown"),
            json.replaceFirst("walking", "w"),
            json.replaceFirst("location", "missing"),
            json.replaceFirst("[-122,36]", "[-122,91]"),
            json.replaceFirst(step, "null"),
            json.replaceFirst(":7", ":-1"),
            json.replaceFirst(":7", ":null"),
            json.replaceFirst("maneuver", "missing"),
        )) {
            body = bad
            val fallback = requireNotNull(service.fetchRoute(origin, target, TravelMode.WALK))
            assertEquals(bad, MapsDataSource.DIRECT_GEODESIC, fallback.source)
            assertFalse(fallback.supportsGuidance)
        }
    }

    // spec/app/maps/index.md, "Only the newest search's answer is shown: results, none, or a failure"
    @Test
    fun mismatchedCloudCallCannotSupplySearchResults() = runTest {
        val fallback = Fallback()
        val response = """{"providerId":"alpha-cloud","places":[
            {"id":"p","name":"Other","coordinate":{"latitude":36.0,"longitude":-122.0}}
        ]}"""
        val service = HybridMapsRemoteService(Probe { CloudProxyResponse("other", 200, response) }, fallback)
        assertTrue(runCatching { service.searchPlaces("pier", origin) }.exceptionOrNull() is IOException)
        assertEquals(1, fallback.calls)

        var answer: String? = null
        val store = MapsStore(HybridMapsRemoteService(Probe { null }, object : MapsHttpGateway {
            override suspend fun getText(url: String) = answer
        }))
        val errors = mutableListOf<String?>()
        suspend fun ask(path: String) = MapsAgentOpenHandler.apply(store, VerifiedAgentOpen(
            "alpha://maps/$path", "claim", 1, null, null, AgentOpenReplySink { _, _, _, error -> errors += error },
        ))
        assertFalse(ask("search?q=Harbour"))
        assertEquals("Search failed. Check your connection.", store.uiState.value.statusMessage)
        assertFalse(ask("directions?q=Harbour"))
        answer = "[]"
        assertTrue(ask("search?q=Harbour"))
        assertEquals("No places found for \"Harbour\".", store.uiState.value.statusMessage)
        assertFalse(ask("directions?q=Harbour"))
        assertEquals(listOf("Unavailable", "Unavailable", null, "NotFound"), errors)
    }

    @Test
    fun cancellationDoesNotSendCoordinatesToAnotherProvider() = runTest {
        val fallback = Fallback()
        val service = HybridMapsRemoteService(Probe { throw CancellationException("stopped") }, fallback)
        assertTrue(runCatching { service.searchPlaces("pier", origin) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { service.fetchRoute(origin, target, TravelMode.DRIVE) }.exceptionOrNull() is CancellationException)
        assertEquals(0, fallback.calls)
    }

    // spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute"
    @Test
    fun cloudWaitsUseTheNamedEndRoundUpAndRejectUnrelatedErrors() {
        fun wait(status: Int, body: String = "", header: String? = null) =
            CloudProxyResponse("test", status, body, retryAfter = header).cloudWait(now = 1_000L, elapsed = 200L)
        val minute = MapsCloudWait(60_200L, "Limit reached · retry in 1m")
        assertEquals(minute, wait(429))
        assertEquals(minute, wait(429, "{", "broken"))
        assertEquals(minute, wait(429, header = "86401"))
        assertEquals(86_400_200L, wait(429, header = "86400")?.untilElapsedMs)
        assertEquals(MapsCloudWait(120_200L, "Limit reached · retry in 2m"),
            wait(429, header = "Thu, 01 Jan 1970 00:02:01 GMT"))
        assertEquals(MapsCloudWait(61_200L, "Limit reached · retry in 2m"),
            wait(429, """{"error":"rate_limited","retryAt":61001}""", "180"))
        assertEquals(MapsCloudWait(86_401_200L, "Maps limit reached · resets in 2d"),
            wait(402, """{"error":"allowance_exhausted","resetsAt":86401001}"""))
        assertEquals(34_560_000_200L, wait(402, """{"error":"allowance_exhausted","resetsAt":34560001000}""")?.untilElapsedMs)
        assertEquals(60_200L, wait(402, """{"error":"allowance_exhausted","resetsAt":34560001001}""")?.untilElapsedMs)
        assertEquals(MapsCloudWait(60_200L, "Limit reached · retry later"), wait(503, header = "3"))
        assertNull(wait(503))
        assertNull(wait(502, header = "3"))
        assertNull(wait(402, """{"error":"insufficient_credits"}""", "30"))
        assertNull(wait(200, header = "120"))
    }

    @Test
    fun aWaitBlocksCloudAndFallbackUntilElapsedTimeOrAnotherAccount() = runTest {
        val fallback = Fallback()
        var elapsed = 0L
        var calls = 0
        val service = HybridMapsRemoteService(Probe {
            calls++
            CloudProxyResponse(it.callId, 429, "", retryAfter = "120")
        }, fallback, nowMs = { 1_000L }, elapsedMs = { elapsed })
        val store = MapsStore(service)
        assertTrue(store.submitSearch("private").isEmpty())
        assertFalse(store.uiState.value.isSearching)
        assertNull(store.uiState.value.statusMessage)
        assertEquals("Limit reached · retry in 2m", service.cloudWait.value?.notice)
        service.disconnect()
        service.connect()
        elapsed = 119_999L
        assertTrue(store.submitSearch("again").isEmpty())
        assertTrue(runCatching { service.readPlace("osm:place") }.exceptionOrNull() is MapsCloudWaiting)
        assertTrue(runCatching { service.fetchRoute(origin, target, TravelMode.WALK) }.exceptionOrNull() is MapsCloudWaiting)
        assertEquals(1, calls)
        elapsed++
        store.submitSearch("after")
        assertEquals(2, calls)
        service.forgetAccount()
        assertNull(service.cloudWait.value)
        store.submitSearch("new owner")
        assertEquals(3, calls)
        assertEquals(0, fallback.calls)
    }

    @Test
    fun laterCloudRepliesCanOnlyExtendTheCurrentOwnersWait() = runTest {
        for (seconds in listOf("3", "300", "retired")) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val service = HybridMapsRemoteService(Probe {
                if (it.path == MapsCloudContract.PATH_PLACES_DETAILS) {
                    started.complete(Unit)
                    release.await()
                    CloudProxyResponse(it.callId, 429, "", retryAfter = seconds)
                } else CloudProxyResponse(it.callId, 429, "", retryAfter = "120")
            }, Fallback(), nowMs = { 1_000L }, elapsedMs = { 0L })
            val late = async { runCatching { service.readPlace("osm:place") }.exceptionOrNull() }
            started.await()
            MapsStore(service).submitSearch("coffee")
            if (seconds == "retired") service.forgetAccount()
            release.complete(Unit)
            if (seconds == "retired") {
                assertTrue(late.await() is CancellationException)
                assertNull(service.cloudWait.value)
            } else {
                assertTrue(late.await() is MapsCloudWaiting)
                assertEquals(if (seconds == "3") 120_000L else 300_000L, service.cloudWait.value?.untilElapsedMs)
            }
        }
    }

    @Test
    fun disconnectAndRebindRetirePendingSearchBeforeFallback() = runTest {
        val fallback = Fallback()
        val waiting = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val service = HybridMapsRemoteService(Probe {
            waiting.complete(Unit)
            finish.await()
            null
        }, fallback)
        val result = async { service.searchPlaces("pier", origin) }
        waiting.await()
        service.disconnect()
        service.connect()
        finish.complete(Unit)
        assertTrue(runCatching { result.await() }.exceptionOrNull() is CancellationException)
        assertEquals(0, fallback.calls)
        assertTrue(runCatching { service.searchPlaces("pier", origin) }.exceptionOrNull() is IOException)
        assertEquals(1, fallback.calls)
    }

    @Test
    fun ownerInvalidationStopsDispatchAndPreventsTheOldQueryFromEscapingThroughFallback() = runTest {
        val fallback = Fallback()
        var current = false
        var calls = 0
        val service = HybridMapsRemoteService(Probe {
            calls++
            current = false
            null
        }, fallback, isCurrent = { current })
        assertTrue(runCatching { service.fetchRoute(origin, target, TravelMode.WALK) }.exceptionOrNull() is CancellationException)
        assertEquals(0, calls)
        current = true
        assertTrue(runCatching { service.searchPlaces("pier", origin) }.exceptionOrNull() is CancellationException)
        assertEquals(1, calls)
        assertEquals(0, fallback.calls)
    }

    @Test
    fun retiringAVisitWhileFallbackIsInFlightCannotReturnItsRoute() = runTest {
        val sent = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<String?>()
        val fallback = object : MapsHttpGateway {
            override suspend fun getText(url: String): String? {
                sent.complete(Unit)
                return answer.await()
            }
        }
        val service = HybridMapsRemoteService(Probe { null }, fallback)
        val result = async { service.fetchRoute(origin, target, TravelMode.DRIVE) }
        sent.await()
        service.disconnect()
        service.connect()
        answer.complete(null)
        assertTrue(runCatching { result.await() }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun providerRejectsUnknownOriginsAndRedirectsBeforeReadingBody() = runTest {
        val opened = mutableListOf<Reply>()
        val gateway = AndroidMapsHttpGateway { url -> Reply(url, code = 302).also(opened::add) }
        for (bad in listOf("http://router.project-osrm.org/", "https://example.org/",
            "https://user@nominatim.openstreetmap.org/", "https://router.project-osrm.org:9000/")) {
            assertNull(gateway.getText(bad))
        }
        assertTrue(opened.isEmpty())
        assertNull(gateway.getText(MapsJsonCodec.buildNominatimSearchUrl("pier", origin)))
        val connection = opened.single()
        assertFalse(connection.instanceFollowRedirects)
        assertFalse(connection.useCaches)
        assertFalse(connection.read)
        assertTrue(connection.closed)
    }

    @Test
    fun providerBoundsDeclaredAndStreamedBodiesWithoutReturningTruncatedData() = runTest {
        val url = MapsJsonCodec.buildOsrmRouteUrl(origin, target, TravelMode.DRIVE)
        val limit = MapsCloudContract.MAX_BYTES
        val declared = Reply(URL(url), length = limit + 1L)
        assertNull(AndroidMapsHttpGateway { declared }.getText(url))
        assertFalse(declared.read)
        assertTrue(declared.closed)
        val streamed = Reply(URL(url), data = ByteArray(limit + 1))
        assertNull(AndroidMapsHttpGateway { streamed }.getText(url))
        assertTrue(streamed.read)
        assertTrue(streamed.closed)
        val bounded = Reply(URL(url), length = limit.toLong(), data = ByteArray(limit))
        assertEquals(limit, AndroidMapsHttpGateway { bounded }.getText(url)?.length)
        assertTrue(bounded.closed)
    }

    private val tile = TileCacheKey(MapTileStyle.DARK, TileCoord(7, 60, 51))

    @Test
    fun rasterTilesRejectUnexpectedFormatsDimensionsAndRedirects() = runTest {
        assertEquals(1, TileDownload.sampleSize("image/png", 256, 256))
        assertEquals(2, TileDownload.sampleSize("image/png", 512, 512))
        assertNull(TileDownload.sampleSize("image/jpeg", 256, 256))
        assertNull(TileDownload.sampleSize("image/png", 256, 512))
        assertNull(TileDownload.sampleSize("image/png", 32768, 32768))
        assertNull(TileDownload.sampleSize(null, -1, -1))
        val connection = Reply(URL(tile.style.buildPrimaryUrl(tile.coord)), code = 302)
        assertNull(TileDownload { connection }.fetch(tile, fallback = false))
        assertFalse(connection.instanceFollowRedirects)
        assertFalse(connection.read)
        assertTrue(connection.closed)
    }

    @Test
    fun tileSizeIsEnforcedBeforeAndDuringDownloadForBothProviders() = runTest {
        val limit = TileDownload.MAX_BYTES
        val url = URL(tile.style.buildPrimaryUrl(tile.coord))
        val declared = Reply(url, length = limit + 1L)
        assertNull(TileDownload { declared }.fetch(tile, fallback = false))
        assertFalse(declared.read)
        assertTrue(declared.closed)
        val streamed = Reply(url, data = ByteArray(limit + 1))
        assertNull(TileDownload { streamed }.fetch(tile, fallback = true))
        assertTrue(streamed.read)
        assertTrue(streamed.closed)
        val exact = Reply(url, length = limit.toLong(), data = ByteArray(limit))
        assertEquals(limit, TileDownload { exact }.fetch(tile, fallback = false)?.size)
        assertTrue(exact.closed)
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun onlyVisibleTilesRetryAndThemeChangesDoNotDuplicateWork() = runTest {
        var attempts = 0
        val output = mutableListOf<TileCoord>()
        val requests = VisibleTileRequests(this, { if (++attempts == 1) null else "tile" }) { coord, _ -> output += coord }
        val dark = mapOf(tile.coord to tile)
        requests.show(dark)
        testScheduler.runCurrent()
        assertEquals(0, attempts)
        requests.start()
        requests.show(dark)
        testScheduler.runCurrent()
        requests.show(mapOf(tile.coord to tile.copy(style = MapTileStyle.LIGHT)))
        testScheduler.advanceTimeBy(9_999)
        assertEquals(1, attempts)
        assertTrue(output.isEmpty())
        testScheduler.advanceUntilIdle()
        assertEquals(2, attempts)
        assertEquals(listOf(tile.coord), output)
    }

    @Test
    fun scrollingOrStoppingRetiresPendingRequestsWithoutLatePublicationOrRetries() = runTest {
        var attempts = 0
        var cancelled = 0
        val requests = VisibleTileRequests<String>(this, {
            attempts++
            try {
                awaitCancellation()
            } finally {
                cancelled++
            }
        }) { _, _ -> throw AssertionError("retired tile") }
        val missing = mapOf(tile.coord to tile)
        requests.start()
        requests.show(missing)
        testScheduler.runCurrent()
        requests.show(emptyMap())
        requests.show(missing)
        testScheduler.runCurrent()
        requests.stop()
        requests.show(missing)
        testScheduler.advanceUntilIdle()
        assertEquals(2, attempts)
        assertEquals(2, cancelled)
    }

    @Test
    fun failedTilesHaveOnlyOneAutomaticRetryAndNoRetryAfterStop() = runTest {
        var attempts = 0
        val requests = VisibleTileRequests<String>(this, {
            attempts++
            null
        }) { _, _ -> throw AssertionError("missing tile") }
        requests.start()
        val missing = mapOf(tile.coord to tile)
        requests.show(missing)
        testScheduler.advanceUntilIdle()
        assertEquals(2, attempts)
        requests.show(missing)
        testScheduler.runCurrent()
        requests.stop()
        testScheduler.advanceUntilIdle()
        assertEquals(3, attempts)
    }

    // spec/app/maps/connection.md, "Google's content is drawn only on Google's own map, whose only credit is the Google Maps badge"
    @Test
    fun googleRasterCapabilitiesEnableVerifiedGoogleDirectionsAndKeepSaveShareOff() = runTest {
        val capsJson = """{"available":true,"providerId":"eliza-cloud-google","attribution":"Google Maps",
            "sources":{"data":"Google Maps","search":"Google Places API","routing":"Google Routes API"},
            "disclosure":{"recipients":[{"role":"gateway","name":"Cloud maps","operator":"Alpha Cloud"},
                {"role":"search","name":"Google Places API","operator":"Google"}]},
            "capabilities":{"map":true,"search":true,"placeDetails":true,"modes":["drive","walk","bicycle","transit"]},
            "tiles":{"urlTemplate":"/api/v1/maps/tiles/{z}/{x}/{y}","tileSize":256,"minZoom":0,"maxZoom":22,"attribution":"Map data © Google"}}"""
        val noTilesCaps = """{"available":true,"providerId":"eliza-cloud-google","attribution":"Google Maps",
            "capabilities":{"map":false,"search":true,"modes":["drive"]}}"""
        // Empty modes is an unoffered deployment (spec/app/maps/connection.md:130-147).
        assertNull(
            MapsJsonCodec.parseCloudCapabilities(
                """{"available":true,"providerId":"eliza-cloud-google","attribution":"Google Maps","capabilities":{"map":true,"search":true,"modes":[]},"tiles":{"urlTemplate":"/api/v1/maps/tiles/{z}/{x}/{y}","tileSize":256,"minZoom":0,"maxZoom":22}}""",
            ),
        )
        // Invalid minZoom > maxZoom or unexpected urlTemplate refuses Cloud raster tiles.
        assertFalse(
            requireNotNull(
                MapsJsonCodec.parseCloudCapabilities(
                    """{"available":true,"providerId":"eliza-cloud-google","attribution":"Google Maps","capabilities":{"map":true,"search":true,"modes":["drive"]},"tiles":{"urlTemplate":"/api/v1/maps/tiles/{z}/{x}/{y}","tileSize":256,"minZoom":16,"maxZoom":10}}""",
                ),
            ).drawsGoogleMap,
        )
        assertFalse(
            requireNotNull(
                MapsJsonCodec.parseCloudCapabilities(
                    """{"available":true,"providerId":"eliza-cloud-google","attribution":"Google Maps","capabilities":{"map":true,"search":true,"modes":["drive"]},"tiles":{"urlTemplate":"https://evil.example/{z}/{x}/{y}","tileSize":256,"minZoom":0,"maxZoom":22}}""",
                ),
            ).drawsGoogleMap,
        )
        // visibleTiles clamps tile zoom to provider minTileZoom..maxTileZoom.
        assertTrue(MapsProjection.visibleTiles(origin, 19.0, 400f, 400f, minTileZoom = 2, maxTileZoom = 16).all { it.coord.z == 16 })
        assertTrue(MapsProjection.visibleTiles(origin, 2.0, 400f, 400f, minTileZoom = 4, maxTileZoom = 16).all { it.coord.z == 4 })
        val surface = requireNotNull(MapsJsonCodec.parseCloudCapabilities(capsJson))
        assertTrue(surface.drawsGoogleMap)
        assertEquals("eliza-cloud-google", surface.providerId)
        assertEquals(setOf(TravelMode.DRIVE, TravelMode.WALK, TravelMode.BICYCLE, TravelMode.TRANSIT), surface.modes)
        assertEquals(listOf("Cloud maps · Alpha Cloud", "Google Places API · Google"), surface.disclosureLines)
        val untiledSurface = requireNotNull(MapsJsonCodec.parseCloudCapabilities(noTilesCaps))
        assertFalse(untiledSurface.drawsGoogleMap)
        assertTrue(MapsUiState(cloudSurface = untiledSurface).googleMapMissing)
        assertFalse(MapsUiState(cloudSurface = surface).googleMapMissing)

        val stanfordCoord = """{"latitude":37.4274745,"longitude":-122.169719}"""
        val from = """{"latitude":36.000000,"longitude":-122.000000}"""
        val to = """{"latitude":37.427475,"longitude":-122.169719}"""
        val googlePlaceDetails = """{"providerId":"eliza-cloud-google","attribution":"Google Maps","place":{
            "id":"ChIJ_xkgOm3kj4AR-1h3v2x2lE0","name":"Stanford University","address":"450 Jane Stanford Way",
            "coordinate":$stanfordCoord,"providerId":"eliza-cloud-google","attribution":"Google Maps"}}"""
        val googleRouteReply = """{"providerId":"eliza-cloud-google","attribution":"Google Maps","routes":[{
            "providerId":"eliza-cloud-google","attribution":"Google Maps","mode":"drive","from":$from,"to":$to,
            "distanceMeters":160000,"durationSeconds":5400,"geometry":[$from,$to],
            "steps":[{"instruction":"Head north on US-101","coordinate":$from,"distanceMeters":160000},
                {"instruction":"Arrive","coordinate":$to,"distanceMeters":0}]}]}"""
        val calls = mutableListOf<CloudProxyRequest>()
        val fallback = Fallback()
        val remote = HybridMapsRemoteService(Probe { request ->
            calls += request
            val body = when (request.path) {
                MapsCloudContract.PATH_CAPABILITIES -> capsJson
                MapsCloudContract.PATH_PLACES_DETAILS -> googlePlaceDetails
                MapsCloudContract.PATH_ROUTES -> googleRouteReply
                MapsCloudContract.PATH_TILES_VIEWPORT -> """{"providerId":"eliza-cloud-google","copyright":"Map data ©2026 Google"}"""
                else -> error("Unexpected path: ${request.path}")
            }
            CloudProxyResponse(request.callId, 200, body)
        }, fallback)
        val db = InMemorySavedPlacesPersistence()
        val store = MapsStore(remote, db, elapsedMs = { 1_000L })
        store.setCloudSurface(requireNotNull(remote.loadCapabilities()))
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(origin, 8f)

        // Works both with explicit provider=eliza-cloud-google and with omitted provider when Google raster map is active.
        for (extra in listOf(""","provider":"eliza-cloud-google"""", "")) {
            val navHandoff = VerifiedAgentOpen(
                "alpha://maps/navigate?lat=37.4274745&lng=-122.169719&providerPlaceId=ChIJ_xkgOm3kj4AR-1h3v2x2lE0&name=Stanford",
                "claim", 1, "nonce",
                """{"providerPlaceId":"ChIJ_xkgOm3kj4AR-1h3v2x2lE0","lat":37.4274745,"lng":-122.169719$extra}""",
            )
            assertTrue(MapsAgentOpenHandler.apply(store, navHandoff))
            val state = store.uiState.value
            assertFalse(state.googleMapMissing)
            assertTrue(state.hasGoogleRasterMap)
            val place = requireNotNull(state.selectedPlace)
            assertTrue(place.google)
            assertFalse(place.unverifiedReference)
            assertTrue(state.canRequestDirections(place))
            assertTrue(state.canDrawPlaceOnMap(place))
            assertFalse(place.canKeepOrShare)
            assertFalse(state.mayExport(place))
            assertNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
            assertTrue(db.loadAll().isEmpty())
            val route = requireNotNull(state.activeRoute)
            assertTrue(route.google)
            assertFalse(route.mixedProvider)
            assertTrue(state.supportsGuidance(route))
            assertTrue(store.startNavigation())
            assertTrue(store.uiState.value.isNavigating)
            // spec/app/maps/navigation.md, "Each fix of this journey moves guidance on: past a turn, off the route, or arrived"
            assertFalse(store.onUserLocationUpdated(origin, 8f))
            assertEquals(1 to null, store.uiState.value.run { activeStepIndex to statusMessage })
            assertTrue(store.onUserLocationUpdated(GeoPoint(38.0, -120.0), 8f))
            assertFalse(store.onUserLocationUpdated(place.point, 8f))
            assertEquals(false to "Arrived at ${place.name}.", store.uiState.value.run { isNavigating to statusMessage })
            store.onUserLocationUpdated(origin, 8f)
        }

        // Viewport copyright only applies to the matching provider.
        val copyright = remote.fetchViewportCopyright(14, 37.5, 37.3, -122.1, -122.2, "eliza-cloud-google")
        assertEquals("Map data ©2026 Google", copyright)
        store.setViewportCopyright("other-provider", "Wrong")
        assertEquals("", store.uiState.value.viewportCopyright)
        store.setViewportCopyright("eliza-cloud-google", requireNotNull(copyright))
        assertEquals("Map data ©2026 Google", store.uiState.value.viewportCopyright)
        // Moving camera / failed fetch clears stale viewport copyright (spec/app/maps/credits.md:204-205, 224).
        store.clearViewportCopyright()
        assertEquals("", store.uiState.value.viewportCopyright)
        store.setViewportCopyright("eliza-cloud-google", requireNotNull(copyright))
        store.setViewportCopyright("eliza-cloud-google", null)
        assertEquals("", store.uiState.value.viewportCopyright)

        // Account switch forgets Google cloud surface & viewport copyright.
        store.forgetVisit()
        assertNull(store.uiState.value.cloudSurface)
        assertEquals("", store.uiState.value.viewportCopyright)
        assertEquals(0, fallback.calls)
    }

    // spec/app/maps/connection.md, "A tile is kept only in memory, only as long as Cloud's answer to it allows, and is forgotten with the account"
    @Test
    fun cloudTileMemoryCacheEnforcesMaxAgeCapLruEphemeralAndAccountClear() = runTest {
        assertEquals(0, MapsJsonCodec.parseCacheMaxAgeSeconds(null))
        assertEquals(0, MapsJsonCodec.parseCacheMaxAgeSeconds("no-store"))
        assertEquals(0, MapsJsonCodec.parseCacheMaxAgeSeconds("private, no-cache, max-age=300"))
        assertEquals(60, MapsJsonCodec.parseCacheMaxAgeSeconds("private, max-age=60"))
        assertEquals(86_400, MapsJsonCodec.parseCacheMaxAgeSeconds("public, max-age=999999"))
        assertEquals(1, TileDownload.cloudSampleSize("image/png", 256, 256))
        assertEquals(1, TileDownload.cloudSampleSize("image/jpeg", 256, 256))
        assertEquals(2, TileDownload.cloudSampleSize("image/webp", 512, 512))
        assertNull(TileDownload.cloudSampleSize("image/gif", 256, 256))

        var clockMs = 1_000L
        val cache = CloudTileMemoryCache<ByteArray>(maxBytes = 10, sizeOf = { it.size }, nowMs = { clockMs })
        val c1 = TileCoord(12, 1, 1)
        val c2 = TileCoord(12, 1, 2)
        val c3 = TileCoord(12, 1, 3)
        cache.put(c1, ByteArray(6), maxAgeSeconds = 60, takenAtMs = clockMs)
        cache.put(c2, ByteArray(6), maxAgeSeconds = 999_999, takenAtMs = clockMs)
        assertNull(cache.get(c1)) // LRU evicted to stay <= 10 bytes
        assertNotNull(cache.get(c2))
        clockMs += 86_400_000L // capped at 1 day
        assertNull(cache.get(c2))

        // maxAge=0 tiles are ephemeral to the visible viewport only and cleared on leave/account change.
        cache.put(c3, ByteArray(4), maxAgeSeconds = 0, takenAtMs = clockMs)
        assertNotNull(cache.get(c3))
        cache.retainVisible(setOf(c1))
        assertNull(cache.get(c3))
        cache.put(c3, ByteArray(4), maxAgeSeconds = 60, takenAtMs = clockMs)
        cache.clear()
        assertNull(cache.get(c3))
        assertEquals(0, cache.totalBytes())

        // Tile 429 affects that tile alone; 503 with short retry retries once; 402 allowance_exhausted holds Maps globally.
        var tileStatus = 200
        var tileBody = ""
        var tileBytes: ByteArray? = byteArrayOf(1, 2, 3)
        var tileAttempts = 0
        var viewportHeaders: String? = null
        val remote = HybridMapsRemoteService(Probe { req ->
            if (req.path == MapsCloudContract.PATH_TILES_VIEWPORT) {
                viewportHeaders = req.headersJson
                return@Probe CloudProxyResponse(
                    req.callId,
                    200,
                    """{"providerId":"eliza-cloud-google","copyright":"Map data ©2026 Google"}""",
                )
            }
            assertTrue(req.expectsBinary)
            assertEquals("/api/v1/maps/tiles/12/1/1", req.path)
            assertTrue(req.headersJson.contains("Idempotency-Key"))
            assertFalse(req.headersJson.contains("accept", ignoreCase = true))
            tileAttempts++
            if (tileStatus == 503 && tileAttempts == 2) {
                return@Probe CloudProxyResponse(req.callId, 200, "", bodyBytes = byteArrayOf(9, 8), contentType = "image/png", cacheControl = "private, max-age=60")
            }
            CloudProxyResponse(req.callId, tileStatus, tileBody, bodyBytes = tileBytes, contentType = "image/png", cacheControl = "private, max-age=120")
        }, Fallback(), nowMs = { 10_000L }, elapsedMs = { 5_000L })
        val copyright = remote.fetchViewportCopyright(12, 37.8, 37.7, -122.3, -122.5, "eliza-cloud-google")
        assertEquals("Map data ©2026 Google", copyright)
        assertFalse(viewportHeaders.orEmpty().contains("Idempotency-Key", ignoreCase = true))

        val ok = requireNotNull(remote.fetchCloudTile(c1))
        assertEquals(120, ok.maxAgeSeconds)
        assertEquals(3, ok.bytes.size)

        // 503 with short retryAt (<= 3000ms) retries once and succeeds without holding Maps globally.
        tileAttempts = 0
        tileStatus = 503
        tileBody = """{"error":"service_unavailable","retryAt":10100}"""
        tileBytes = null
        val retried = requireNotNull(remote.fetchCloudTile(c1))
        assertEquals(2, tileAttempts)
        assertEquals(2, retried.bytes.size)
        assertEquals(60, retried.maxAgeSeconds)
        assertNull(remote.cloudWait.value)

        // 503 with retryAt <= now (clock skew / transit lag) still retries once immediately (spec/app/maps/connection.md:408-410).
        tileAttempts = 0
        tileStatus = 503
        tileBody = """{"error":"service_unavailable","retryAt":9800}"""
        val skewed = requireNotNull(remote.fetchCloudTile(c1))
        assertEquals(2, tileAttempts)
        assertEquals(2, skewed.bytes.size)
        assertNull(remote.cloudWait.value)

        // 503 with retryAt > now + 3000ms does NOT retry.
        tileAttempts = 0
        tileStatus = 503
        tileBody = """{"error":"service_unavailable","retryAt":15000}"""
        assertNull(remote.fetchCloudTile(c1))
        assertEquals(1, tileAttempts)
        assertNull(remote.cloudWait.value)

        tileStatus = 429
        tileBody = """{"error":"rate_limited","retryAt":70000}"""
        tileBytes = null
        assertNull(remote.fetchCloudTile(c1))
        assertNull(remote.cloudWait.value) // 429 on tile does NOT hold Maps globally

        tileStatus = 402
        tileBody = """{"error":"allowance_exhausted","resetsAt":96400000}"""
        assertNull(remote.fetchCloudTile(c1))
        assertNotNull(remote.cloudWait.value) // 402 allowance_exhausted DOES hold Maps globally
    }

    private class Probe(private val reply: suspend (CloudProxyRequest) -> CloudProxyResponse?) : MapsCloudBrokerProbe {
        override val isConnected = true
        override var bindingIdentity: Any = Any()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override suspend fun request(request: CloudProxyRequest, timeoutMs: Long) = reply(request)
    }

    private class Fallback : MapsHttpGateway {
        var calls = 0
        override suspend fun getText(url: String): String? {
            calls++
            return null
        }
    }

    private class Reply(
        url: URL,
        private val code: Int = 200,
        private val length: Long = -1,
        private val data: ByteArray = byteArrayOf(),
    ) : HttpURLConnection(url) {
        var read = false
        var closed = false
        override fun getResponseCode() = code
        override fun getContentLengthLong() = length
        override fun getInputStream() = ByteArrayInputStream(data).also { read = true }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun disconnect() { closed = true }
    }
}

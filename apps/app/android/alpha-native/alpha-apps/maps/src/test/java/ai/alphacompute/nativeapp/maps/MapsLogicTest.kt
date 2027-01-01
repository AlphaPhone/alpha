package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.screen.containsScreenRow
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapsLogicTest {
    // spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
    // spec/app/maps/index.md, "Saved places open from the map or the search"
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun namingCoversTheMapAndRetiresEarlierActionsAndSavedRows() = runTest {
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?) = error("unexpected search")
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode) = error("unexpected route")
        }
        val store = MapsStore(remote)
        store.dropPin(GeoPoint(36.0, -122.0), "Gate")
        val entry = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        store.setActiveSheet(MapsSheet.NONE)
        val chips = store.uiState.value
        assertTrue(chips.offersSavedPlace(chips, entry))
        assertFalse(chips.offersSavedPlace(chips, entry.copy()))
        store.selectSavedPlace(entry)
        val state = store.uiState.value
        assertFalse(state.offersSavedPlace(chips, entry))
        val card = requireNotNull(state.selectedPlace)
        val visit = MapsVisits.Visit(null, "owner")
        val editor = MapsNameEdit(visit, card, state.savedEntry(card))
        assertTrue(editor.matches(visit, state))
        assertFalse(editor.matches(MapsVisits.Visit(null, "owner"), state))
        assertFalse(editor.matches(visit, state.copy(selectedPlace = card.copy())))
        assertFalse(editor.matches(visit, state.copy(savedPlaces = listOf(entry.copy(name = "Changed")))))

        val frames = MapsScreenFrames()
        val controls = mutableMapOf<MapsPlacement.Target, Any>(MapsPlacement.Button.CLOSE_PLACE to Any())
        val dismiss = MapsPlacement.Button.DISMISS_STATUS
        val dialog = MapsPlacement.Name.entries.associateWith { Any() }
        fun draw(edit: MapsNameEdit?, owner: MapsVisits.Visit = visit) = frames.capture(
            store.uiState.value, MapTileStyle.LIGHT, null, if (edit == null) controls else controls + dialog, owner, edit,
        )
        val assistant = Any()
        var redraw = true
        val actions = ScreenActions<Any, MapsScreenFrame> { before ->
            store.mapsScreenSurface(before, frames) { expected, matches ->
                if (redraw && expected.statusMessage == null) controls.remove(dismiss)
                val after = draw(if (redraw) frames.editor else before.editor)
                true.takeIf { after != null && after.state === expected && matches(after) }
            }
        }
        fun offer() = requireNotNull(actions.offer(assistant, draw(frames.editor)))
        suspend fun use(label: String, input: ScreenInput = ScreenInput.Press): Boolean? {
            val id = offer().targets.single { it.label == label }.id
            return actions.perform(assistant, draw(frames.editor), id, input)
        }
        val close = requireNotNull(actions.offer(assistant, draw(null))).targets.single().id
        assertNull(draw(editor))
        assertEquals(false, actions.perform(assistant, draw(editor), close, ScreenInput.Press))
        assertNull(actions.offer(assistant, draw(editor)))
        assertEquals(false, actions.perform(assistant, draw(null), close, ScreenInput.Press))
        controls[MapsPlacement.Button.RENAME] = Any()
        assertEquals(true, use("Rename"))
        val opened = requireNotNull(frames.editor)
        assertEquals(entry.name, opened.text)
        assertNull(draw(null))
        assertNull(draw(opened, MapsVisits.Visit(null, "owner")))
        assertNull(frames.capture(state, MapTileStyle.LIGHT, null, controls + (MapsPlacement.Name.FIELD to Any()), visit, opened))
        val naming = offer()
        assertEquals("maps-place-name", naming.layer)
        assertEquals(listOf("field" to "Place name", "button" to "Cancel"), naming.targets.map { it.role to it.label })
        val typed = requireNotNull(frames.updateName(opened, "My draft"))
        assertNull(draw(opened))
        assertEquals(false, actions.perform(assistant, draw(typed), naming.targets.first().id, ScreenInput.Fill("Old request")))
        assertEquals(false, actions.perform(assistant, draw(typed), naming.targets.last().id, ScreenInput.Press))
        for (invalid in listOf("  ", "East\ngate", "x".repeat(MAX_PLACE_NAME + 1))) {
            assertEquals(false, use("Place name", ScreenInput.Fill(invalid)))
        }
        assertTrue(frames.editor === typed)
        redraw = false
        assertNull(use("Place name", ScreenInput.Fill("North gate")))
        redraw = true
        assertEquals(true, use("Place name", ScreenInput.Fill("South gate")))
        assertEquals("South gate", frames.editor?.text)
        assertTrue(store.uiState.value === state)
        assertEquals(true, use("Cancel"))
        assertNull(frames.editor)
        assertEquals("maps-place-detail", offer().layer)
        assertEquals(entry, store.uiState.value.savedPlaces.single())
        assertTrue(store.uiState.value.selectedPlace === card)
        assertTrue(store.nameSelectedPlace(card, "West gate"))
        assertFalse(editor.matches(visit, store.uiState.value))
        store.setActiveSheet(MapsSheet.NONE)
        val after = store.uiState.value
        assertFalse(after.offersSavedPlace(chips, entry))
        assertTrue(after.offersSavedPlace(after, after.savedPlaces.single()))

        store.dropPin(GeoPoint(36.5, -122.5))
        assertTrue(store.nameSelectedPlace(requireNotNull(store.uiState.value.selectedPlace), "Private gate"))
        val renamed = store.uiState.value
        assertNotNull(renamed.statusMessage)
        assertTrue(offer().targets.none { it.label == "Dismiss" })
        controls[dismiss] = Any()
        val firstNotice = offer().targets.single { it.label == "Dismiss" }.id
        controls[dismiss] = Any()
        assertEquals(false, actions.perform(assistant, draw(null), firstNotice, ScreenInput.Press))
        assertEquals(true, use("Rename"))
        assertTrue(offer().targets.none { it.label == "Dismiss" })
        assertEquals(true, use("Cancel"))
        val fresh = offer()
        assertEquals(setOf("Close place detail", "Rename", "Dismiss"), fresh.targets.map { it.label }.toSet())
        val id = fresh.targets.single { it.label == "Dismiss" }.id
        assertEquals(true, actions.perform(assistant, draw(null), id, ScreenInput.Press))
        assertEquals(renamed.copy(statusMessage = null), store.uiState.value)
        assertTrue(store.uiState.value.selectedPlace === renamed.selectedPlace)
        assertEquals(false, actions.perform(assistant, draw(null), id, ScreenInput.Press))
        assertTrue(offer().targets.none { it.label == "Dismiss" })

        store.showStatusMessage("Private notice")
        controls[dismiss] = Any()
        val replaced = offer().targets.single { it.label == "Dismiss" }.id
        store.showStatusMessage("New notice")
        assertEquals(false, actions.perform(assistant, draw(null), replaced, ScreenInput.Press))
        redraw = false
        assertNull(use("Dismiss"))
        assertNull(store.uiState.value.statusMessage)
        store.awaitingLocation(TravelMode.WALK)
        assertTrue(offer().targets.none { it.label == "Dismiss" })
        assertTrue(store.previewOnFix)
        store.dismissStatusMessage()
        assertFalse(store.recenterOnUserLocation())
        assertTrue(offer().targets.none { it.label == "Dismiss" })
        assertTrue(store.uiState.value.isLocatingUser)
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun lateSearchRouteAndLocationCannotReplaceNewerRequestsOrReopenDismissedSheets() = runTest {
        val first = GeoPoint(37.0, -122.0)
        val second = GeoPoint(38.0, -123.0)
        val oldSearch = CompletableDeferred<Unit>()
        val oldRoute = CompletableDeferred<Unit>()
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                if (query == "old") oldSearch.await()
                val place = MapPlace(id = query, name = query, address = "", point = if (query == "old") first else second)
                return MapsSearchOutcome(listOf(place), MapsDataSource.ALPHA_CLOUD, "Alpha Cloud Maps")
            }
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan {
                if (to == first) oldRoute.await()
                return RoutePlan(
                    mode = mode, distanceMeters = 2000.0, durationSeconds = 100.0,
                    geometry = listOf(from, to), steps = emptyList(),
                    attribution = "Alpha Cloud Maps", source = MapsDataSource.ALPHA_CLOUD,
                )
            }
        }
        val store = MapsStore(remote)
        launch { assertTrue(store.submitSearch("old").isEmpty()) }
        runCurrent()
        store.clearSearch()
        store.submitSearch("new")
        oldSearch.complete(Unit)
        runCurrent()
        assertEquals("new", store.uiState.value.searchResults.single().id)
        assertEquals(second, store.uiState.value.cameraCenter)
        store.dropPin(first)
        launch { assertNull(store.requestDirectionsToSelected(explicitOrigin = second)) }
        runCurrent()
        store.dropPin(second)
        val fresh = store.requestDirectionsToSelected(explicitOrigin = first)
        oldRoute.complete(Unit)
        runCurrent()
        assertEquals(fresh, store.uiState.value.activeRoute)
        assertEquals(second, fresh?.geometry?.last())
        assertFalse(store.uiState.value.isLoadingRoute)
        val receipts = mutableListOf<String?>()
        val open = VerifiedAgentOpen(
            uri = "alpha://maps/navigate?lat=37&lng=-122", claimId = "pending", ticket = 2,
            nonce = "nav", payload = null,
            replySink = AgentOpenReplySink { _, _, body, _ -> receipts.add(body) },
        )
        assertTrue(MapsAgentOpenHandler.apply(store, open))
        assertTrue(receipts.single().orEmpty().contains("awaiting-location"))
        store.setActiveSheet(MapsSheet.NONE)
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(second, 5f)
        store.previewWithFix()
        assertEquals(1, receipts.size)
        assertFalse(store.uiState.value.isNavigating)
        assertNull(store.uiState.value.activeRoute)
        assertEquals(MapsSheet.NONE, store.uiState.value.activeSheet)
    }


    @Test
    fun searchTilesCoverAPlaceOpenedTwoLevelsCloser() {
        val point = GeoPoint(37.7955, -122.3937)
        val search = MapsProjection.visibleTiles(point, 13.5, 1080f, 1260f, 672.0).map { it.coord }.toSet()
        val detail = MapsProjection.visibleTiles(point, 15.0, 1080f, 1640f, 672.0)
        assertTrue(detail.isNotEmpty())
        for (tile in detail) {
            val parent = requireNotNull(tile.coord.ancestor(1))
            val preview = requireNotNull(tile.coord.ancestor(2))
            assertEquals(parent.ancestor(1), preview)
            assertTrue(preview in search)
        }
        assertNull(TileCoord(3, 2, 3).ancestor(2))
        assertNull(TileCoord(2, 1, 1).ancestor(1))
    }

    @Test
    fun placeSelectionAndLongPressShareTheUncoveredMapCenter() {
        val place = GeoPoint(37.7955, -122.3937)
        val height = 2424
        val width = 1080f
        val top = 236
        for (bottom in listOf(780, 1360, 1580)) {
            val viewport = (height - MapsProjection.coveredBottom(top, bottom)).toFloat()
            val (x, y) = MapsProjection.latLngToScreenOffset(place, place, 14.0, width, viewport)
            assertEquals((top + height - bottom) / 2f, y, 0.5f)
            val pin = MapsProjection.screenOffsetToLatLng(x, y, place, 14.0, width, viewport)
            assertEquals(place.latitude, pin.latitude, 0.000001)
            assertEquals(place.longitude, pin.longitude, 0.000001)
        }
        assertEquals(0, MapsProjection.coveredBottom(top, 0))
    }

    @Test
    fun webMercatorProjectionRoundTripsAndCalculatesVisibleTiles() {
        val sf = GeoPoint(37.7749, -122.4194)
        val px = MapsProjection.latLngToWorldPixel(sf, zoom = 14.0)
        val back = MapsProjection.worldPixelToLatLng(px.x, px.y, zoom = 14.0)
        assertEquals(sf.latitude, back.latitude, 0.0001)
        assertEquals(sf.longitude, back.longitude, 0.0001)

        val tiles = MapsProjection.visibleTiles(
            center = sf,
            zoom = 13.5,
            viewportWidthPx = 1080f,
            viewportHeightPx = 1920f,
        )
        assertTrue(tiles.isNotEmpty())
        assertTrue(tiles.all { it.coord.z == 13 && it.coord.x in 0 until 8192 && it.coord.y in 0 until 8192 })

        val darkUrl = MapTileStyle.DARK.buildPrimaryUrl(TileCoord(13, 1309, 3166))
        assertEquals("https://tile.openstreetmap.org/13/1309/3166.png", darkUrl)
        val lightUrl = MapTileStyle.LIGHT.buildPrimaryUrl(TileCoord(13, 1309, 3166))
        assertEquals("https://tile.openstreetmap.org/13/1309/3166.png", lightUrl)
        val fallbackUrl = MapTileStyle.DARK.buildFallbackUrl(TileCoord(13, 1309, 3166))
        assertEquals("https://tile.openstreetmap.de/13/1309/3166.png", fallbackUrl)
        assertTrue(MapTileStyle.DARK.applyDarkOledFilter)
        assertFalse(MapTileStyle.LIGHT.applyDarkOledFilter)
        assertEquals("AlphaMaps/1.0 (+https://alphacompute.ai)", AndroidMapsTileLoader.USER_AGENT)
        assertEquals("osm_13_1309_3166.png", TileCacheKey(MapTileStyle.DARK, TileCoord(13, 1309, 3166)).fileName())
    }

    @Test
    fun darkOledColorMatrixInvertsLuminanceWhilePreservingWaterHueAndTextLegibility() {
        val (landR, landG, landB) = MapTileColorFilter.applyRgb(MapTileColorFilter.DARK_OLED_MATRIX, 242f, 239f, 233f)
        assertTrue(landR < 30f && landG < 30f && landB < 36f)
        assertTrue(landB >= landR)

        val (textR, textG, textB) = MapTileColorFilter.applyRgb(MapTileColorFilter.DARK_OLED_MATRIX, 24f, 24f, 24f)
        assertTrue(textR > 200f && textG > 200f && textB > 210f)

        val (waterR, waterG, waterB) = MapTileColorFilter.applyRgb(MapTileColorFilter.DARK_OLED_MATRIX, 170f, 211f, 223f)
        assertTrue(waterB > waterR && waterB > waterG && waterB < 120f)

        val (parkR, parkG, parkB) = MapTileColorFilter.applyRgb(MapTileColorFilter.DARK_OLED_MATRIX, 200f, 250f, 204f)
        assertTrue(parkG > parkR && parkG > parkB && parkG < 60f)
    }

    @Test
    fun boundedLruCacheEvictsOldestEntriesAndRespectsMaxBytes() {
        val cache = BoundedByteLruCache(maxBytes = 10)
        val k1 = TileCacheKey(MapTileStyle.DARK, TileCoord(5, 1, 1))
        val k2 = TileCacheKey(MapTileStyle.DARK, TileCoord(5, 2, 1))
        val k3 = TileCacheKey(MapTileStyle.DARK, TileCoord(5, 3, 1))

        cache.put(k1, ByteArray(4) { 1 })
        cache.put(k2, ByteArray(4) { 2 })
        assertNotNull(cache.get(k1))
        cache.put(k3, ByteArray(4) { 3 })

        assertNotNull(cache.get(k1))
        assertNull(cache.get(k2))
        assertNotNull(cache.get(k3))
        assertEquals(8, cache.sizeBytes())
    }

    @Test
    fun geoAndGoogleNavigationIntentParserExtractsCoordsLabelsAndModes() {
        val geoLabeled = requireNotNull(MapsIntentParser.parseUri("geo:37.7749,-122.4194?z=15&q=37.7749,-122.4194(Ferry+Building)"))
        assertEquals(37.7749, geoLabeled.targetPoint!!.latitude, 0.0001)
        assertEquals("Ferry Building", geoLabeled.label)
        assertEquals(15.0, geoLabeled.zoom!!, 0.01)

        val geoQuery = requireNotNull(MapsIntentParser.parseUri("geo:0,0?q=coffee+shops"))
        assertEquals("coffee shops", geoQuery.query)
        assertNull(geoQuery.targetPoint)
        assertEquals("Seattle, WA", MapsIntentParser.parseUri("geo:?q=Seattle,+WA")?.query)
        assertEquals("Seattle, WA", MapsIntentParser.parseUri("google.navigation:q=Seattle,+WA")?.query)
        for (uri in listOf(
            "geo:bad,bad?q=coffee",
            "geo:37?q=coffee",
            "geo:91,0?q=coffee",
            "geo:0,0?q=37,181(Shop)",
            "google.navigation:q=91,10",
            "google.navigation:q=0,0.01&mode=unknown",
        )) {
            assertNull(uri, MapsIntentParser.parseUri(uri))
        }

        val navIntent = requireNotNull(MapsIntentParser.parseUri("google.navigation:q=43.7312,7.4211&mode=w"))
        assertTrue(navIntent.startNavigation)
        assertEquals(TravelMode.WALK, navIntent.travelMode)
        assertEquals(43.7312, navIntent.targetPoint!!.latitude, 0.0001)
    }

    @Test
    fun hybridRemoteServicePrefersAlphaCloudAndFallsBackToNominatimAndOsrm() = runTest {
        val cloudSearchJson = """
            {
              "providerId": "alpha-cloud",
              "attribution": "Alpha Cloud Maps",
              "places": [
                {
                  "id": "p-1",
                  "name": "Harbour Cafe",
                  "address": "6 Quai Antoine 1er, Monaco",
                  "coordinate": {"latitude": 43.7312, "longitude": 7.4211},
                  "categories": ["cafe"]
                }
              ]
            }
        """.trimIndent()
        val cloudRouteJson = """
            {
              "providerId": "alpha-cloud",
              "attribution": "Alpha Cloud Maps",
              "routes": [
                {
                  "mode": "drive",
                  "from": {"latitude": 43.7300, "longitude": 7.4200},
                  "to": {"latitude": 43.7312, "longitude": 7.4211},
                  "distanceMeters": 1900,
                  "durationSeconds": 240,
                  "geometry": [
                    {"latitude": 43.7300, "longitude": 7.4200},
                    {"latitude": 43.7312, "longitude": 7.4211}
                  ],
                  "steps": [
                    {"instruction": "Head north", "maneuver": "depart", "distanceMeters": 900, "coordinate": {"latitude": 43.7300, "longitude": 7.4200}},
                    {"instruction": "Arrive at Harbour Cafe", "maneuver": "arrive", "distanceMeters": 0, "coordinate": {"latitude": 43.7312, "longitude": 7.4211}}
                  ]
                }
              ]
            }
        """.trimIndent()

        var cloudOnline = true
        val recordedPaths = mutableListOf<String>()
        val probe = object : MapsCloudBrokerProbe {
            override val isConnected: Boolean
                get() = cloudOnline
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun request(request: CloudProxyRequest, timeoutMs: Long): CloudProxyResponse {
                recordedPaths += request.path
                return when (request.path) {
                    MapsCloudContract.PATH_PLACES_SEARCH -> CloudProxyResponse(request.callId, 200, cloudSearchJson)
                    MapsCloudContract.PATH_ROUTES -> CloudProxyResponse(request.callId, 200, cloudRouteJson)
                    else -> CloudProxyResponse(request.callId, 404, "")
                }
            }
        }

        val nominatimJson = """
            [
              {
                "place_id": "991",
                "name": "Blue Bottle",
                "display_name": "Blue Bottle, 66 Mint St, San Francisco",
                "lat": "37.7825",
                "lon": "-122.4077",
                "type": "cafe"
              }
            ]
        """.trimIndent()
        val osrmJson = """
            {
              "code": "Ok",
              "routes": [
                {
                  "distance": 1250.0,
                  "duration": 900.0,
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[-122.4194, 37.7749], [-122.4077, 37.7825]]
                  },
                  "legs": [
                    {
                      "steps": [
                        {"name": "Market St", "mode": "walking", "distance": 1250.0, "maneuver": {"type": "depart", "modifier": "right", "location": [-122.4194, 37.7749]}},
                        {"name": "Mint St", "mode": "walking", "distance": 0.0, "maneuver": {"type": "arrive", "location": [-122.4077, 37.7825]}}
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val searches = mutableListOf<String>()
        var places = nominatimJson
        val httpGateway = object : MapsHttpGateway {
            override suspend fun getText(url: String): String? = when {
                url.contains("nominatim.openstreetmap.org") -> places.also { searches += url }
                url.contains("router.project-osrm.org") -> osrmJson
                else -> null
            }
        }

        val service = HybridMapsRemoteService(cloudProbe = probe, httpGateway = httpGateway)
        val cloudPlaces = service.searchPlaces("Harbour", GeoPoint(43.73, 7.42))
        assertEquals(MapsDataSource.ALPHA_CLOUD, cloudPlaces.source)
        assertEquals("Harbour Cafe", cloudPlaces.places.single().name)

        val cloudRoute = requireNotNull(service.fetchRoute(GeoPoint(43.7300, 7.4200), GeoPoint(43.7312, 7.4211), TravelMode.DRIVE))
        assertEquals(MapsDataSource.ALPHA_CLOUD, cloudRoute.source)
        assertEquals(2, cloudRoute.steps.size)
        assertEquals(listOf(MapsCloudContract.PATH_PLACES_SEARCH, MapsCloudContract.PATH_ROUTES), recordedPaths)

        cloudOnline = false
        val osmPlaces = service.searchPlaces("Blue Bottle", GeoPoint(37.7749, -122.4194))
        assertEquals(MapsDataSource.OPENSTREETMAP, osmPlaces.source)
        assertEquals("Blue Bottle", osmPlaces.places.single().name)
        assertEquals(1, searches.size)

        places = """[
            {"name":"Away","lat":"37","lon":"-122"},
            {"name":"Invalid","lat":"91","lon":"0"},
            {"name":"Across","lat":"0","lon":"-179.95"},
            {"name":"Here","lat":"0","lon":"179.9"}
        ]"""
        val across = service.searchPlaces("cafe", GeoPoint(0.0, 179.9))
        assertEquals(listOf("Across", "Here", "Away"), across.places.map { it.name })
        assertFalse(searches.last().contains("viewbox="))
        val global = service.searchPlaces("cafe", null)
        assertEquals(listOf("Away", "Across", "Here"), global.places.map { it.name })
        assertFalse(searches.last().contains("viewbox="))
        places = """[{"name":"Distant","lat":"48.86","lon":"2.29"}]"""
        assertEquals("Distant", service.searchPlaces("Distant", GeoPoint(89.9, 3.0)).places.single().name)
        assertTrue(searches.last().contains("viewbox=2.75000,90.00000,3.25000,89.65000"))
        places = "[]"
        assertTrue(service.searchPlaces("empty", GeoPoint(37.0, -122.0)).places.isEmpty())
        assertEquals(5, searches.size)
        assertTrue(searches.none { it.contains("bounded=1") })


        val osrmRoute = requireNotNull(service.fetchRoute(GeoPoint(37.7749, -122.4194), GeoPoint(37.7825, -122.4077), TravelMode.WALK))
        assertEquals(MapsDataSource.OPENSTREETMAP, osrmRoute.source)
        assertTrue(osrmRoute.supportsGuidance)
        assertEquals("Start on Market St", osrmRoute.steps.first().instruction)
    }

    @Test
    fun savedPlacesHomeWorkFavoritesPersistAndDirectionsNavigationWorks() = runTest {
        val db = InMemorySavedPlacesPersistence()
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                return MapsSearchOutcome(
                    places = listOf(
                        MapPlace(
                            id = "p-hq",
                            name = "Alpha HQ",
                            address = "500 Howard St, San Francisco",
                            point = GeoPoint(37.7880, -122.3965),
                            source = MapsDataSource.ALPHA_CLOUD,
                        ),
                    ),
                    source = MapsDataSource.ALPHA_CLOUD,
                    attribution = "Alpha Cloud Maps",
                )
            }

            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan {
                return RoutePlan(
                    mode = mode,
                    distanceMeters = 2400.0,
                    durationSeconds = 420.0,
                    geometry = listOf(from, to),
                    steps = listOf(
                        RouteStep("Head east on Howard St", "depart", 2400.0, from),
                        RouteStep("Arrive at Alpha HQ", "arrive", 0.0, to),
                    ),
                    attribution = "Alpha Cloud Maps",
                    source = MapsDataSource.ALPHA_CLOUD,
                )
            }
        }

        val store = MapsStore(remoteService = remote, persistence = db)
        assertTrue(store.uiState.value.savedPlaces.isEmpty())

        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(GeoPoint(37.7749, -122.4194), 8f)
        val found = store.submitSearch("Alpha HQ")
        assertEquals(1, found.size)
        store.selectPlace(found.single())
        val favorite = requireNotNull(store.saveSelectedPlace(SavedPlaceSlot.FAVORITE))
        assertTrue(store.isSelectedPlaceFavorite())
        store.deleteSavedPlace(favorite.id)
        assertFalse(store.isSelectedPlaceFavorite())
        assertTrue(db.loadAll().isEmpty())
        assertEquals("Place removed from saved.", store.uiState.value.statusMessage)
        store.saveSelectedPlace(SavedPlaceSlot.WORK)
        store.saveSelectedPlace(SavedPlaceSlot.FAVORITE)
        assertNotNull(store.uiState.value.workPlace)
        assertEquals(1, store.uiState.value.favoritePlaces.size)

        val route = requireNotNull(store.requestDirectionsToSelected(TravelMode.DRIVE))
        assertEquals(2400.0, route.distanceMeters, 0.01)
        store.startNavigation()
        assertTrue(store.uiState.value.isNavigating)
        assertEquals(0, store.uiState.value.activeStepIndex)
        store.advanceNavigationStep()
        assertEquals(1, store.uiState.value.activeStepIndex)
        store.advanceNavigationStep()
        assertFalse(store.uiState.value.isNavigating)

        val relaunched = MapsStore(remoteService = remote, persistence = db)
        assertEquals("Alpha HQ", relaunched.uiState.value.workPlace?.name)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    // spec/app/maps/index.md, "Saved places open from the map or the search"
    @Test
    fun screenActionsAndAgentOpenControlMapsCleanly() = runTest {
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                return MapsSearchOutcome(
                    places = (1..61).map { MapPlace("p-$it", "Golden Gate", "San Francisco", point = GeoPoint(37.8199, -122.4783)) },
                    source = MapsDataSource.OPENSTREETMAP,
                    attribution = "OSM",
                )
            }

            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan? = null
        }
        val saved = InMemorySavedPlacesPersistence()
        for (n in 1..61) saved.upsert(SavedPlaceEntry("saved-$n", "Private gate $n", SavedPlaceSlot.FAVORITE, GeoPoint(36.5, -122.5)))
        val store = MapsStore(remoteService = remote, persistence = saved)
        val assistant = Any()
        var visit = MapsVisits.Visit(null, "owner")
        val frames = MapsScreenFrames()
        val searchPills = SearchPillFrames<MapsUiState> { it.searchQuery }
        var drawnQuery = ""
        searchPills.foregroundChanged(true)
        searchPills.placed(MountedSearchPill {
            SearchPillDrawing(drawnQuery, clearVisible = drawnQuery.isNotEmpty(), emptyHintVisible = drawnQuery.isEmpty())
        }, true)
        var closeDetailMounted = true
        var resultPosition = 1
        val results = Rect(0f, 400f, 350f, 900f)
        val row = Rect(0f, 650f, 350f, 700f)
        var rowBottom = 700f
        val chipPositions = 38..61
        val top = Rect(0f, 0f, chipPositions.count() * 160f, 200f)
        val chips = Rect(0f, 100f, top.right, 150f)
        val lastChip = Rect(chips.right - 150f, chips.top, chips.right, chips.bottom)
        var chipOffset = 0f
        var sheetPosition = 61
        fun draw(): MapsScreenFrame? {
            val state = store.uiState.value
            fun MutableSet<MapsPlacement.Target>.savedRow(list: MapsPlacement.SavedList, position: Int, bounds: Rect, viewport: Rect) {
                val entry = state.savedPlaces.getOrNull(position - 1) ?: return
                if (list.shows(bounds, viewport, top, results, rowBottom)) add(MapsPlacement.Saved(list, position, entry.id))
            }
            val targets: Set<MapsPlacement.Target> = when (state.activeSheet) {
                MapsSheet.NONE -> buildSet {
                    for (position in chipPositions) {
                        val offset = chipOffset + (position - chipPositions.last) * 160f
                        savedRow(MapsPlacement.SavedList.CHIPS, position, lastChip.translate(offset, 0f), chips)
                    }
                }
                MapsSheet.SEARCH_RESULTS -> buildSet {
                    add(MapsPlacement.Button.CLOSE_RESULTS)
                    if (results.containsScreenRow(row, rowBottom)) add(MapsPlacement.Result(resultPosition, "p-$resultPosition"))
                }
                MapsSheet.PLACE_DETAIL -> if (closeDetailMounted) setOf(MapsPlacement.Button.CLOSE_PLACE) else emptySet()
                MapsSheet.DIRECTIONS -> setOf(MapsPlacement.Button.CLOSE_DIRECTIONS)
                MapsSheet.SAVED_PLACES -> buildSet {
                    add(MapsPlacement.Button.CLOSE_SAVED)
                    savedRow(MapsPlacement.SavedList.SHEET, sheetPosition, row, results)
                }
            }
            return frames.capture(state, MapTileStyle.LIGHT, searchPills.capture(state), targets.associateWith { it }, visit)
        }
        var frame = draw()
        val actions = ScreenActions<Any, MapsScreenFrame> { before ->
            store.mapsScreenSurface(before, frames) { expected, matches ->
                val after = draw()
                frame = after
                true.takeIf { after != null && after.state === expected && matches(after) }
            }
        }
        fun offer() = requireNotNull(actions.offer(assistant, frame))
        suspend fun press(label: String): Boolean? =
            actions.perform(assistant, frame, offer().targets.single { it.label == label }.id, ScreenInput.Press)

        val searchFieldId = offer().targets.single { it.label == MAPS_SEARCH_LABEL }.id
        val fill = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame, searchFieldId, ScreenInput.Fill("Golden Gate"))
        }
        assertFalse(fill.isCompleted)
        drawnQuery = "Golden Gate"
        frame = draw()
        assertEquals(true, fill.await())
        assertEquals("Golden Gate", store.uiState.value.searchQuery)
        assertTrue(offer().targets.none { it.label in setOf("Zoom in", "Zoom out", "Dark map", "Light map") })

        store.submitSearch()
        frame = draw()
        assertEquals("maps-results", offer().layer)
        assertFalse(offer().targets.any { "Golden Gate" in it.label || "37.8199" in it.label })
        val covered = offer().targets.single { it.label == "Open result in position 1" }
        rowBottom = 699f
        frame = draw()
        assertEquals(false, actions.perform(assistant, frame, covered.id, ScreenInput.Press))
        assertNull(store.uiState.value.selectedPlace)
        assertFalse(offer().targets.any { it.label == covered.label })
        rowBottom = 700f
        frame = draw()
        assertEquals(false, actions.perform(assistant, frame, covered.id, ScreenInput.Press))
        val oldResult = offer().targets.single { it.label == "Open result in position 1" }
        store.updateSearchQuery("Different")
        frame = draw()
        assertEquals(false, actions.perform(assistant, frame, oldResult.id, ScreenInput.Press))
        assertTrue(store.uiState.value.searchResults.isEmpty())
        store.submitSearch("Golden Gate")
        frame = draw()
        closeDetailMounted = false
        assertNull(press("Open result in position 1"))
        assertEquals("p-1", store.uiState.value.selectedPlace?.id)
        closeDetailMounted = true
        frame = draw()
        assertEquals("maps-place-detail", offer().layer)
        store.setActiveSheet(MapsSheet.DIRECTIONS)
        frame = draw()
        assertEquals(true, press("Close directions"))
        assertEquals(true, press("Close place detail"))
        store.setActiveSheet(MapsSheet.SAVED_PLACES)
        frame = draw()
        assertEquals(true, press("Close saved places"))
        store.submitSearch()
        frame = draw()
        val first = offer().targets.single { it.label == "Open result in position 1" }
        resultPosition = 61
        frame = draw()
        assertEquals(false, actions.perform(assistant, frame, first.id, ScreenInput.Press))
        assertEquals(true, press("Open result in position 61"))
        assertEquals("p-61", store.uiState.value.selectedPlace?.id)
        assertEquals(true, press("Close place detail"))
        store.submitSearch()
        frame = draw()
        assertEquals(true, press("Close results"))
        store.submitSearch()
        frame = draw()
        val clear = async(start = CoroutineStart.UNDISPATCHED) { press(CLEAR_SEARCH_LABEL) }
        assertFalse(clear.isCompleted)
        drawnQuery = ""
        frame = draw()
        assertEquals(true, clear.await())
        assertEquals(MapsSheet.NONE, store.uiState.value.activeSheet)
        assertTrue(store.uiState.value.searchResults.isEmpty())

        val openSaved = "Open saved place in position 61"
        assertEquals(24, offer().targets.count { it.label.startsWith("Open saved place in position ") })
        val visible = offer().targets.single { it.label == openSaved }
        assertTrue(offer().targets.none { "Private" in it.label || "saved-" in it.label || "36.5" in it.label })
        chipOffset = 1f
        frame = draw()
        assertFalse(offer().targets.any { it.label == openSaved })
        assertEquals(false, actions.perform(assistant, frame, visible.id, ScreenInput.Press))
        chipOffset = 0f
        frame = draw()
        val oldVisit = offer().targets.single { it.label == openSaved }
        visit = MapsVisits.Visit(null, "owner")
        frame = draw()
        assertEquals(false, actions.perform(assistant, frame, oldVisit.id, ScreenInput.Press))
        val oldProvider = offer().targets.single { it.label == openSaved }
        store.setCloudSurface(MapsCloudSurface("changed", false, "", null))
        assertEquals(false, actions.perform(assistant, frame, oldProvider.id, ScreenInput.Press))
        assertNull(store.uiState.value.selectedPlace)
        frame = draw()
        assertEquals(true, press(openSaved))
        assertEquals("saved-61", store.uiState.value.selectedPlace?.savedId)
        assertEquals(true, press("Close place detail"))
        assertNotNull(store.openSearchPane(store.uiState.value))
        frame = draw()
        assertEquals("maps-search", offer().layer)
        closeDetailMounted = false
        assertNull(press(openSaved))
        assertEquals("saved-61", store.uiState.value.selectedPlace?.savedId)
        closeDetailMounted = true
        frame = draw()
        assertEquals(true, press("Close place detail"))
        store.setActiveSheet(MapsSheet.SAVED_PLACES)
        frame = draw()
        val aboveDock = offer().targets.single { it.label == openSaved }
        rowBottom = 699f
        frame = draw()
        assertEquals(false, actions.perform(assistant, frame, aboveDock.id, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == openSaved })
        rowBottom = 700f
        sheetPosition = 60
        frame = draw()
        val oldList = offer().targets.single { it.label == "Open saved place in position 60" }
        store.deleteSavedPlace("saved-1")
        frame = draw()
        assertEquals(false, actions.perform(assistant, frame, oldList.id, ScreenInput.Press))
        assertNull(store.uiState.value.selectedPlace)
        assertEquals(true, press(oldList.label))
        assertEquals("saved-61", store.uiState.value.selectedPlace?.savedId)
        assertEquals(true, press("Close place detail"))

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val deepLink = VerifiedAgentOpen(
            uri = "alpha://maps/place?lat=37.8199&lng=-122.4783&name=Golden+Gate",
            claimId = "m-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(MapsAgentOpenHandler.apply(store, deepLink))
        assertEquals("Golden Gate", store.uiState.value.selectedPlace?.name)
        assertEquals(true to null, replies.last())

        val snapshot = MapsContextBuilder().fromState(store.uiState.value)
        assertEquals("maps", snapshot.view)
        assertEquals("place-detail", snapshot.screen)
        assertFalse(snapshot.toString().contains("Golden Gate"))
        assertNull(snapshot.focusedEntityId)
        assertTrue(MapsDbSchema.CREATE_SAVED_PLACES_SQL.contains("CREATE TABLE IF NOT EXISTS saved_places"))
    }

    @Test
    fun panZoomClampingCoordinatePinAndOfflineGeodesicFallbackWork() = runTest {
        val offlineProbe = object : MapsCloudBrokerProbe {
            override val isConnected: Boolean = false
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun request(request: CloudProxyRequest, timeoutMs: Long): CloudProxyResponse? = null
        }
        val offlineHttp = object : MapsHttpGateway {
            override suspend fun getText(url: String): String? = null
        }
        val service = HybridMapsRemoteService(cloudProbe = offlineProbe, httpGateway = offlineHttp)
        val store = MapsStore(remoteService = service)

        store.zoomBy(25.0)
        assertEquals(MapsProjection.MAX_ZOOM, store.uiState.value.zoom, 0.001)
        store.zoomBy(-30.0)
        assertEquals(MapsProjection.MIN_ZOOM, store.uiState.value.zoom, 0.001)

        val beforeCenter = store.uiState.value.cameraCenter
        store.panAndZoom(deltaX = 120f, deltaY = -80f, zoomFactor = 2f)
        assertTrue(store.uiState.value.zoom > MapsProjection.MIN_ZOOM)
        assertTrue(store.uiState.value.cameraCenter != beforeCenter)

        val pinned = store.submitSearch("37.8044, -122.2712")
        assertEquals(1, pinned.size)
        assertEquals(37.8044, store.uiState.value.selectedPlace!!.point.latitude, 0.0001)

        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(GeoPoint(37.7749, -122.4194), 10f)
        val fallbackRoute = requireNotNull(store.requestDirectionsToSelected(TravelMode.BICYCLE))
        assertEquals(MapsDataSource.DIRECT_GEODESIC, fallbackRoute.source)
        assertTrue(fallbackRoute.distanceMeters > 0.0)
        assertTrue(fallbackRoute.steps.isEmpty())
        assertFalse(fallbackRoute.supportsGuidance)
        assertFalse(store.startNavigation())
        assertFalse(store.uiState.value.isNavigating)
        val frames = MapsScreenFrames()
        val frame = requireNotNull(frames.capture(store.uiState.value, MapTileStyle.LIGHT, null, mapOf(MapsPlacement.Button.CLOSE_DIRECTIONS to Any())))
        val actions = ScreenActions<Any, MapsScreenFrame> { store.mapsScreenSurface(it, frames) { _, _ -> null } }
        assertTrue(actions.offer(Any(), frame)?.targets.orEmpty().none { it.label == "Start navigation" })
    }

    @Test
    fun distanceAndDurationFormattersProduceCleanLabels() {
        assertEquals("450 m", MapsProjection.formatDistance(450.0))
        assertEquals("2.4 km", MapsProjection.formatDistance(2400.0))
        assertEquals("18 km", MapsProjection.formatDistance(18200.0))
        assertEquals("12 min", MapsProjection.formatDuration(720.0))
        assertEquals("1 hr 15 min", MapsProjection.formatDuration(4500.0))
    }

    @Test
    fun coldStartHybridRemoteServiceAwaitsBrokerBindBeforeFallingBackToOsm() = runTest {
        var connected = false
        var awaitCalls = 0
        val cloudHits = mutableListOf<String>()
        val probe = object : MapsCloudBrokerProbe {
            override val isConnected: Boolean
                get() = connected
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun awaitConnected(timeoutMs: Long): Boolean {
                awaitCalls += 1
                connected = true
                return true
            }
            override suspend fun request(request: CloudProxyRequest, timeoutMs: Long): CloudProxyResponse {
                cloudHits += request.path
                return CloudProxyResponse(
                    callId = request.callId,
                    status = 200,
                    bodyText = """{"providerId":"alpha-cloud","attribution":"Alpha Cloud Maps","places":[{"id":"c-1","name":"Sightglass Coffee","address":"270 7th St","coordinate":{"latitude":37.7769,"longitude":-122.4085}}]}""",
                )
            }
        }
        var nominatimCalls = 0
        val httpGateway = object : MapsHttpGateway {
            override suspend fun getText(url: String): String? {
                nominatimCalls += 1
                return null
            }
        }

        val service = HybridMapsRemoteService(cloudProbe = probe, httpGateway = httpGateway, connectAwaitTimeoutMs = 500L)
        val outcome = service.searchPlaces("Sightglass", GeoPoint(37.7749, -122.4194))
        assertEquals(1, awaitCalls)
        assertEquals(MapsDataSource.ALPHA_CLOUD, outcome.source)
        assertEquals("Sightglass Coffee", outcome.places.single().name)
        assertEquals(listOf(MapsCloudContract.PATH_PLACES_SEARCH), cloudHits)
        assertEquals(0, nominatimCalls)
    }

    @Test
    fun coldStartNavigationUsesRealGpsOriginAndRefusesZeroMeterSelfRoute() = runTest {
        val routeRequests = mutableListOf<Pair<GeoPoint, GeoPoint>>()
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                return MapsSearchOutcome(
                    places = listOf(MapPlace("p-dest", "Ferry Building", "1 Ferry Bldg", point = GeoPoint(37.7955, -122.3937))),
                    source = MapsDataSource.ALPHA_CLOUD,
                    attribution = "Alpha Cloud Maps",
                )
            }
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan {
                routeRequests += from to to
                return RoutePlan(
                    mode = mode,
                    distanceMeters = MapsProjection.haversineMeters(from, to),
                    durationSeconds = 600.0,
                    geometry = listOf(from, to),
                    steps = listOf(
                        RouteStep("Head east", "depart", 1000.0, from),
                        RouteStep("Arrive", "arrive", 0.0, to),
                    ),
                    attribution = "Alpha Cloud Maps",
                    source = MapsDataSource.ALPHA_CLOUD,
                )
            }
        }

        val storeNoGps = MapsStore(remoteService = remote)
        val coordNav = requireNotNull(MapsIntentParser.parseUri("google.navigation:q=37.7955,-122.3937&mode=w"))
        storeNoGps.handleParsedIntent(coordNav)
        assertEquals(0, routeRequests.size)
        assertFalse(storeNoGps.uiState.value.isNavigating)
        assertNull(storeNoGps.uiState.value.activeRoute)
        assertEquals(MapsSheet.PLACE_DETAIL, storeNoGps.uiState.value.activeSheet)
        assertNotNull(storeNoGps.uiState.value.statusMessage)

        val noSelfRoute = storeNoGps.requestDirectionsToSelected(TravelMode.WALK)
        assertNull(noSelfRoute)
        assertEquals(0, routeRequests.size)

        val storeWithGps = MapsStore(remoteService = remote)
        val gpsOrigin = GeoPoint(37.7749, -122.4194)
        storeWithGps.setLocationPermissionGranted(true)
        storeWithGps.handleParsedIntent(coordNav)
        assertTrue(routeRequests.isEmpty())
        storeWithGps.onUserLocationUpdated(gpsOrigin, 9f)
        storeWithGps.previewWithFix()
        storeWithGps.previewWithFix()
        assertEquals(1, routeRequests.size)
        assertEquals(gpsOrigin.latitude, routeRequests.single().first.latitude, 0.0001)
        assertEquals(37.7955, routeRequests.single().second.latitude, 0.0001)
        assertFalse(storeWithGps.uiState.value.isNavigating)
        assertTrue(storeWithGps.startNavigation())
        assertTrue(storeWithGps.uiState.value.isNavigating)
        assertTrue(storeWithGps.uiState.value.activeRoute!!.distanceMeters > 2000.0)
    }

    @Test
    fun agentMayPreviewButOnlyOwnerCanStartAndAnotherHandoffCannotHijackGuidance() = runTest {
        val routeModes = mutableListOf<TravelMode>()
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                return MapsSearchOutcome(
                    places = listOf(
                        MapPlace(
                            id = "place-tartine",
                            name = "Tartine Bakery",
                            address = "600 Guerrero St, San Francisco, CA",
                            point = GeoPoint(37.7614, -122.4241),
                        ),
                    ),
                    source = MapsDataSource.ALPHA_CLOUD,
                    attribution = "Alpha Cloud Maps",
                )
            }
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan {
                routeModes += mode
                return RoutePlan(
                    mode = mode,
                    distanceMeters = MapsProjection.haversineMeters(from, to),
                    durationSeconds = 420.0,
                    geometry = listOf(from, to),
                    steps = listOf(
                        RouteStep("Head south", "depart", 500.0, from),
                        RouteStep("Arrive", "arrive", 0.0, to),
                    ),
                    attribution = "Alpha Cloud Maps",
                    source = MapsDataSource.ALPHA_CLOUD,
                )
            }
        }

        val store = MapsStore(remoteService = remote)
        val origin = GeoPoint(37.7749, -122.4194)
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(origin, 8f)
        var firstSwitched = false
        var result: String? = null
        val navFirst = VerifiedAgentOpen(
            uri = "alpha://maps/navigate?lat=37.7614&lng=-122.4241&name=Tartine%20Bakery&address=600%20Guerrero%20St&mode=walk",
            claimId = "nav-1",
            ticket = 1,
            nonce = "n-nav-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, data, _ ->
                firstSwitched = switched
                result = data
            },
        )
        assertTrue(MapsAgentOpenHandler.apply(store, navFirst))
        assertTrue(firstSwitched)
        assertTrue(result.orEmpty().contains("awaiting-confirmation"))
        assertFalse(store.uiState.value.isNavigating)
        val first = requireNotNull(store.uiState.value.activeRoute)
        assertTrue(store.startNavigation(first))
        assertTrue(store.uiState.value.isNavigating)
        assertEquals("Tartine Bakery", store.uiState.value.selectedPlace?.name)
        assertEquals("600 Guerrero St", store.uiState.value.selectedPlace?.address)
        assertEquals(TravelMode.WALK, routeModes.last())

        val navSecond = VerifiedAgentOpen(
            uri = "alpha://maps/navigate?lat=37.7955&lng=-122.3937&name=Ferry%20Building&mode=bike",
            claimId = "nav-2",
            ticket = 2,
            nonce = "n-nav-2",
            payload = null,
        )
        assertFalse(MapsAgentOpenHandler.apply(store, navSecond))
        assertTrue(store.uiState.value.isNavigating)
        assertEquals("Tartine Bakery", store.uiState.value.selectedPlace?.name)
        store.stopNavigation()
        assertTrue(MapsAgentOpenHandler.apply(store, navSecond))
        assertFalse(store.uiState.value.isNavigating)
        assertFalse(store.startNavigation(first))
        assertEquals("Ferry Building", store.uiState.value.selectedPlace?.name)
        assertEquals(TravelMode.BICYCLE, routeModes.last())

        val placeSelect = VerifiedAgentOpen(
            uri = "alpha://maps/place?q=Tartine%20Bakery",
            claimId = "place-1",
            ticket = 3,
            nonce = "n-place-1",
            payload = null,
        )
        assertTrue(MapsAgentOpenHandler.apply(store, placeSelect))
        assertFalse(store.uiState.value.isNavigating)
        assertEquals("Tartine Bakery", store.uiState.value.selectedPlace?.name)
        assertEquals(MapsSheet.PLACE_DETAIL, store.uiState.value.activeSheet)
    }

    @Test
    fun agentOpenRerouteAndStopControlActiveNavigationAndFailClosedWhenIdle() = runTest {
        val requestedOrigins = mutableListOf<GeoPoint>()
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                return MapsSearchOutcome(emptyList(), MapsDataSource.ALPHA_CLOUD, "Alpha Cloud Maps")
            }
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan {
                requestedOrigins += from
                return RoutePlan(
                    mode = mode,
                    distanceMeters = MapsProjection.haversineMeters(from, to),
                    durationSeconds = 300.0,
                    geometry = listOf(from, to),
                    steps = listOf(
                        RouteStep("Head north", "depart", 300.0, from),
                        RouteStep("Turn right", "turn", 200.0, to),
                        RouteStep("Arrive", "arrive", 0.0, to),
                    ),
                    attribution = "Alpha Cloud Maps",
                    source = MapsDataSource.ALPHA_CLOUD,
                )
            }
        }

        val store = MapsStore(remoteService = remote)
        var idleRerouteErr: String? = null
        val idleReroute = VerifiedAgentOpen(
            uri = "alpha://maps/reroute",
            claimId = "rr-idle",
            ticket = 1,
            nonce = "n-rr-1",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, err -> idleRerouteErr = err },
        )
        assertFalse(MapsAgentOpenHandler.apply(store, idleReroute))
        assertEquals("NotNavigating", idleRerouteErr)

        var idleStopErr: String? = null
        val idleStop = VerifiedAgentOpen(
            uri = "alpha://maps/stop",
            claimId = "st-idle",
            ticket = 2,
            nonce = "n-st-1",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, err -> idleStopErr = err },
        )
        assertFalse(MapsAgentOpenHandler.apply(store, idleStop))
        assertEquals("NotNavigating", idleStopErr)

        val originA = GeoPoint(37.7749, -122.4194)
        val navOpen = VerifiedAgentOpen(
            uri = "alpha://maps/navigate?lat=37.7955&lng=-122.3937&name=Ferry%20Building&mode=drive",
            claimId = "nav-start",
            ticket = 3,
            nonce = "n-nav-3",
            payload = null,
        )
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(originA, 8f)
        assertTrue(MapsAgentOpenHandler.apply(store, navOpen))
        assertTrue(store.startNavigation())
        assertTrue(store.uiState.value.isNavigating)
        store.advanceNavigationStep()
        assertEquals(1, store.uiState.value.activeStepIndex)

        val originB = GeoPoint(37.7810, -122.4100)
        var rerouteResult: String? = null
        val activeReroute = VerifiedAgentOpen(
            uri = "alpha://maps/reroute",
            claimId = "rr-active",
            ticket = 4,
            nonce = "n-rr-2",
            payload = null,
            replySink = AgentOpenReplySink { _, _, res, _ -> rerouteResult = res },
        )
        store.onUserLocationUpdated(originB, 5f)
        assertTrue(MapsAgentOpenHandler.apply(store, activeReroute))
        assertTrue(store.uiState.value.isNavigating)
        assertEquals(0, store.uiState.value.activeStepIndex)
        assertEquals(originB.latitude, requestedOrigins.last().latitude, 0.0001)
        assertTrue(rerouteResult.orEmpty().contains(""""state":"navigating""""))

        var stopResult: String? = null
        val activeStop = VerifiedAgentOpen(
            uri = "alpha://maps/stop",
            claimId = "st-active",
            ticket = 5,
            nonce = "n-st-2",
            payload = null,
            replySink = AgentOpenReplySink { _, _, res, _ -> stopResult = res },
        )
        assertTrue(MapsAgentOpenHandler.apply(store, activeStop))
        assertFalse(store.uiState.value.isNavigating)
        assertTrue(stopResult.orEmpty().contains(""""state":"stopped""""))

        var noLocErr: String? = null
        val noLocStore = MapsStore(remoteService = remote)
        noLocStore.setLocationPermissionGranted(true)
        noLocStore.onUserLocationUpdated(originA, 8f)
        assertTrue(MapsAgentOpenHandler.apply(noLocStore, navOpen))
        assertTrue(noLocStore.startNavigation())
        noLocStore.onUserLocationUpdated(originA, 900f, isApproximate = true)
        val missingLocReroute = VerifiedAgentOpen(
            uri = "alpha://maps/reroute",
            claimId = "rr-noloc",
            ticket = 6,
            nonce = "n-rr-3",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, err -> noLocErr = err },
        )
        assertFalse(MapsAgentOpenHandler.apply(noLocStore, missingLocReroute))
        assertEquals("LocationUnavailable", noLocErr)
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun rerouteDropsRouteWhenNavigationStopsMidFetchAndReportsTransientFailureAsUnavailable() = runTest {
        var pending: CompletableDeferred<RoutePlan?>? = null
        var failNext = false
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                return MapsSearchOutcome(emptyList(), MapsDataSource.ALPHA_CLOUD, "Alpha Cloud Maps")
            }
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan? {
                if (failNext) error("network down")
                pending?.let { return it.await() }
                return RoutePlan(
                    mode = mode,
                    distanceMeters = MapsProjection.haversineMeters(from, to),
                    durationSeconds = 300.0,
                    geometry = listOf(from, to),
                    steps = listOf(RouteStep("Arrive", "arrive", 0.0, to)),
                    attribution = "Alpha Cloud Maps",
                    source = MapsDataSource.ALPHA_CLOUD,
                )
            }
        }
        val store = MapsStore(remoteService = remote)
        val navOpen = VerifiedAgentOpen(
            uri = "alpha://maps/navigate?lat=37.7955&lng=-122.3937&name=Ferry%20Building&mode=drive",
            claimId = "nav-start",
            ticket = 1,
            nonce = "n-nav-1",
            payload = null,
        )
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(GeoPoint(37.7749, -122.4194), 5f)
        assertTrue(MapsAgentOpenHandler.apply(store, navOpen))
        assertTrue(store.startNavigation())
        store.onUserLocationUpdated(GeoPoint(37.7810, -122.4100), 7f)
        assertTrue(store.uiState.value.isNavigating)

        val gate = CompletableDeferred<RoutePlan?>()
        pending = gate
        var outcome: RerouteOutcome? = RerouteOutcome.NoRoute
        val reroute = launch { outcome = store.rerouteActiveNavigation(GeoPoint(37.7810, -122.4100)) }
        runCurrent()
        store.stopNavigation()
        gate.complete(
            RoutePlan(
                mode = TravelMode.DRIVE,
                distanceMeters = 1.0,
                durationSeconds = 1.0,
                geometry = emptyList(),
                steps = emptyList(),
                attribution = "Alpha Cloud Maps",
                source = MapsDataSource.ALPHA_CLOUD,
            )
        )
        reroute.join()
        assertNull(outcome)
        assertFalse(store.uiState.value.isNavigating)
        assertFalse(store.uiState.value.isLoadingRoute)

        pending = null
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(GeoPoint(37.7749, -122.4194), 5f)
        assertTrue(MapsAgentOpenHandler.apply(store, navOpen))
        assertTrue(store.startNavigation())
        store.onUserLocationUpdated(GeoPoint(37.7810, -122.4100), 7f)
        failNext = true
        var err: String? = null
        val failingReroute = VerifiedAgentOpen(
            uri = "alpha://maps/reroute",
            claimId = "rr-fail",
            ticket = 2,
            nonce = "n-rr-fail",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, e -> err = e },
        )
        assertFalse(MapsAgentOpenHandler.apply(store, failingReroute))
        assertEquals("Unavailable", err)
    }

    @Test
    fun recenterWithoutLocationTracksLocatingStateAndSnapsToZoom155OnFirstFix() {
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome =
                MapsSearchOutcome(emptyList(), MapsDataSource.OPENSTREETMAP, "")
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan? = null
        }
        val store = MapsStore(remoteService = remote)
        store.setLocationPermissionGranted(true)
        store.focusCamera(GeoPoint(40.7128, -74.0060), zoom = 11.0)

        assertFalse(store.recenterOnUserLocation())
        assertTrue(store.uiState.value.isFollowingUser)
        assertTrue(store.uiState.value.isLocatingUser)
        assertEquals(MapsStore.FINDING_LOCATION_MESSAGE, store.uiState.value.statusMessage)

        store.onLocationWaitSlow()
        assertTrue(store.uiState.value.isFollowingUser)
        assertTrue(store.uiState.value.isLocatingUser)
        assertEquals(MapsStore.WAITING_FOR_GPS_MESSAGE, store.uiState.value.statusMessage)

        val liveFix = GeoPoint(37.7749, -122.4194)
        store.onUserLocationUpdated(liveFix, 6.0f, isApproximate = false)
        assertEquals(liveFix, store.uiState.value.userLocation)
        assertEquals(liveFix, store.uiState.value.cameraCenter)
        assertEquals(MapsStore.RECENTER_ZOOM, store.uiState.value.zoom, 0.001)
        assertTrue(store.uiState.value.isFollowingUser)
        assertFalse(store.uiState.value.isLocatingUser)
        assertNull(store.uiState.value.statusMessage)
    }

    @Test
    fun recenterWithKnownLocationSnapsImmediatelyAndPanCancelsLocating() {
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome =
                MapsSearchOutcome(emptyList(), MapsDataSource.OPENSTREETMAP, "")
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan? = null
        }
        val store = MapsStore(remoteService = remote)
        val sf = GeoPoint(37.7749, -122.4194)
        store.setLocationPermissionGranted(true)
        store.onUserLocationUpdated(sf, 8.0f, isApproximate = false)
        store.panAndZoom(deltaX = 180f, deltaY = -120f, zoomFactor = 0.5f)
        assertFalse(store.uiState.value.isFollowingUser)

        assertTrue(store.recenterOnUserLocation())
        assertEquals(sf, store.uiState.value.cameraCenter)
        assertTrue(store.uiState.value.zoom >= MapsStore.RECENTER_ZOOM)
        assertTrue(store.uiState.value.isFollowingUser)
        assertFalse(store.uiState.value.isLocatingUser)

        val coldStore = MapsStore(remoteService = remote)
        coldStore.recenterOnUserLocation()
        assertTrue(coldStore.uiState.value.isLocatingUser)
        coldStore.panAndZoom(deltaX = 50f, deltaY = 0f, zoomFactor = 1f)
        assertFalse(coldStore.uiState.value.isLocatingUser)
        assertFalse(coldStore.uiState.value.isFollowingUser)
        assertNull(coldStore.uiState.value.statusMessage)

        coldStore.onDeviceLocationDisabled()
        assertEquals(MapsStore.DEVICE_LOCATION_OFF_MESSAGE, coldStore.uiState.value.statusMessage)
        assertFalse(coldStore.uiState.value.isLocatingUser)
    }

    @Test
    fun approximateFixSnapsAtCityZoomThenPreciseFixZoomsToStreetLevel() {
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome =
                MapsSearchOutcome(emptyList(), MapsDataSource.OPENSTREETMAP, "")
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan? = null
        }
        val store = MapsStore(remoteService = remote)
        store.focusCamera(GeoPoint(40.7128, -74.0060), zoom = 10.0)
        assertFalse(store.recenterOnUserLocation())

        store.setLocationPermissionGranted(true)
        val rough = GeoPoint(37.7750, -122.4190)
        store.onUserLocationUpdated(rough, 1500f, isApproximate = true)
        assertEquals(rough, store.uiState.value.cameraCenter)
        assertEquals(MapsStore.APPROXIMATE_RECENTER_ZOOM, store.uiState.value.zoom, 0.001)
        assertFalse(store.uiState.value.isLocatingUser)
        assertNull(store.uiState.value.statusMessage)

        val precise = GeoPoint(37.7749, -122.4194)
        store.onUserLocationUpdated(precise, 5f, isApproximate = false)
        assertEquals(precise, store.uiState.value.cameraCenter)
        assertEquals(MapsStore.RECENTER_ZOOM, store.uiState.value.zoom, 0.001)
    }

    @Test
    fun networkLocationCodecRespectsPrivacyFiltersAndParsesBeaconDbResponse() {
        val builder = MapsNetworkLocationCodec.QueryBuilder()
        assertFalse(builder.addWifi("02:11:22:33:44:55", "LocalAdmin", -50, 100))
        assertFalse(builder.addWifi("00:00:00:00:00:00", "ZeroMac", -50, 100))
        assertFalse(builder.addWifi("aa:bb:cc:dd:ee:01", "Private_nomap", -50, 100))
        assertFalse(builder.addWifi("aa:bb:cc:dd:ee:02", "", -50, 100))
        assertTrue(builder.addWifi("00:11:22:33:44:55", "CafeWifi", -62, 500))
        assertFalse(builder.addWifi("00:11:22:33:44:55", "CafeWifi", -60, 400))
        assertTrue(builder.addWifi("00:11:22:33:44:66", "OfficeWifi", -71, 600))
        assertTrue(builder.addCell("lte", 310, 410, 12345, 67890, -88))
        assertFalse(builder.addCell("nr", 310, 410, 12345, 67890, -88))
        assertTrue(builder.hasRadioSignals())

        val json = builder.buildJson()
        assertTrue(json.contains(""""considerIp":true"""))
        assertTrue(json.contains("00:11:22:33:44:55"))
        assertTrue(json.contains(""""radioType":"lte""""))

        val parsed = requireNotNull(
            MapsNetworkLocationCodec.parseResponse(
                """{"location":{"lat":37.7749,"lng":-122.4194},"accuracy":42.5}""",
            ),
        )
        assertEquals(37.7749, parsed.point.latitude, 0.0001)
        assertEquals(-122.4194, parsed.point.longitude, 0.0001)
        assertEquals(42.5f, parsed.accuracyMeters!!, 0.01f)
        assertTrue(parsed.isApproximate)

        assertNull(MapsNetworkLocationCodec.parseResponse("""{"location":{"lat":95.0,"lng":0.0},"accuracy":10}"""))
        assertNull(MapsNetworkLocationCodec.parseResponse("""{"location":{"lat":37.0,"lng":-122.0},"accuracy":0}"""))
        assertTrue(MAPS_ASK_ALPHA_DOCK_CLEARANCE.value >= 96f)
    }

    @Test
    fun agentOpenSearchUsesAnAvailableLocationAndFallsBackToNameParam() = runTest {
        val observedNear = mutableListOf<GeoPoint?>()
        val observedQueries = mutableListOf<String>()
        val seattle = GeoPoint(47.6062, -122.3321)
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                observedQueries += query
                observedNear += near
                return MapsSearchOutcome(
                    places = listOf(
                        MapPlace(
                            id = "p-coffee",
                            name = "Victrola Coffee",
                            address = "Seattle, WA",
                            point = GeoPoint(47.6145, -122.3208),
                        ),
                    ),
                    source = MapsDataSource.ALPHA_CLOUD,
                    attribution = "Alpha Cloud Maps",
                )
            }
            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan = RoutePlan(
                mode = mode,
                distanceMeters = 1_200.0,
                durationSeconds = 240.0,
                geometry = listOf(from, to),
                steps = listOf(RouteStep("Arrive", "arrive", 0.0, to)),
                attribution = "Alpha Cloud Maps",
                source = MapsDataSource.ALPHA_CLOUD,
            )
        }
        val store = MapsStore(remoteService = remote)
        store.setLocationPermissionGranted(true)
        val searchUri = VerifiedAgentOpen(
            uri = "alpha://maps/search?q=coffee",
            claimId = "m-search-1",
            ticket = 1,
            nonce = "nm-1",
            payload = null,
        )
        store.onUserLocationUpdated(seattle, 900f, isApproximate = true)
        assertTrue(MapsAgentOpenHandler.apply(store, searchUri))
        assertEquals("coffee", observedQueries.last())
        assertEquals(seattle, observedNear.last())
        assertEquals(seattle, store.uiState.value.userLocation)

        val ferryBuilding = GeoPoint(37.7955, -122.3937)
        val anchored = VerifiedAgentOpen(
            uri = "alpha://maps/search?q=coffee&lat=37.7955&lng=-122.3937",
            claimId = "m-search-landmark",
            ticket = 4,
            nonce = "nm-4",
            payload = """{"view":"Maps","action":"search","query":"coffee","lat":37.7955,"lng":-122.3937}""",
        )
        assertTrue(MapsAgentOpenHandler.apply(store, anchored))
        assertEquals("coffee", observedQueries.last())
        assertEquals(ferryBuilding, observedNear.last())
        assertEquals(seattle, store.uiState.value.userLocation)

        val payloadOnly = VerifiedAgentOpen(
            uri = "alpha://maps/search?q=bakery",
            claimId = "m-search-payload",
            ticket = 5,
            nonce = "nm-5",
            payload = """{"latitude":37.7955,"longitude":-122.3937}""",
        )
        assertTrue(MapsAgentOpenHandler.apply(store, payloadOnly))
        assertEquals("bakery", observedQueries.last())
        assertEquals(ferryBuilding, observedNear.last())

        val tapped = requireNotNull(MapsIntentParser.parseUri("geo:37.795500,-122.393700?q=coffee%20%26%20tea"))
        store.handleParsedIntent(tapped)
        assertEquals("coffee & tea", observedQueries.last())
        val center = requireNotNull(observedNear.last())
        assertEquals(ferryBuilding.latitude, center.latitude, 0.000001)
        assertEquals(ferryBuilding.longitude, center.longitude, 0.000001)
        assertEquals(seattle, store.uiState.value.userLocation)
        store.handleParsedIntent(requireNotNull(MapsIntentParser.parseUri("geo:0,0?q=tea")))
        assertEquals("tea", observedQueries.last())
        assertEquals(seattle, observedNear.last())

        val nameOnlySearch = VerifiedAgentOpen(
            uri = "alpha://maps/search?name=Blue%20Bottle",
            claimId = "m-search-2",
            ticket = 2,
            nonce = "nm-2",
            payload = null,
        )
        assertTrue(MapsAgentOpenHandler.apply(store, nameOnlySearch))
        assertEquals("Blue Bottle", observedQueries.last())
        assertEquals(seattle, observedNear.last())

        val nameOnlyNavigate = VerifiedAgentOpen(
            uri = "alpha://maps/navigate?name=Victrola%20Coffee",
            claimId = "m-nav-name",
            ticket = 3,
            nonce = "nm-3",
            payload = null,
        )
        assertTrue(MapsAgentOpenHandler.apply(store, nameOnlyNavigate))
        assertFalse(store.uiState.value.isNavigating)
        assertNotNull(store.uiState.value.activeRoute)
        assertFalse(store.startNavigation())
        store.onUserLocationUpdated(seattle, 7f)
        assertTrue(store.startNavigation())
        assertEquals("Victrola Coffee", store.uiState.value.selectedPlace?.name)
    }

    @Test
    fun initialLocationPolicyEnablesBoundedNetworkFallbackOnlyWhenPermittedAndEnabled() = runTest {
        assertNull(MapsInitialLocationPolicy.forStartupSync(hasLocationPermission = false, isLocationEnabled = true))
        assertNull(MapsInitialLocationPolicy.forStartupSync(hasLocationPermission = true, isLocationEnabled = false))

        val startupPolicy = requireNotNull(
            MapsInitialLocationPolicy.forStartupSync(hasLocationPermission = true, isLocationEnabled = true),
        )
        assertTrue(startupPolicy.allowNetworkFallback)
        assertFalse(startupPolicy.shareWithBeaconDb)
        assertEquals(AndroidMapsLocationTracker.NETWORK_GRACE_MS, startupPolicy.networkGraceMs)

        val austinIndoorFix = GeoPoint(30.2672, -97.7431)
        val observedNear = mutableListOf<GeoPoint?>()
        val remote = object : MapsRemoteService {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
                observedNear += near
                return MapsSearchOutcome(
                    places = listOf(
                        MapPlace(
                            id = "austin-coffee",
                            name = "Houndstooth Coffee",
                            address = "401 Congress Ave, Austin",
                            category = "Cafe",
                            point = austinIndoorFix,
                            source = MapsDataSource.ALPHA_CLOUD,
                        ),
                    ),
                    source = MapsDataSource.ALPHA_CLOUD,
                    attribution = "Alpha Cloud Maps",
                )
            }

            override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan? = null
        }
        val store = MapsStore(remoteService = remote)
        store.setLocationPermissionGranted(true)
        suspend fun assertRefused(path: String, payload: String? = null) {
            val before = store.uiState.value
            var malformedError: String? = null
            val malformedUri = VerifiedAgentOpen(
                uri = "alpha://maps/$path",
                claimId = "m-bad-1",
                ticket = 2,
                nonce = "nm-bad-1",
                payload = payload,
                replySink = AgentOpenReplySink { _, _, _, err -> malformedError = err },
            )
            assertFalse(path, MapsAgentOpenHandler.apply(store, malformedUri))
            assertEquals(path, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, malformedError)
            assertEquals(path, before, store.uiState.value)
        }
        assertRefused("search?q=10,20&lat=37&lng=-122")
        assertRefused("search?q=coffee&lat=&lng=")
        assertRefused("search?q=coffee&latitude=%20&longitude")
        assertRefused("directions?name=Shop&lat=91&lng=0")
        assertRefused("navigate?address=Main&lat=37")
        assertRefused("navigate?lat=0&lng=0.01&mode=unknown")
        assertRefused("directions?lat=0&lng=0.01&mode=walk", """{"travelMode":"drive"}""")
        assertRefused("place?name=Shop&lat=NaN&lon=10")
        assertRefused("?q=coffee&latitude=30&longitude=181")
        assertRefused("search?q=coffee", """{"lat":"","lng":""}""")
        assertRefused("place?name=Shop", """{"lat":null,"lng":0}""")
        assertRefused("search?q=coffee&lat=10&lng=20", """{"lat":10,"lng":21}""")
        assertTrue(observedNear.isEmpty())

        val indoorSearchUri = VerifiedAgentOpen(
            uri = "alpha://maps/search?q=coffee",
            claimId = "m-indoor-1",
            ticket = 1,
            nonce = "nm-indoor-1",
            payload = null,
        )
        store.onUserLocationUpdated(austinIndoorFix, 900f, isApproximate = true)
        assertTrue(MapsAgentOpenHandler.apply(store, indoorSearchUri))
        assertEquals(austinIndoorFix, observedNear.single())
        assertEquals(austinIndoorFix, store.uiState.value.userLocation)
        assertEquals("Houndstooth Coffee", store.uiState.value.searchResults.single().name)
        assertRefused("search?q=coffee&lat=abc&lng=def")
        assertEquals(listOf(austinIndoorFix), observedNear)
    }

    @Test
    fun contextBindsOpaqueDestinationAndRevisionWithoutSharingDeviceOrigins() {
        val builder = MapsContextBuilder()
        val place = MapPlace(
            id = "place-42",
            providerId = "osm-nominatim",
            name = "Blue Bottle",
            address = "66 Mint St",
            point = GeoPoint(37.7825, -122.4079),
        )
        val details = MapsUiState(selectedPlace = place, activeSheet = MapsSheet.PLACE_DETAIL)
        val detailCtx = builder.fromState(details)
        val selected = requireNotNull(detailCtx.selectedObject)
        assertEquals("map-place", selected.kind)
        assertTrue(selected.id.startsWith("maps_"))
        assertEquals(4, java.util.UUID.fromString(selected.id.removePrefix("maps_")).version())
        assertEquals("1", selected.revision)
        val encoded = detailCtx.toBoundedSnapshotJson()
        for (privateValue in listOf(place.name, place.address, place.id, place.providerId, "37.7825")) {
            assertFalse(encoded.contains(privateValue))
        }
        assertEquals(selected, builder.fromState(details.copy(zoom = 15.0)).selectedObject)
        val directions = details.copy(activeSheet = MapsSheet.DIRECTIONS)
        assertEquals("map-place", builder.fromState(directions).selectedObject?.kind)
        val route = RoutePlan(
            TravelMode.DRIVE, 1200.0, 240.0, listOf(GeoPoint(37.78, -122.41), place.point),
            emptyList(), "OpenStreetMap", MapsDataSource.OPENSTREETMAP,
        )
        val preview = directions.copy(activeRoute = route)
        val chosen = requireNotNull(builder.fromState(preview).selectedObject)
        assertEquals("map-route", chosen.kind)
        assertEquals(selected.id, chosen.id)
        assertTrue(chosen.revision != selected.revision)
        val navigating = preview.copy(isNavigating = true, routeFromFix = true)
        val destination = requireNotNull(builder.fromState(navigating).selectedObject)
        assertEquals("map-place", destination.kind)
        assertEquals(selected.id, destination.id)
        assertTrue(destination.revision != chosen.revision)
        val other = details.copy(selectedPlace = place.copy(id = "place-43"))
        assertTrue(selected.id != requireNotNull(builder.fromState(other).selectedObject).id)
        assertNull(builder.fromState(details.copy(activeSheet = MapsSheet.NONE)).selectedObject)
        assertNull(builder.fromState(preview.copy(isLoadingRoute = true)).selectedObject)
        assertTrue(selected.id != requireNotNull(MapsContextBuilder().fromState(details).selectedObject).id)
    }
}

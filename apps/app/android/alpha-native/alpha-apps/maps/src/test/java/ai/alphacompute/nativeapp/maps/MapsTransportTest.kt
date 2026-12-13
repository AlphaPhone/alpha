package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapsTransportTest {
    private val origin = GeoPoint(36.0, -122.0)
    private val target = GeoPoint(37.0, -121.0)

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
            return MapsAgentOpenHandler.apply(store, open) { null }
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

    // spec/app/maps/index.md, "The place on the card is saved under a name, renamed under another, or forgotten"
    @Test
    fun providerAliasesAndHandoffsDoNotTurnCloudContentIntoALocalPin() = runTest {
        val db = InMemorySavedPlacesPersistence()
        val legacy = SavedPlaceEntry("old", "Old", "", "", SavedPlaceSlot.FAVORITE, origin, "eliza-cloud-google")
        db.upsert(legacy)
        val store = MapsStore(HybridMapsRemoteService(Probe { null }, Fallback()), db)
        store.selectSavedPlace(legacy)
        assertTrue(store.isSelectedPlaceFavorite())
        assertFalse(store.uiState.value.mayExport(store.uiState.value.selectedPlace))
        assertNull(store.saveSelectedPlace(SavedPlaceSlot.HOME))
        for (route in listOf("place", "navigate")) {
            for (provider in listOf(null, "google-places", "GOOGLE_MAPS", "eliza-cloud-google", "eliza-cloud")) {
                val intent = VerifiedAgentOpen(
                    "alpha://maps/$route?lat=36&lng=-122&providerPlaceId=remote", null, 1, null,
                    provider?.let { """{"provider":"$it"}""" },
                )
                assertTrue(MapsAgentOpenHandler.apply(store, intent))
                val place = requireNotNull(store.uiState.value.selectedPlace)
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
        assertEquals(listOf(legacy), db.loadAll())
        store.deleteSavedPlace(legacy.id)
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
            """{"providerId":"$envelope","routes":[{"providerId":"$row","distanceMeters":12,"durationSeconds":2,
                "geometry":[{"latitude":36,"longitude":-122},{"latitude":37,"longitude":-121}]}]}""",
            TravelMode.WALK,
        ))
        assertTrue(MapsUiState(activeRoute = route("google", "osm")).googleMapMissing)
        assertTrue(MapsUiState(activeRoute = route("osm", "google")).googleMapMissing)
        assertFalse(MapsUiState(activeRoute = route("osm", "osm")).googleMapMissing)
    }

    @Test
    fun mismatchedCloudCallCannotSupplySearchResults() = runTest {
        val fallback = Fallback()
        val response = """{"providerId":"alpha-cloud","places":[
            {"id":"p","name":"Other","coordinate":{"latitude":36.0,"longitude":-122.0}}
        ]}"""
        val service = HybridMapsRemoteService(Probe { CloudProxyResponse("other", 200, response) }, fallback)
        assertTrue(service.searchPlaces("pier", origin).places.isEmpty())
        assertEquals(1, fallback.calls)
    }

    @Test
    fun cancellationDoesNotSendCoordinatesToAnotherProvider() = runTest {
        val fallback = Fallback()
        val service = HybridMapsRemoteService(Probe { throw CancellationException("stopped") }, fallback)
        assertTrue(runCatching { service.searchPlaces("pier", origin) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { service.fetchRoute(origin, target, TravelMode.DRIVE) }.exceptionOrNull() is CancellationException)
        assertEquals(0, fallback.calls)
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
        service.searchPlaces("pier", origin)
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

    private class Probe(private val reply: suspend (CloudProxyRequest) -> CloudProxyResponse?) : MapsCloudBrokerProbe {
        override val isConnected = true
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

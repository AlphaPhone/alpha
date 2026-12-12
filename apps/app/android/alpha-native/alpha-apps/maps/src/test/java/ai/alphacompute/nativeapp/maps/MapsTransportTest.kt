package ai.alphacompute.nativeapp.maps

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

    private class Probe(private val reply: suspend () -> CloudProxyResponse?) : MapsCloudBrokerProbe {
        override val isConnected = true
        override fun connect() = Unit
        override fun disconnect() = Unit
        override suspend fun request(request: CloudProxyRequest, timeoutMs: Long) = reply()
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

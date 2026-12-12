package ai.alphacompute.nativeapp.maps

import ai.alphacompute.ipc.AlphaIpcContract
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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
    fun cloudResponseMustMatchCallStatusAndInlineLimit() {
        val request = CloudProxyRequest("this", "POST", MapsCloudContract.PATH_ROUTES)
        val frame = "route".toByteArray()
        assertEquals("route", request.decodeResponse("this", 200, frame, null)?.bodyText)
        assertNull(request.decodeResponse("other", 200, frame, null))
        assertNull(request.decodeResponse(null, 200, frame, null))
        assertNull(request.decodeResponse("this", 99, frame, null))
        assertNull(request.decodeResponse("this", 600, frame, null))
        val tooLarge = ByteArray(AlphaIpcContract.INLINE_BODY_LIMIT_BYTES + 1)
        assertNull(request.decodeResponse("this", 200, tooLarge, null))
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

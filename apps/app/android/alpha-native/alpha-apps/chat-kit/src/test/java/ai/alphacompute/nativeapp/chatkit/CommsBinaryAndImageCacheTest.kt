package ai.alphacompute.nativeapp.chatkit

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommsBinaryAndImageCacheTest {

    private class BinaryProbe(
        private val responseBytes: ByteArray,
        private val statusCode: Int = 200,
    ) : BinderBrokerProbe {
        override val ownerSession = MutableStateFlow(ResidentSession.read(
            """{"state":"running","epoch":42,"ownerScope":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}""",
        ))
        var onRequest: (BrokerRequestFrame) -> Unit = {}
        var lastPath: String? = null
        override val isConnected: Boolean = true

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() {}

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            lastPath = frame.path
            onRequest(frame)
            return if (statusCode in 200..299) {
                BrokerResponseFrame(
                    callId = frame.callId,
                    status = statusCode,
                    bodyJson = "",
                    bodyBytes = responseBytes,
                )
            } else {
                BrokerResponseFrame(
                    callId = frame.callId,
                    status = statusCode,
                    bodyJson = """{"error":{"code":"MEDIA_NOT_FOUND","message":"Media missing"}}""",
                )
            }
        }
    }

    @Test
    fun mediaRequiresTheOriginalResidentAtDispatchAndDelivery() = runTest {
        val probe = BinaryProbe(byteArrayOf(1, 2, 3))
        val client = BinderResidentAgentClient(probe, "chatkit-media")
        probe.onRequest = { request ->
            assertTrue(request.expectsBinary)
            assertTrue(request.headersJson.contains("X-Alpha-Owner-Epoch"))
            assertTrue(request.headersJson.contains("X-Alpha-Owner-Scope"))
            probe.ownerSession.value = null
        }
        assertTrue(client.getBytes("/media") is AgentBinaryResult.Unreachable)
        assertTrue(client.getBytes("/absent") is AgentBinaryResult.Unreachable)
        assertEquals("/media", probe.lastPath)
    }

    @Test
    fun getBytesPreservesRawBinaryBytesWithoutUtf8Mangling() = runTest {
        val rawJpeg = byteArrayOf(
            0xFF.toByte(),
            0xD8.toByte(),
            0xFF.toByte(),
            0xE0.toByte(),
            0x80.toByte(),
            0xFE.toByte(),
            0xFF.toByte(),
            0xD9.toByte(),
        )
        val probe = BinaryProbe(rawJpeg)
        val client = BinderResidentAgentClient(probe, clientTag = "chatkit-binary-test")
        client.connect()

        val result = client.getBytes("/api/telegram/account/photo?chat=user%3A42&revision=7")
        assertEquals("/api/telegram/account/photo?chat=user%3A42&revision=7", probe.lastPath)
        assertTrue(result is AgentBinaryResult.Success)
        assertArrayEquals(rawJpeg, (result as AgentBinaryResult.Success).bytes)

        val errProbe = BinaryProbe(ByteArray(0), statusCode = 404)
        val errClient = BinderResidentAgentClient(errProbe, clientTag = "chatkit-binary-err")
        errClient.connect()
        val errResult = errClient.getBytes("/api/telegram/account/media?chat=user%3A42&message=1&id=9")
        assertTrue(errResult is AgentBinaryResult.HttpError)
        assertEquals(404, (errResult as AgentBinaryResult.HttpError).status)
        assertEquals("MEDIA_NOT_FOUND", errResult.code)
    }

    @Test
    fun cancellationSafeCacheDoesNotPoisonMissAndHandsOffToSiblingWaiter() = runTest {
        val cache = CancellationSafeImageCache<String>(maxEntries = 4)
        val calls = AtomicInteger(0)
        val firstEntered = CompletableDeferred<Unit>()
        val firstBlock = CompletableDeferred<Unit>()

        val firstJob = launch(Dispatchers.Unconfined) {
            cache.getOrLoad("k1") {
                val attempt = calls.incrementAndGet()
                if (attempt == 1) {
                    firstEntered.complete(Unit)
                    firstBlock.await()
                }
                "loaded-$attempt"
            }
        }
        firstEntered.await()

        val sibling = async(Dispatchers.Unconfined) {
            cache.getOrLoad("k1") {
                val attempt = calls.incrementAndGet()
                "loaded-$attempt"
            }
        }
        yield()

        firstJob.cancel()
        val siblingResult = sibling.await()
        assertEquals("loaded-2", siblingResult)
        assertEquals("loaded-2", cache.peek("k1"))
        assertFalse(cache.isKnownMiss("k1"))
        assertEquals(2, calls.get())

        val nullResult = cache.getOrLoad("missing") { null }
        assertNull(nullResult)
        assertTrue(cache.isKnownMiss("missing"))
    }

    @Test
    fun byteBudgetEvictsLeastRecentImagesAndClearSeparatesConcurrentOwners() = runTest {
        val cache = CancellationSafeImageCache<String>(maxEntries = 8, maxBytes = 6L) { it.length.toLong() }
        cache.getOrLoad("first") { "one" }
        cache.getOrLoad("second") { "two" }
        assertEquals("one", cache.peek("first"))
        cache.getOrLoad("third") { "abc" }
        assertNull(cache.peek("second"))
        assertEquals("one", cache.peek("first"))
        assertEquals("oversized", cache.getOrLoad("large") { "oversized" })
        assertNull(cache.peek("large"))

        val gate = CompletableDeferred<Unit>()
        val old = async(Dispatchers.Unconfined) { cache.getOrLoad("shared") { gate.await(); "old" } }
        val pending = async(Dispatchers.Unconfined) { cache.getOrLoad("shared") { "stale" } }
        cache.clear()
        assertNull(pending.await())
        assertEquals("new", cache.getOrLoad("shared") { "new" })
        gate.complete(Unit)
        assertNull(old.await())
        assertEquals("new", cache.peek("shared"))
    }

    @Test
    fun safeHttpsImageFetcherEnforcesStrictPublicHttpsAndRasterRules() {
        assertTrue(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://avatars.slack-edge.com/2026-12-01/abc_72.jpg"))
        assertTrue(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://ca.slack-edge.com:443/T1-U1-123-72"))

        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("http://avatars.slack-edge.com/a.jpg"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://localhost/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://127.0.0.1/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://10.0.0.5/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://169.254.169.254/latest/meta-data"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://100.64.0.1/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://172.16.4.2/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://192.168.1.10/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://[::1]/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://[fc00::1]/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://service.internal/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://printer.local/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://user:pass@avatars.slack-edge.com/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://avatars.slack-edge.com:8443/a.png"))
        assertFalse(SafeHttpsImageFetcher.isSafeHttpsImageUrl("https://intranet/a.png"))

        assertTrue(SafeHttpsImageFetcher.isPublicAddress(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))))
        assertFalse(SafeHttpsImageFetcher.isPublicAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))))
        assertFalse(SafeHttpsImageFetcher.isPublicAddress(InetAddress.getByAddress(byteArrayOf(10, 1, 2, 3))))
        assertFalse(SafeHttpsImageFetcher.isPublicAddress(InetAddress.getByAddress(byteArrayOf(100, 64, 1, 1))))
        assertFalse(SafeHttpsImageFetcher.isPublicAddress(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 0, 1))))

        assertTrue(SafeHttpsImageFetcher.isAllowedRasterMime("image/jpeg"))
        assertTrue(SafeHttpsImageFetcher.isAllowedRasterMime("image/png"))
        assertTrue(SafeHttpsImageFetcher.isAllowedRasterMime("image/webp"))
        assertFalse(SafeHttpsImageFetcher.isAllowedRasterMime("image/svg+xml"))
        assertFalse(SafeHttpsImageFetcher.isAllowedRasterMime("text/html"))
    }
}

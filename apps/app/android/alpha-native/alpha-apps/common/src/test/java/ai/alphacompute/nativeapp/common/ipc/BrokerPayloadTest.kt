package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.IAlphaCloudCallback
import ai.alphacompute.ipc.IAlphaRequestCallback
import android.os.ParcelFileDescriptor
import java.io.RandomAccessFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrokerPayloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val binary = BrokerRequestFrame("media", "GET", "/photo", expectsBinary = true)

    private fun descriptor(size: Int): ParcelFileDescriptor {
        val file = tmp.newFile()
        RandomAccessFile(file, "rw").use {
            it.setLength(size.toLong())
            it.seek(size - 1L)
            it.write(0xff)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    @Test
    fun inlineBinaryIsTransferredOnceAndErrorsAndJsonRetainOnlyText() {
        val bytes = ByteArray(AlphaBinderContract.INLINE_BODY_LIMIT_BYTES) { 0xff.toByte() }
        val media = requireNotNull(binary.decodeResponse("media", 200, bytes, null))
        assertSame(bytes, media.bodyBytes)
        assertEquals("", media.bodyJson)
        val json = """{"reason":"not found"}"""
        val error = requireNotNull(binary.decodeResponse("media", 404, json.toByteArray(), null))
        assertEquals(json, error.bodyJson)
        assertNull(error.bodyBytes)
        val text = binary.copy(expectsBinary = false)
        val reply = requireNotNull(text.decodeResponse("media", 200, json.toByteArray(), null))
        assertEquals(json, reply.bodyJson)
        assertNull(reply.bodyBytes)
        val empty = requireNotNull(binary.decodeResponse("media", 204, null, null))
        assertEquals(0, empty.rawBodyBytes().size)
    }

    @Test
    fun descriptorAcceptsTheEntireLimitAndRejectsOverrunsWithoutReturningAPrefix() {
        val limit = AlphaBinderContract.MAX_PFD_BODY_BYTES
        val input = descriptor(limit)
        val fd = input.fileDescriptor
        val result = requireNotNull(binary.decodeResponse("media", 200, null, input))
        assertFalse(fd.valid())
        assertEquals(limit, result.rawBodyBytes().size)
        assertEquals(0xff.toByte(), result.rawBodyBytes().last())
        assertEquals("", result.bodyJson)

        val over = descriptor(limit + 1)
        val overFd = over.fileDescriptor
        assertNull(binary.decodeResponse("media", 200, null, over))
        assertFalse(overFd.valid())
    }

    @Test
    fun wrongCallStatusOversizeInlineAndAmbiguousPayloadsAreRejectedAndClosed() {
        assertNull(binary.decodeResponse("other", 200, byteArrayOf(1), null))
        assertNull(binary.decodeResponse("media", 0, byteArrayOf(1), null))
        val tooLarge = ByteArray(AlphaBinderContract.INLINE_BODY_LIMIT_BYTES + 1)
        assertNull(binary.decodeResponse("media", 200, tooLarge, null))
        for ((id, body) in listOf("other" to null, "media" to byteArrayOf(4), "media" to ByteArray(0))) {
            val input = descriptor(4)
            val fd = input.fileDescriptor
            assertNull(binary.decodeResponse(id, 200, body, input))
            assertFalse(fd.valid())
        }
    }

    private val request = BrokerRequestFrame("cloud", "POST", "/test", bodyJson = "{}")

    @Test
    fun completedAgentCallsDoNotAbortAndRetiredCallsNeverDispatch() = runBlocking {
        val sessions = MutableStateFlow<ResidentSession?>(null)
        val aborted = mutableListOf<String>()
        val success = request.exchangeAgentFrame(5_000, sessions, null, { true }, { aborted.add(it) }) { body, reply ->
            assertArrayEquals("{}".toByteArray(), body.inlineBody())
            reply.onResponse(request.callId, 202, "ok".toByteArray(), null)
        }
        assertEquals("ok", success?.bodyJson)
        val rejected = request.exchangeAgentFrame(5_000, sessions, null, { true }, { aborted.add(it) }) { _, reply ->
            reply.onError(request.callId, "denied", "Denied")
        }
        assertEquals("denied", rejected?.errorCode)
        assertNull(request.exchangeAgentFrame(5_000, sessions, null, { false }, { aborted.add(it) }) { _, _ ->
            throw AssertionError("retired send")
        })
        assertTrue(aborted.isEmpty())
    }

    @Test
    fun agentCancellationTimeoutAndResidentReplacementAbortOnlyThePendingCall() = runBlocking {
        val owner = requireNotNull(ResidentSession.read(
            """{"state":"running","epoch":7,"ownerScope":"${"a".repeat(64)}"}""",
        ))
        for (reason in listOf("cancel", "timeout", "switch")) {
            val sessions = MutableStateFlow<ResidentSession?>(owner)
            val sent = CompletableDeferred<IAlphaRequestCallback>()
            val aborted = mutableListOf<String>()
            val pending = async {
                request.exchangeAgentFrame(
                    if (reason == "timeout") 500 else 5_000, sessions, owner, { true }, { aborted.add(it) },
                ) { _, reply -> sent.complete(reply) }
            }
            val reply = withTimeout(3_000) { sent.await() }
            when (reason) {
                "cancel" -> pending.cancelAndJoin()
                "switch" -> {
                    sessions.value = ResidentSession.read(
                        """{"state":"running","epoch":8,"ownerScope":"${"b".repeat(64)}"}""",
                    )
                    assertNull(withTimeout(3_000) { pending.await() })
                }
                else -> assertNull(withTimeout(3_000) { pending.await() })
            }
            assertEquals(reason, listOf(request.callId), aborted)
            val late = descriptor(4)
            val fd = late.fileDescriptor
            reply.onResponse(request.callId, 200, null, late)
            assertFalse(fd.valid())
            assertEquals(1, aborted.size)
        }
    }

    @Test
    fun platformCloudMatchesIdsAndDoesNotConfuseErrorsWithSuccess() = runBlocking {
        val reply = request.exchangeCloudFrame(5_000, 128, { true }) { payload, callback ->
            assertArrayEquals("{}".toByteArray(), payload.inlineBody())
            assertNull(payload.bodyFd())
            callback.onResponse("cloud", 200, "{}", "ok".toByteArray(), null)
        }
        assertEquals("ok", reply?.bodyJson)
        val failed = request.exchangeCloudFrame(5_000, 128, { true }) { _, callback ->
            callback.onError("cloud", "network", "Unavailable")
        }
        assertEquals(0, failed?.status)
        assertEquals("network", failed?.errorCode)
        assertNull(request.exchangeCloudFrame(5_000, 128, { true }) { _, callback ->
            callback.onError("other", "network", "Unavailable")
        })
        assertNull(request.exchangeCloudFrame(5_000, 128, { true }) { _, callback ->
            callback.onResponse("other", 200, "{}", "wrong".toByteArray(), null)
        })
    }

    @Test
    fun platformCloudRejectsOversizedRequestsAndConsumesDescriptorsWithinEachLimit() = runBlocking {
        assertNull(request.exchangeCloudFrame(5_000, 1, { true }) { _, _ -> throw AssertionError("oversized send") })
        val exact = descriptor(32)
        val accepted = exact.fileDescriptor
        val reply = request.exchangeCloudFrame(5_000, 32, { true }) { _, callback ->
            callback.onResponse("cloud", 200, "{}", null, exact)
        }
        assertEquals(32, reply?.bodyJson?.length)
        assertFalse(accepted.valid())
        val large = descriptor(33)
        val rejected = large.fileDescriptor
        assertNull(request.exchangeCloudFrame(5_000, 32, { true }) { _, callback ->
            callback.onResponse("cloud", 200, "{}", null, large)
        })
        assertFalse(rejected.valid())
    }

    @Test
    fun platformCloudDoesNotDispatchOrReturnAcrossBindingChanges() = runBlocking {
        assertNull(request.exchangeCloudFrame(5_000, 128, { false }) { _, _ -> throw AssertionError("retired send") })
        var active = true
        assertNull(request.exchangeCloudFrame(5_000, 128, { active }) { _, callback ->
            callback.onResponse("cloud", 200, "{}", "old".toByteArray(), null)
            active = false
        })
        val stale = descriptor(32)
        val fd = stale.fileDescriptor
        active = true
        assertNull(request.exchangeCloudFrame(5_000, 128, { active }) { _, callback ->
            active = false
            callback.onResponse("cloud", 200, "{}", null, stale)
        })
        assertFalse(fd.valid())
    }

    @Test
    fun platformCloudCancellationAndTimeoutRejectLateDescriptors() = runBlocking {
        val callback = CompletableDeferred<IAlphaCloudCallback>()
        val pending = async {
            request.exchangeCloudFrame(5_000, 128, { true }) { _, cb -> callback.complete(cb) }
        }
        val saved = withTimeout(5_000) { callback.await() }
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
        val late = descriptor(32)
        val fd = late.fileDescriptor
        saved.onResponse("cloud", 200, "{}", null, late)
        assertFalse(fd.valid())
        assertNull(request.exchangeCloudFrame(0, 128, { true }) { _, _ -> throw AssertionError("expired send") })
        assertNull(request.exchangeCloudFrame(50, 128, { true }) { _, _ -> })
    }
}

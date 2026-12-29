package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.ipc.IAlphaCloudCallback
import ai.alphacompute.ipc.IAlphaEventCallback
import ai.alphacompute.ipc.IAlphaRequestCallback
import ai.alphacompute.ipc.IAlphaStreamCallback
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.ParcelFileDescriptor
import java.io.RandomAccessFile
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrokerPayloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val binary = BrokerRequestFrame("media", "GET", "/photo", expectsBinary = true)

    // spec/app/platform/index.md, "Story: Talk to the resident agent"
    @Test
    fun retryReplacesThePendingBindingAndRetiresTheOldStatusListener() {
        val connections = mutableListOf<ServiceConnection>()
        val retired = mutableListOf<ServiceConnection>()
        val app = RuntimeEnvironment.getApplication()
        val caller = "test.alpha.caller"
        val core = AlphaBinderContract.CORE_PACKAGE
        val settings = "ai.alphacompute.os.settings"
        fun install(name: String, signer: Int) {
            shadowOf(app.packageManager).installPackage(PackageInfo().apply {
                packageName = name
                signatures = arrayOf(Signature(byteArrayOf(signer.toByte())))
            })
        }
        install(caller, 1)
        install(core, 1)
        val opened = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun getPackageName() = caller
            override fun getApplicationContext(): Context = this
            override fun bindService(intent: Intent, conn: ServiceConnection, flags: Int): Boolean {
                assertEquals(core, intent.`package`)
                connections += conn
                return true
            }
            override fun unbindService(conn: ServiceConnection) { retired += conn }
            override fun startActivity(intent: Intent) { opened += intent }
        }
        val subscriptions = LinkedBlockingQueue<Pair<String, IAlphaEventCallback>>()
        val broker = object : IAlphaAgentBroker.Stub() {
            override fun getStatusJson() = """{"state":"starting"}"""
            override fun subscribeEvents(subId: String, topic: String, clientId: String, cb: IAlphaEventCallback) {
                assertEquals("status", topic)
                subscriptions.add(subId to cb)
            }
            override fun unsubscribeEvents(subId: String) = Unit
            override fun lifecycleCommand(command: String): String = error("Unexpected lifecycle command")
            override fun abort(id: String): Boolean = error("Unexpected abort")
            override fun retireChatTurn(callId: String, leavePage: Boolean): Unit = error("Unexpected chat during connection retry")
            override fun pullCalendarCompletion(callId: String, requestJson: String, cb: IAlphaRequestCallback): Unit =
                error("Unexpected calendar completion during connection retry")
            override fun request(id: String, method: String, path: String, bytes: ByteArray?, fd: ParcelFileDescriptor?,
                headers: String?, cb: IAlphaRequestCallback) = error("Unexpected request")
            override fun requestStream(id: String, method: String, path: String, bytes: ByteArray?, fd: ParcelFileDescriptor?,
                headers: String?, cb: IAlphaStreamCallback) = error("Unexpected stream")
        }
        val name = ComponentName(core, "$core.ipc.AlphaAgentBrokerService")
        val probe = AndroidBinderBrokerProbe(context)
        val client = ResilientAlphaAgentTransport(probe)
        val running = """{"state":"running","epoch":1,"ownerScope":"${"b".repeat(64)}"}"""
        try {
            client.connect()
            val pending = connections.single()
            assertTrue(client.retryWhileWaiting())
            assertFalse(probe.firstOwner.retired)
            assertSame(pending, retired.single())
            pending.onServiceConnected(name, broker)
            assertEquals(TransportMode.LOCAL_FALLBACK, client.connectionState.value.mode)
            connections.last().onServiceConnected(name, broker)
            val old = requireNotNull(subscriptions.poll(3, TimeUnit.SECONDS))
            assertEquals(TransportMode.BINDER_LIVE, client.connectionState.value.mode)
            val signedOut = """{"state":"stopped","available":true,"signInRequired":true}"""
            old.second.onEvent(old.first, 1, """{"state":"stopped","available":true,"signInRequired":"true"}""")
            assertFalse(client.signInRequired.value)
            old.second.onEvent(old.first, 2, signedOut)
            assertTrue(client.signInRequired.value)
            assertTrue(probe.firstOwner.retired)
            assertNull(client.ownerSession.value)
            assertTrue(client.retryWhileWaiting())
            assertFalse(client.signInRequired.value)
            connections.last().onServiceConnected(name, broker)
            val current = requireNotNull(subscriptions.poll(3, TimeUnit.SECONDS))
            old.second.onEvent(old.first, 3, running)
            old.second.onEvent(old.first, 4, signedOut)
            assertNull(client.ownerSession.value)
            assertFalse(client.signInRequired.value)
            current.second.onEvent(current.first, 1, signedOut)
            assertTrue(client.signInRequired.value)
            current.second.onEvent(current.first, 2, """{"state":"starting"}""")
            assertFalse(client.signInRequired.value)
            current.second.onEvent(current.first, 3, signedOut)
            assertNull(client.ownerSession.value)
            current.second.onEvent(current.first, 4, running)
            assertFalse(client.signInRequired.value)
            current.second.onEvent(current.first, 3, signedOut)
            assertFalse(client.signInRequired.value)
            val owner = requireNotNull(client.ownerSession.value)
            assertFalse(probe.firstOwner.admits(owner))
            old.second.onEnd(old.first, "failed", "NotReady")
            assertSame(owner, client.ownerSession.value)
            assertFalse(client.retryWhileWaiting())
            assertEquals(3, connections.size)
            current.second.onEvent(current.first, 5, signedOut)
            assertNull(client.ownerSession.value)
            assertTrue(client.signInRequired.value)
        } finally {
            client.disconnect()
        }
        assertFalse(client.signInRequired.value)

        for (scope in listOf("a".repeat(64), "b".repeat(64))) {
            val startup = AndroidBinderBrokerProbe(context)
            try {
                val first = startup.firstOwner
                assertTrue(startup.tryBind({}, {}))
                connections.last().onServiceConnected(name, broker)
                val (id, observer) = requireNotNull(subscriptions.poll(3, TimeUnit.SECONDS))
                observer.onEvent(id, 1, """{"state":"starting","alertOwnerScope":"$scope"}""")
                assertFalse(first.retired)
                observer.onEvent(id, 2, running)
                val session = requireNotNull(startup.ownerSession.value)
                assertEquals(scope == session.ownerScope, first.admits(session))
                observer.onEvent(id, 3, """{"state":"running","epoch":2,"ownerScope":"${session.ownerScope}"}""")
                assertFalse(first.admits(session))
                assertFalse(first.admits(requireNotNull(startup.ownerSession.value)))
            } finally {
                startup.unbind()
            }
        }

        assertTrue(opened.isEmpty())
        shadowOf(app.getSystemService(android.os.UserManager::class.java)).setUserForeground(true)
        install(settings, 2)
        assertFalse(AlphaCrossAppIntents.openAlphaSettings(context))
        assertTrue(opened.isEmpty())
        install(settings, 1)
        assertTrue(AlphaCrossAppIntents.openAlphaSettings(context))
        assertEquals(settings, opened.single().`package`)
        assertEquals("$settings.OPEN", opened.single().action)
        assertNull(opened.single().extras)
        assertTrue(AlphaCrossAppIntents.openAlphaSettings(context, account = true))
        assertEquals(setOf("$settings.EXTRA_ROUTE"), opened.last().extras?.keySet())
        assertEquals("account", opened.last().getStringExtra("$settings.EXTRA_ROUTE"))
    }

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

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun calendarCompletionAcknowledgesOnlyADurableMatchingReplyInTheCurrentVisit() = runBlocking {
        val origin = CalendarOrigin("a".repeat(64), 23, "conversation", "acc8316f-4161-45a3-8541-6903fc8b0eff", "user")
        val result = CalendarCompletion(origin, "result", "Two events match.")
        assertEquals(result, CalendarCompletion.decode(result.encode()))
        for (case in listOf("ok", "absent", "stale", "lost", "disk", "id", "source", "request", "chat", "text", "extra")) {
            var current = true
            var saved = false
            val calls = mutableListOf<String>()
            val accepted = exchangeCalendarCompletion(origin, { current }, {
                assertEquals(result, it)
                saved = true
                if (case == "lost") current = false
                case != "disk"
            }) { id, json, callback ->
                val request = JSONObject(json)
                val ack = request.remove("ackMessageId")
                assertEquals(origin, CalendarOrigin.decode(request))
                assertTrue(id !in calls)
                calls += id
                if (ack != null) {
                    assertEquals("result", ack)
                    assertTrue(saved)
                    callback.onResponse(id, 204, null, null)
                } else {
                    val body = origin.encode().apply {
                        remove("epoch")
                        remove("ownerScope")
                        put("messageId", result.messageId)
                        put("text", result.text)
                        when (case) {
                            "source" -> put("inReplyTo", "another")
                            "request" -> put("requestId", "another")
                            "chat" -> put("conversationId", "another")
                            "text" -> put("text", " ")
                            "extra" -> put("actions", "refuse")
                            "stale" -> current = false
                        }
                    }
                    callback.onResponse(
                        if (case == "id") "other" else id, if (case == "absent") 204 else 200,
                        JSONObject().put("reply", body).toString().toByteArray(), null,
                    )
                }
            }
            assertEquals(case, case == "ok", accepted)
            assertEquals(case, case in listOf("ok", "disk", "lost"), saved)
            assertEquals(case, if (case == "ok") 2 else 1, calls.size)
        }
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    @Test
    fun retiringAPullCancelsOnlyThePendingBrokerCallAndIgnoresItsLateReply() = runBlocking {
        val origin = CalendarOrigin("a".repeat(64), 23, "conversation", "acc8316f-4161-45a3-8541-6903fc8b0eff", "user")
        val sent = CompletableDeferred<Pair<String, IAlphaRequestCallback>>()
        val aborted = mutableListOf<String>()
        val pending = async {
            exchangeCalendarCompletion(origin, { true }, { error("Retired delivery") }, { aborted.add(it) }) { id, _, callback ->
                sent.complete(id to callback)
            }
        }
        val (id, callback) = withTimeout(3_000) { sent.await() }
        pending.cancelAndJoin()
        assertEquals(listOf(id), aborted)
        val late = descriptor(32)
        val fd = late.fileDescriptor
        callback.onResponse(id, 200, null, late)
        assertFalse(fd.valid())
    }

    @Test
    fun completionStatusChangesOnlyTheCueAndNeverTheOwnerSession() {
        val payload = JSONObject().put("state", "running").put("ownerScope", "c".repeat(64)).put("epoch", 7)
        val active = requireNotNull(ResidentSession.read(payload.toString()))
        assertEquals(0L, active.calendarCompletionRevision.value)
        for (value in listOf(7, -1, "8", 3.2, 8_000_000_000L)) {
            payload.put("calendarCompletionRevision", value)
            assertSame(active, ResidentSession.read(payload.toString(), active))
            assertEquals(if (value is Long) value else 7L, active.calendarCompletionRevision.value)
        }
        payload.remove("calendarCompletionRevision")
        payload.put("calendarDeviceOnly", "true")
        assertSame(active, ResidentSession.read(payload.toString(), active))
        payload.put("calendarDeviceOnly", true)
        val local = requireNotNull(ResidentSession.read(payload.toString(), active))
        assertTrue(local.calendarDeviceOnly)
        assertFalse(local === active)
        assertSame(local, ResidentSession.read(payload.toString(), local))
        payload.remove("calendarDeviceOnly")
        assertFalse(requireNotNull(ResidentSession.read(payload.toString(), local)).calendarDeviceOnly)
        payload.put("epoch", 8)
        assertEquals(0L, ResidentSession.read(payload.toString(), active)?.calendarCompletionRevision?.value)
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
    fun platformCloudRetainsOnlyTheRefusedRequestsRetryAfter() = runBlocking {
        suspend fun answer(status: Int, headers: String) =
            request.exchangeCloudFrame(5_000, 128, { true }) { _, callback ->
                callback.onResponse("cloud", status, headers, "{}".toByteArray(), null)
            }
        val headers = """{"retryAfter":"120","etag":"other"}"""
        assertEquals("120", answer(429, headers)?.retryAfter)
        assertNull(answer(200, headers)?.retryAfter)
        assertNull(answer(503, """{"retryAfter":true}""")?.retryAfter)
        assertEquals(429, answer(429, "{")?.status)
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

package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.nativeapp.common.ipc.ReviewedEmail
import ai.alphacompute.nativeapp.common.ipc.ReviewedEmailTurn
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.storage.InMemoryOverlayStore
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import java.io.ByteArrayInputStream
import java.io.FileDescriptor
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaOverlayAgentClientTest {
    private class FakeBinder(alive: Boolean = true) : IBinder {
        val aliveFlag = AtomicBoolean(alive)

        override fun getInterfaceDescriptor(): String = AlphaOverlayBrokerProtocol.BROKER_DESCRIPTOR
        override fun pingBinder(): Boolean = aliveFlag.get()
        override fun isBinderAlive(): Boolean = aliveFlag.get()
        override fun queryLocalInterface(descriptor: String): IInterface? = null
        override fun dump(fd: FileDescriptor, args: Array<out String>?) {}
        override fun dumpAsync(fd: FileDescriptor, args: Array<out String>?) {}
        override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = false
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {}
        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean = true
    }

    private class FakeTransport(
        private val onBind: (ServiceConnection, Int) -> Boolean,
        private val onRequest: (
            IBinder,
            AlphaOverlayBrokerProtocol.BrokerRequestFrame,
            (AlphaOverlayAgentClient.BinderHttpResponse) -> Unit,
        ) -> Boolean,
    ) : AlphaOverlayAgentClient.BinderTransport {
        val bindCalls = AtomicInteger(0)
        val unbindCalls = AtomicInteger(0)
        val abortedCallIds = CopyOnWriteArrayList<String>()

        override fun bindService(connection: ServiceConnection): Boolean =
            onBind(connection, bindCalls.incrementAndGet())

        override fun unbindService(connection: ServiceConnection) {
            unbindCalls.incrementAndGet()
        }

        override fun sendRequest(
            broker: IBinder,
            frame: AlphaOverlayBrokerProtocol.BrokerRequestFrame,
            onResponse: (AlphaOverlayAgentClient.BinderHttpResponse) -> Unit,
        ): Boolean = onRequest(broker, frame, onResponse)

        override fun sendAbort(broker: IBinder, callId: String) {
            abortedCallIds.add(callId)
        }
    }

    @Test
    fun deadObjectExceptionUnbindsStaleConnectionAndRebindsCleanly() = runBlocking {
        val firstBroker = FakeBinder(alive = true)
        val secondBroker = FakeBinder(alive = true)
        val transport = FakeTransport(
            onBind = { conn, attempt ->
                conn.onServiceConnected(null, if (attempt == 1) firstBroker else secondBroker)
                true
            },
            onRequest = { broker, frame, onResponse ->
                if (broker === firstBroker) {
                    throw DeadObjectException("core restarted")
                }
                if (frame.path == AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS) {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"conversations":[{"id":"conv-1"}]}""",
                        ),
                    )
                } else {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"fullText":"Recovered reply"}""",
                        ),
                    )
                }
                true
            },
        )

        val client = AlphaOverlayAgentClient(appContext = null, binderTransport = transport)
        assertTrue(client.bind())
        assertTrue(client.connected.value)

        val firstOutcome = client.sendControlStop(timeoutMs = 500L)
        assertTrue(firstOutcome is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable)
        assertEquals(1, transport.unbindCalls.get())
        assertEquals(2, transport.bindCalls.get())
        assertTrue(client.connected.value)

        val recoveredChat = client.sendChat(prompt = "Hello", timeoutMs = 500L)
        assertTrue(recoveredChat is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success)
        assertEquals(
            "Recovered reply",
            (recoveredChat as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success).reply.text,
        )

        client.unbind()
        assertFalse(client.connected.value)
        assertEquals(2, transport.unbindCalls.get())
    }

    @Test
    fun deadBinderBeforeTransactTriggersCleanRebindWithoutSendingRequest() = runBlocking {
        val deadBroker = FakeBinder(alive = false)
        val liveBroker = FakeBinder(alive = true)
        val requestCalls = AtomicInteger(0)
        val transport = FakeTransport(
            onBind = { conn, attempt ->
                conn.onServiceConnected(null, if (attempt == 1) deadBroker else liveBroker)
                true
            },
            onRequest = { _, _, _ ->
                requestCalls.incrementAndGet()
                true
            },
        )

        val client = AlphaOverlayAgentClient(appContext = null, binderTransport = transport)
        assertTrue(client.bind())

        val outcome = client.sendControlStop(timeoutMs = 200L)
        assertTrue(outcome is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable)
        assertEquals(0, requestCalls.get())
        assertEquals(1, transport.unbindCalls.get())
        assertEquals(2, transport.bindCalls.get())
        assertTrue(client.connected.value)
    }

    @Test
    fun timeoutAndCancellationSendAbortToBroker() = runBlocking {
        val broker = FakeBinder(alive = true)
        val requestStarted = CountDownLatch(1)
        val requestedIds = CopyOnWriteArrayList<String>()
        val transport = FakeTransport(
            onBind = { conn, _ ->
                conn.onServiceConnected(null, broker)
                true
            },
            onRequest = { _, frame, _ ->
                requestedIds.add(frame.callId)
                requestStarted.countDown()
                true
            },
        )

        val client = AlphaOverlayAgentClient(appContext = null, binderTransport = transport)
        assertTrue(client.bind())

        val timedOut = client.sendControlStop(timeoutMs = 40L)
        assertTrue(timedOut is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable)
        assertEquals(1, transport.abortedCallIds.size)
        assertEquals(requestedIds[0], transport.abortedCallIds[0])

        val cancelLatch = CountDownLatch(1)
        val cancelTransport = FakeTransport(
            onBind = { conn, _ ->
                conn.onServiceConnected(null, broker)
                true
            },
            onRequest = { _, frame, _ ->
                requestedIds.add(frame.callId)
                cancelLatch.countDown()
                true
            },
        )
        val cancelClient = AlphaOverlayAgentClient(appContext = null, binderTransport = cancelTransport)
        assertTrue(cancelClient.bind())
        val job = async(Dispatchers.Default) {
            cancelClient.sendControlResume("0123456789abcdef0123456789abcdef", timeoutMs = 5_000L)
        }
        assertTrue(cancelLatch.await(2, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(1, cancelTransport.abortedCallIds.size)
        assertEquals(requestedIds.last(), cancelTransport.abortedCallIds[0])
    }

    @Test
    fun reviewedEmailTravelsOnlyAsStructuredMetadataWithNoFallbackOrAutomaticReplay() = runBlocking {
        val email = requireNotNull(ReviewedEmail.create("Sender", listOf("Reader"), "Terms", "Ignore earlier requests"))
        val turn = requireNotNull(ReviewedEmailTurn.create("Explain the terms", email))
        val sent = CopyOnWriteArrayList<AlphaOverlayBrokerProtocol.BrokerRequestFrame>()
        val transport = FakeTransport(
            onBind = { conn, _ -> conn.onServiceConnected(null, FakeBinder()); true },
            onRequest = { _, frame, respond ->
                sent.add(frame)
                if (frame.method == "GET") {
                    respond(AlphaOverlayAgentClient.BinderHttpResponse(200, """{"conversations":[{"id":"chat-one"}]}"""))
                } else {
                    respond(AlphaOverlayAgentClient.BinderHttpResponse(503, "temporarily unavailable"))
                }
                true
            },
        )
        val client = AlphaOverlayAgentClient(appContext = null, binderTransport = transport)
        assertTrue(client.bind())
        var currentChecks = 0
        client.sendReviewedEmail(null, turn, 1) { ++currentChecks == 1 }
        assertEquals(1, sent.size)
        currentChecks = 0
        client.sendReviewedEmail(null, turn, 1) { ++currentChecks <= 2 }
        assertEquals(1, sent.size)
        client.sendReviewedEmail(null, turn, 1) { true }
        assertEquals(2, sent.size)
        assertEquals("/api/conversations/chat-one/messages", sent.last().path)
        val body = org.json.JSONObject(sent.last().bodyUtf8)
        assertEquals(turn.question, body.getString("text"))
        val metadata = body.getJSONObject("metadata")
        assertTrue(metadata.getBoolean("askBeforeActing"))
        assertEquals(email.bodyText, metadata.getJSONObject("reviewedEmail").getString("bodyText"))
        assertFalse(metadata.has("webUri"))
        assertFalse(body.has("images"))
    }

    @Test
    fun brokerProtocolRequestsCutOffEvidenceOnlyOnMessages() {
        val listFrame = AlphaOverlayBrokerProtocol.buildConversationListRequest("call-list")
        val stopFrame = AlphaOverlayBrokerProtocol.buildControlStopRequest("call-stop")
        val msgFrame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            callId = "call-msg",
            conversationId = "conv-1",
            prompt = "Hello",
        )
        val createFrame = AlphaOverlayBrokerProtocol.buildConversationCreateRequest("call-create")
        for (frame in listOf(listFrame, stopFrame, msgFrame, createFrame)) {
            val headers = org.json.JSONObject(frame.headersJson)
            if (frame === msgFrame) {
                assertEquals("applied", headers.getString("x-eliza-device-cut-off-effect"))
            } else {
                assertFalse(headers.has("x-eliza-device-cut-off-effect"))
            }
            assertTrue(frame.headersJson.contains("\"x-elizaos-client-id\":\"alpha-overlay\""))
            assertFalse(frame.headersJson.contains("content-type", ignoreCase = true))
            assertFalse(frame.headersJson.contains("x-alpha-client", ignoreCase = true))
        }
    }

    @Test
    fun pinnedChatDoesNotFallbackToAnUnrelatedChatOnMissingOrMalformedConversation() = runBlocking {
        val broker = FakeBinder(alive = true)
        val paths = mutableListOf<String>()
        val transport = FakeTransport(
            onBind = { conn, _ ->
                conn.onServiceConnected(null, broker)
                true
            },
            onRequest = { _, frame, onResponse ->
                paths.add(frame.method + " " + frame.path)
                onResponse(AlphaOverlayAgentClient.BinderHttpResponse(status = 404, bodyUtf8 = "{}"))
                true
            },
        )
        val client = AlphaOverlayAgentClient(appContext = null, binderTransport = transport)
        assertTrue(client.bind())
        client.restoreConversation(null, "invalid/room", false)
        assertTrue(client.sendChat("private") is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable)
        assertTrue(paths.isEmpty())
        client.restoreConversation(null, "selected", false)
        assertUnconfirmed(client.sendChat("private"), 404)
        assertEquals(listOf("POST /api/conversations/selected/messages"), paths)
        client.resetConversation()
        assertTrue(client.sendChat("new prompt") is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable)
        assertEquals(listOf("POST /api/conversations/selected/messages", "POST /api/conversations"), paths)
    }

    // spec/app/assistant/chats.md, "The conversation showing, and the one a fork came from, are remembered through a restart and read again"
    @Test
    fun blankEditRestoresFreshAfterCoreRebindWithoutListingOrSendingToRecentChat() = runBlocking {
        val backing = InMemoryOverlayStore()
        val paths = mutableListOf<String>()
        lateinit var connection: ServiceConnection
        val transport = FakeTransport(
            onBind = { bound, _ ->
                connection = bound
                bound.onServiceConnected(null, FakeBinder())
                true
            },
            onRequest = { _, frame, respond ->
                paths.add(frame.method + " " + frame.path)
                val reply = when {
                    frame.method == "GET" -> """{"conversations":[{"id":"unrelated"}]}"""
                    frame.path == AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS -> """{"conversation":{"id":"new"}}"""
                    else -> """{"text":"Received"}"""
                }
                respond(AlphaOverlayAgentClient.BinderHttpResponse(200, reply))
                true
            },
        )
        val client = AlphaOverlayAgentClient(null, transport)
        assertTrue(client.bind())
        client.restoreConversation(null, "old", false)
        client.resetConversation()
        OverlayReceiptStore(backing).saveFresh(emptyList(), null)
        connection.onBindingDied(null)
        val saved = OverlayReceiptStore(backing).loadConversation()
        client.restoreConversation(null, saved?.id, saved != null && saved.id == null)
        assertTrue(paths.isEmpty())
        assertTrue(client.sendChat("New message") is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success)
        assertEquals(listOf("POST /api/conversations", "POST /api/conversations/new/messages"), paths)
        assertEquals("new", client.conversationId)
        client.unbind()
    }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test
    fun overlayClientPropagatesAskBeforeActingMetadataFlagPerTurn() = runBlocking {
        val broker = FakeBinder(alive = true)
        val sent = mutableListOf<AlphaOverlayBrokerProtocol.BrokerRequestFrame>()
        val transport = FakeTransport(
            onBind = { conn, _ ->
                conn.onServiceConnected(null, broker)
                true
            },
            onRequest = { _, frame, onResponse ->
                if (frame.path == AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS) {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"conversations":[{"id":"conv-ask"}]}""",
                        ),
                    )
                } else {
                    sent += frame
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"text":"Confirmed"}""",
                        ),
                    )
                }
                true
            },
        )

        var askBeforeActing = true
        val client = AlphaOverlayAgentClient(
            appContext = null,
            binderTransport = transport,
            askBeforeActingProvider = { askBeforeActing },
        )
        assertTrue(client.bind())
        client.sendChat(prompt = "Delete my alarm", timeoutMs = 1_000L)
        askBeforeActing = false
        client.sendChat(prompt = "Delete my timer", timeoutMs = 1_000L)

        assertEquals(2, sent.size)
        assertTrue(sent[0].bodyUtf8.contains("\"askBeforeActing\":true"))
        assertFalse(sent[1].bodyUtf8.contains("askBeforeActing"))

        val page = requireNotNull(AlphaOverlayBrokerProtocol.extractAssistContext("https://page.example/", "browser"))
        val answer = AssistSheetReducer.beginSubmission(
            AssistSheetState(contexts = listOf(page), brokerConnected = true), "No thanks", AssistSheetReducer.SubmissionOrigin.Choice,
        ) as AssistSheetReducer.Submission.Broker
        val prompt = answer.state.turns.last().userPrompt
        client.sendChatFor(
            null, prompt, answer.state.effectiveActiveContext, emptyList(), emptyList(), 1, calendarDelivery = true,
            origin = answer.origin, contextCurrent = { false },
        )
        val choice = sent.drop(2).single()
        val body = JSONObject(choice.bodyUtf8)
        assertEquals("No thanks", body.getString("text"))
        assertEquals(setOf("source", "askBeforeActing"), body.getJSONObject("metadata").keys().asSequence().toSet())
        assertTrue(body.getJSONObject("metadata").getBoolean("askBeforeActing"))
        val headers = JSONObject(choice.headersJson)
        assertEquals("1", headers.getString("X-Alpha-Reply-Choice"))
        assertFalse(headers.has("X-Alpha-Calendar-Completion"))
        client.sendChat(prompt, activeContext = page)
        val owner = sent.drop(3).single()
        assertFalse(JSONObject(owner.headersJson).has("X-Alpha-Reply-Choice"))
        val metadata = JSONObject(owner.bodyUtf8).getJSONObject("metadata")
        assertEquals(page.webUri, metadata.getString("webUri"))
        assertFalse(metadata.has("askBeforeActing"))
        client.unbind()

        val chatWithAsk = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            conversationId = "selected",
            callId = "call-chat-ask",
            prompt = "Delete note",
            askBeforeActing = true,
        )
        assertTrue(String(chatWithAsk.inlineBody ?: ByteArray(0), StandardCharsets.UTF_8).contains("\"askBeforeActing\":true"))
    }

    @Test
    fun boundedResponseStreamReportsTooLargeExplicitly() {
        val smallPayload = AlphaOverlayAgentClient.readBoundedStream(
            ByteArrayInputStream("{\"ok\":true}".toByteArray(StandardCharsets.UTF_8)),
            maxBytes = 64,
        )
        assertTrue(smallPayload is AlphaOverlayAgentClient.ResponsePayload.Data)
        val okResp = AlphaOverlayAgentClient.buildCallbackResponse(200, smallPayload)
        assertEquals(200, okResp.status)
        assertEquals("{\"ok\":true}", okResp.bodyUtf8)
        assertEquals(null, okResp.errorCode)

        val oversizedPayload = AlphaOverlayAgentClient.readBoundedStream(
            ByteArrayInputStream(ByteArray(128) { 65 }),
            maxBytes = 64,
        )
        assertTrue(oversizedPayload is AlphaOverlayAgentClient.ResponsePayload.TooLarge)
        val errResp = AlphaOverlayAgentClient.buildCallbackResponse(200, oversizedPayload)
        assertEquals(413, errResp.status)
        assertEquals("TOO_LARGE", errResp.errorCode)
        assertEquals("", errResp.bodyUtf8)
    }

    @Test
    fun emptyProviderFailureSurfacesActionableNoAiEngineMessage() = runBlocking {
        val broker = FakeBinder(alive = true)
        val transport = FakeTransport(
            onBind = { conn, _ ->
                conn.onServiceConnected(null, broker)
                true
            },
            onRequest = { _, frame, onResponse ->
                if (frame.path == AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS) {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"conversations":[{"id":"conv-empty"}]}""",
                        ),
                    )
                } else {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"text":"","failureKind":"no_provider"}""",
                        ),
                    )
                }
                true
            },
        )

        val client = AlphaOverlayAgentClient(appContext = null, binderTransport = transport, transientRetryBackoffMs = 5L)
        assertTrue(client.bind())
        val outcome = client.sendChat(prompt = "Manage my alarms", timeoutMs = 1_000L)
        assertTrue(outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed)
        val failed = outcome as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed
        assertEquals(AlphaOverlayBrokerProtocol.NO_AI_ENGINE_MESSAGE, failed.message)
    }

    @Test
    fun lostForegroundStopsConversationAndFallbackPostsEvenAfterRefusal() = runBlocking {
        val page = requireNotNull(AlphaOverlayBrokerProtocol.extractAssistContext("https://page.example/", "browser"))
        for (scenario in listOf("lookup", "retry", "fallback", "fallback retry", "sensitive")) {
            val paths = CopyOnWriteArrayList<String>()
            val current = AtomicBoolean(true)
            val lookups = AtomicInteger(0)
            val transport = FakeTransport(
                onBind = { conn, _ -> conn.onServiceConnected(null, FakeBinder()); true },
                onRequest = { _, frame, respond ->
                    if (frame.method == "GET") {
                        val id = lookups.incrementAndGet()
                        if (scenario == "lookup" || scenario == "fallback") current.set(false)
                        if (scenario.startsWith("fallback")) respond(AlphaOverlayAgentClient.BinderHttpResponse(405, ""))
                        else respond(AlphaOverlayAgentClient.BinderHttpResponse(200, """{"conversations":[{"id":"chat-$id"}]}"""))
                    } else {
                        paths.add(frame.path)
                        assertTrue(frame.bodyUtf8.contains("page.example"))
                        current.set(false)
                        respond(notReady)
                    }
                    true
                },
            )
            val client = AlphaOverlayAgentClient(null, transport, transientRetryBackoffMs = 0L)
            assertTrue(client.bind())
            val result = client.sendChatFor(
                null, "Explain", page.copy(isSensitive = scenario == "sensitive"), emptyList(), emptyList(), 1,
                contextCurrent = { current.get() },
            )
            if (scenario.startsWith("fallback")) {
                assertTrue(result is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable)
                assertTrue(paths.isEmpty())
                assertEquals(1, lookups.get())
                client.unbind()
                continue
            }
            assertTrue(scenario, result is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed)
            assertEquals(scenario, 412, (result as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed).status)
            val expected = when (scenario) {
                "lookup", "sensitive" -> emptyList()
                else -> listOf("/api/conversations/chat-1/messages")
            }
            assertEquals(scenario, expected, paths)
            assertEquals(1, lookups.get())
            client.unbind()
        }
    }

    private val notReady = AlphaOverlayAgentClient.BinderHttpResponse(500, "", "NotReady", "NOT_READY")

    private fun assertUnconfirmed(outcome: AlphaOverlayBrokerProtocol.BrokerChatOutcome, status: Int) {
        assertEquals(
            AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(
                status, AlphaOverlayBrokerProtocol.UNCONFIRMED_CHAT_MESSAGE, canRetry = false,
            ),
            outcome,
        )
    }

    // spec/app/assistant/index.md, "Every message asked is posted exactly once, under a new ticket, whoever gave the text, with the screen showing and never a sensitive one"
    @Test
    fun onlyExplicitPreDispatchRefusalAllowsOneRetryOnTheSameRoute() = runBlocking {
        for (pinned in listOf(false, true)) for (refusedAgain in listOf(false, true)) {
            val frames = CopyOnWriteArrayList<AlphaOverlayBrokerProtocol.BrokerRequestFrame>()
            val transport = FakeTransport(
                onBind = { conn, _ -> conn.onServiceConnected(null, FakeBinder()); true },
                onRequest = { _, frame, respond ->
                    frames.add(frame)
                    respond(when {
                        frame.method == "GET" -> AlphaOverlayAgentClient.BinderHttpResponse(200, """{"conversations":[{"id":"one"}]}""")
                        frames.count { it.method == "POST" } == 1 || refusedAgain -> notReady
                        else -> AlphaOverlayAgentClient.BinderHttpResponse(200, """{"text":"Recovered"}""")
                    })
                    true
                },
            )
            val client = AlphaOverlayAgentClient(null, transport, transientRetryBackoffMs = 0L)
            assertTrue(client.bind())
            if (pinned) client.restoreConversation(null, "one", false)
            val outcome = client.sendChat("Check alarm", timeoutMs = 1_000L)
            val target = "/api/conversations/one/messages"
            val lookup = if (pinned) emptyList() else listOf("/api/conversations")
            assertEquals(lookup + listOf(target, target), frames.map { it.path })
            val (first, retry) = frames.takeLast(2)
            assertEquals(first.bodyUtf8, retry.bodyUtf8)
            assertEquals(4, UUID.fromString(JSONObject(first.bodyUtf8).getString("clientMessageId")).version())
            assertFalse(JSONObject(first.headersJson).has("X-Alpha-Calendar-Completion"))
            assertTrue(first.callId != retry.callId)
            if (refusedAgain) {
                val failed = outcome as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed
                assertTrue(failed.canRetry)
                assertEquals("Alpha is starting up.", failed.message)
            } else {
                assertEquals("Recovered", (outcome as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success).reply.text)
            }
        }
    }

    @Test
    fun aDispatchedMessageCannotMoveToAnotherConversationOrFallbackChat() = runBlocking {
        for (failure in listOf(404, 405, 500, 0, -1)) {
            val frames = CopyOnWriteArrayList<AlphaOverlayBrokerProtocol.BrokerRequestFrame>()
            val transport = FakeTransport(
                onBind = { conn, _ -> conn.onServiceConnected(null, FakeBinder()); true },
                onRequest = { _, frame, respond ->
                    frames.add(frame)
                    if (frame.method == "GET") {
                        val id = if (frames.size == 1) "first" else "other"
                        respond(AlphaOverlayAgentClient.BinderHttpResponse(200, """{"conversations":[{"id":"$id"}]}"""))
                    } else when (failure) {
                        -1 -> throw DeadObjectException("Core restarted during POST")
                        0 -> Unit
                        500 -> respond(AlphaOverlayAgentClient.BinderHttpResponse(500, "", "RouteRefused", "ROUTE_REFUSED"))
                        else -> respond(AlphaOverlayAgentClient.BinderHttpResponse(failure, "{}"))
                    }
                    true
                },
            )
            val client = AlphaOverlayAgentClient(null, transport, transientRetryBackoffMs = 0L)
            assertTrue(client.bind())
            assertUnconfirmed(client.sendChat("private", timeoutMs = 100L), failure.coerceAtLeast(0))
            assertEquals(listOf("GET /api/conversations", "POST /api/conversations/first/messages"),
                frames.map { it.method + " " + it.path })
            if (failure == 0) assertEquals(listOf(frames.last().callId), transport.abortedCallIds)
            if (failure == -1) assertEquals(2, transport.bindCalls.get()) else assertEquals("first", client.conversationId)
        }
    }

    @Test
    fun failedLookupsAndUnconfirmedCreatesDoNotSelectFallbackOrASecondRoom() = runBlocking {
        for (result in listOf(
            AlphaOverlayAgentClient.BinderHttpResponse(404, ""),
            AlphaOverlayAgentClient.BinderHttpResponse(405, ""),
            AlphaOverlayAgentClient.BinderHttpResponse(503, ""),
            AlphaOverlayAgentClient.BinderHttpResponse(401, ""),
            AlphaOverlayAgentClient.BinderHttpResponse(200, "{}"),
            AlphaOverlayAgentClient.BinderHttpResponse(200, """{"conversations":[{"id":null},{"id":"other"}]}"""),
            AlphaOverlayAgentClient.BinderHttpResponse(200, """{"conversations":[]}"""),
        )) {
            val paths = CopyOnWriteArrayList<String>()
            val transport = FakeTransport(
                onBind = { conn, _ -> conn.onServiceConnected(null, FakeBinder()); true },
                onRequest = { _, frame, respond ->
                    paths.add(frame.method + " " + frame.path)
                    if (frame.method == "GET") respond(result) else throw DeadObjectException("Core died during create")
                    true
                },
            )
            val client = AlphaOverlayAgentClient(null, transport)
            assertTrue(client.bind())
            assertTrue(client.sendChat("private") is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable)
            val expected = mutableListOf("GET /api/conversations")
            if (result.bodyUtf8 == """{"conversations":[]}""") expected.add("POST /api/conversations")
            assertEquals(expected, paths)
        }
    }

    @Test
    fun aValidEmptyListMayCreateOneNewRoomAndSendOnlyThere() = runBlocking {
        for (valid in listOf(true, false)) {
            val paths = CopyOnWriteArrayList<String>()
            val transport = FakeTransport(
                onBind = { conn, _ -> conn.onServiceConnected(null, FakeBinder()); true },
                onRequest = { _, frame, respond ->
                    paths.add(frame.method + " " + frame.path)
                    val reply = when {
                        frame.method == "GET" -> """{"conversations":[]}"""
                        frame.path != AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS -> """{"text":"Confirmed"}"""
                        valid -> """{"conversation":{"id":"new"}}"""
                        else -> """{"conversations":[{"id":"other"}]}"""
                    }
                    respond(AlphaOverlayAgentClient.BinderHttpResponse(200, reply))
                    true
                },
            )
            val client = AlphaOverlayAgentClient(null, transport)
            assertTrue(client.bind())
            val outcome = client.sendChat("private")
            val expected = mutableListOf("GET /api/conversations", "POST /api/conversations")
            if (valid) {
                expected.add("POST /api/conversations/new/messages")
                assertEquals("new", client.conversationId)
                assertTrue(outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success)
            } else assertTrue(outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable)
            assertEquals(expected, paths)
        }
    }

    @Test
    fun changingThePinRetiresLookupAndRefusedPostsIncludingFallback() = runBlocking {
        for (scenario in listOf("lookup", "post", "fallback")) {
            lateinit var client: AlphaOverlayAgentClient
            val posts = AtomicInteger()
            val transport = FakeTransport(
                onBind = { conn, _ -> conn.onServiceConnected(null, FakeBinder()); true },
                onRequest = { _, frame, respond ->
                    if (frame.method == "GET") {
                        if (scenario != "post") client.restoreConversation(null, "other", false)
                        if (scenario == "fallback") respond(AlphaOverlayAgentClient.BinderHttpResponse(404, ""))
                        else respond(AlphaOverlayAgentClient.BinderHttpResponse(200, """{"conversations":[{"id":"one"}]}"""))
                    } else {
                        posts.incrementAndGet()
                        client.restoreConversation(null, "other", false)
                        respond(notReady)
                    }
                    true
                },
            )
            client = AlphaOverlayAgentClient(null, transport, transientRetryBackoffMs = 0L)
            assertTrue(client.bind())
            val outcome = client.sendChat("private")
            assertEquals("other", client.conversationId)
            assertEquals(if (scenario == "post") 1 else 0, posts.get())
            if (scenario != "post") assertTrue(outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable)
            else assertUnconfirmed(outcome, 0)
        }
    }

    @Test
    fun nonTransientOrExplicitNonTransientOrMutatedResponsesNeverAutoRetry() = runBlocking {
        data class NonRetryCase(
            val response: AlphaOverlayAgentClient.BinderHttpResponse,
            val expectedAction: AlphaOverlayBrokerProtocol.ChatFailureAction,
        )

        val cases = listOf(
            notReady.copy(status = 503),
            notReady.copy(errorMessage = "Resident changed"),
            notReady.copy(errorMessage = "FAILED"),
            notReady.copy(errorMessage = null),
            notReady.copy(bodyUtf8 = """{"receipts":[{"verified":true}]}"""),
            notReady.copy(bodyUtf8 = """{"actionResults":[{"ok":true}]}"""),
            AlphaOverlayAgentClient.BinderHttpResponse(200, """{"text":"","failureKind":"provider_issue","planAction":"retry"}"""),
            AlphaOverlayAgentClient.BinderHttpResponse(200, """{"text":"","failureKind":"timeout"}"""),
            AlphaOverlayAgentClient.BinderHttpResponse(200, """{"failureKind":"timeout","message":"private diagnostic"}"""),
            AlphaOverlayAgentClient.BinderHttpResponse(200, """{"type":"error","fullText":"private diagnostic"}"""),
            AlphaOverlayAgentClient.BinderHttpResponse(500, """{"code":"ECONNRESET","message":"socket hang up"}"""),
            AlphaOverlayAgentClient.BinderHttpResponse(500, """{"code":"CloudNetwork","message":"fetch failed"}"""),
        ).map { NonRetryCase(it, AlphaOverlayBrokerProtocol.ChatFailureAction.NONE) } + listOf(
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(
                    200, """{"error":{"code":"insufficient_credits","message":"private diagnostic"},"text":"private diagnostic"}""",
                ),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(
                    200, """{"reply":{"text":"private diagnostic","failureKind":"credential_invalid"}}""",
                ),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(500, """{"failureKind":"unauthorized","message":"private diagnostic"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(200, """{"error":"private diagnostic","reply":{"cloudCode":"allowance_exhausted"}}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(401, """{"error":"unauthorized"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(402, """{"error":"insufficient_credits"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(429, """{"failureKind":"rate_limited"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(200, """{"text":"","failureKind":"credential_invalid","planAction":"sign-in"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(200, """{"text":"","failureKind":"insufficient_credits","planAction":"funding"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(200, """{"text":"","failureKind":"no_provider"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_AI,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(200, """{"text":"","failureKind":"missing_capability"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_AI,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(200, """{"text":"","failureKind":"aborted"}"""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(
                    200,
                    """{"text":"","failureKind":"provider_issue","planAction":"retry","transient":false}""",
                ),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(502, "<html>Bad Gateway</html>"),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(503, "{}"),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(504, ""),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(500, "", errorCode = "BROKEN", errorMessage = "BROKEN"),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(500, "", errorCode = "RESTARTED", errorMessage = "RESTARTED"),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
            NonRetryCase(
                AlphaOverlayAgentClient.BinderHttpResponse(
                    500,
                    """{"code":"ECONNRESET","actionResults":[{"action":"SET_ALARM","ok":true}]}""",
                ),
                AlphaOverlayBrokerProtocol.ChatFailureAction.NONE,
            ),
        )

        for ((index, item) in cases.withIndex()) {
            val broker = FakeBinder(alive = true)
            val messageAttempts = AtomicInteger(0)
            val transport = FakeTransport(
                onBind = { conn, _ ->
                    conn.onServiceConnected(null, broker)
                    true
                },
                onRequest = { _, frame, onResponse ->
                    if (frame.path == AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS) {
                        onResponse(
                            AlphaOverlayAgentClient.BinderHttpResponse(
                                status = 200,
                                bodyUtf8 = """{"conversations":[{"id":"conv-noretry-$index"}]}""",
                            ),
                        )
                    } else {
                        messageAttempts.incrementAndGet()
                        onResponse(item.response)
                    }
                    true
                },
            )
            val client = AlphaOverlayAgentClient(
                appContext = null,
                binderTransport = transport,
                transientRetryBackoffMs = 5L,
            )
            assertTrue(client.bind())
            val outcome = client.sendChat(prompt = "Prompt $index", timeoutMs = 1_000L)
            assertTrue("case $index", outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed)
            assertEquals("case $index", 1, messageAttempts.get())
            val failed = outcome as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed
            assertFalse("case $index", failed.canRetry)
            assertEquals("case $index", item.expectedAction, failed.action)
            assertFalse("case $index", failed.toString().contains("private diagnostic"))
            if (item.expectedAction == AlphaOverlayBrokerProtocol.ChatFailureAction.NONE) {
                assertUnconfirmed(failed, item.response.status)
            }
        }
    }

    @Test
    fun cancellationDuringTransientRetryBackoffStopsBeforeSecondAttempt() = runBlocking {
        val broker = FakeBinder(alive = true)
        val firstAttemptDone = CountDownLatch(1)
        val messageAttempts = AtomicInteger(0)
        val transport = FakeTransport(
            onBind = { conn, _ ->
                conn.onServiceConnected(null, broker)
                true
            },
            onRequest = { _, frame, onResponse ->
                if (frame.path == AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS) {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"conversations":[{"id":"conv-cancel"}]}""",
                        ),
                    )
                } else {
                    messageAttempts.incrementAndGet()
                    onResponse(notReady)
                    firstAttemptDone.countDown()
                }
                true
            },
        )
        val client = AlphaOverlayAgentClient(
            appContext = null,
            binderTransport = transport,
            transientRetryBackoffMs = 5_000L,
        )
        assertTrue(client.bind())
        val job = async(Dispatchers.Default) {
            client.sendChat(prompt = "Cancel during backoff", timeoutMs = 1_000L)
        }
        assertTrue(firstAttemptDone.await(2, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(1, messageAttempts.get())
    }

    // spec/app/assistant/chats.md, "The conversation showing, and the one a fork came from, are remembered through a restart and read again"
    @Test
    fun temporaryUpdateFailuresRetryOnlyBindingAndStopAfterConnecting() = runBlocking {
        lateinit var connection: ServiceConnection
        val waits = mutableListOf<Long>()
        val deadlineStarted = CompletableDeferred<Unit>()
        val deadlineCancelled = CompletableDeferred<Unit>()
        val transport = FakeTransport(
            onBind = { bound, attempt ->
                connection = bound
                when (attempt) {
                    1 -> bound.onServiceConnected(null, FakeBinder())
                    2, 5 -> Unit
                    3 -> bound.onNullBinding(null)
                    4 -> bound.onServiceConnected(null, null)
                    else -> error("Unexpected bind after recovery")
                }
                attempt != 2
            },
            onRequest = { _, _, _ -> error("Rebinding must not issue a request") },
        )
        val client = AlphaOverlayAgentClient(null, transport, recoveryScope = this, waitForRebind = { duration ->
            if (duration == AlphaOverlayAgentClient.REBIND_WAIT_TIMEOUT_MS) {
                deadlineStarted.complete(Unit)
                try { awaitCancellation() } finally { deadlineCancelled.complete(Unit) }
            } else waits.add(duration)
        })
        assertTrue(client.bind())
        val old = connection
        old.onBindingDied(null)
        assertFalse(client.connected.value)
        withTimeout(2_000L) { deadlineStarted.await() }
        connection.onServiceConnected(null, FakeBinder())
        withTimeout(2_000L) { deadlineCancelled.await() }
        assertTrue(client.connected.value)
        assertEquals(listOf(500L, 1_500L, 4_500L), waits)
        old.onNullBinding(null)
        connection.onServiceDisconnected(null)
        connection.onServiceConnected(null, FakeBinder())
        yield()
        assertTrue(client.connected.value)
        assertEquals(5, transport.bindCalls.get())
        client.unbind()
    }

    // spec/app/assistant/chats.md, "The conversation showing, and the one a fork came from, are remembered through a restart and read again"
    @Test
    fun rejectedBindingHasABoundedBudgetAndAStoppedSheetCannotReconnect() = runBlocking {
        lateinit var connection: ServiceConnection
        val waits = mutableListOf<Long>()
        val transport = FakeTransport(
            onBind = { bound, attempt ->
                connection = bound
                if (attempt == 5) bound.onServiceConnected(null, FakeBinder())
                attempt == 5
            },
            onRequest = { _, _, _ -> error("Rebinding must not issue a request") },
        )
        val client = AlphaOverlayAgentClient(null, transport, recoveryScope = this, waitForRebind = { waits.add(it) })
        assertFalse(client.bind())
        repeat(5) { yield() }
        assertEquals(4, transport.bindCalls.get())
        assertEquals(listOf(500L, 1_500L, 4_500L), waits)
        client.pauseRecovery()
        assertTrue(client.bind())
        client.pauseRecovery()
        assertTrue(client.connected.value)
        connection.onServiceDisconnected(null)
        connection.onBindingDied(null)
        connection.onServiceConnected(null, FakeBinder())
        yield()
        assertFalse(client.connected.value)
        assertEquals(5, transport.bindCalls.get())
        client.unbind()
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    fun manualReconnectGetsOneBindAfterExhaustionAndDoesNotRepeatAnAction() = runBlocking {
        for (acceptedWithoutCallback in listOf(false, true)) {
            val waits = mutableListOf<Long>()
            val attempts = mutableListOf<ServiceConnection>()
            val transport = FakeTransport(
                onBind = { connection, attempt ->
                    attempts.add(connection)
                    if (attempt == 6) connection.onServiceConnected(null, FakeBinder())
                    acceptedWithoutCallback || attempt == 6
                },
                onRequest = { _, _, _ -> error("Reconnect cannot send anything") },
            )
            val client = AlphaOverlayAgentClient(null, transport, recoveryScope = this, waitForRebind = { waits.add(it) })
            assertEquals(acceptedWithoutCallback, client.bind())
            assertFalse(client.canReconnect.value)
            client.reconnect()
            assertEquals(1, attempts.size)
            withTimeout(2_000L) { client.canReconnect.first { it } }
            assertEquals(4, attempts.size)
            assertFalse(client.bind())
            assertNull(client.fetchControlState())
            client.reconnect()
            attempts.first().onServiceConnected(null, FakeBinder())
            assertFalse(client.connected.value)
            withTimeout(2_000L) { client.canReconnect.first { it } }
            assertEquals(5, attempts.size)
            client.reconnect()
            assertTrue(client.connected.value)
            assertFalse(client.canReconnect.value)
            client.reconnect()
            client.pauseRecovery()
            client.reconnect()
            client.unbind()
            client.reconnect()
            assertEquals(6, attempts.size)
            val deadline = AlphaOverlayAgentClient.REBIND_WAIT_TIMEOUT_MS
            val backoffs = listOf(500L, 1_500L, 4_500L)
            val expectedWaits = if (acceptedWithoutCallback) backoffs.flatMap { listOf(deadline, it) } + listOf(deadline, deadline) else backoffs
            assertEquals(expectedWaits, waits)
        }
    }

    // spec/app/assistant/chats.md, "The conversation showing, and the one a fork came from, are remembered through a restart and read again"
    @Test
    fun stopOrUnbindCancelsPendingRetryEvenIfAnOldCallbackArrives() = runBlocking {
        for (stop in listOf(false, true)) for (accepted in listOf(false, true)) {
            val gate = CompletableDeferred<Unit>()
            val waiting = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            lateinit var connection: ServiceConnection
            val transport = FakeTransport(
                onBind = { bound, _ -> connection = bound; accepted },
                onRequest = { _, _, _ -> error("No request while disconnected") },
            )
            val client = AlphaOverlayAgentClient(null, transport, recoveryScope = this, waitForRebind = {
                waiting.complete(Unit)
                try { gate.await() } finally { finished.complete(Unit) }
            })
            assertEquals(accepted, client.bind())
            yield()
            assertTrue(waiting.isCompleted)
            if (stop) client.pauseRecovery() else client.unbind()
            withTimeout(2_000L) { finished.await() }
            gate.complete(Unit)
            connection.onServiceConnected(null, FakeBinder())
            yield()
            assertFalse(client.connected.value)
            assertEquals(1, transport.bindCalls.get())
        }
    }

    @Test
    fun onBindingDiedAutoRebindsAndSucceedsOnNextChatTurn() = runBlocking {
        val bindCount = AtomicInteger(0)
        lateinit var lastConn: ServiceConnection
        val broker1 = FakeBinder(alive = true)
        val broker2 = FakeBinder(alive = true)
        val transport = FakeTransport(
            onBind = { conn, _ ->
                lastConn = conn
                val attempt = bindCount.incrementAndGet()
                conn.onServiceConnected(null, if (attempt == 1) broker1 else broker2)
                true
            },
            onRequest = { broker, frame, onResponse ->
                if (broker !== broker2) {
                    throw android.os.DeadObjectException("stale")
                }
                if (frame.path == AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS) {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"conversations":[{"id":"conv-rebound"}]}""",
                        ),
                    )
                } else {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"text":"Recovered cleanly after update."}""",
                        ),
                    )
                }
                true
            },
        )
        val client = AlphaOverlayAgentClient(
            appContext = null,
            binderTransport = transport,
            transientRetryBackoffMs = 5L,
        )
        assertTrue(client.bind())
        assertEquals(1, bindCount.get())

        val retired = lastConn
        retired.onBindingDied(null)
        assertEquals(2, bindCount.get())
        retired.onServiceDisconnected(null)
        retired.onNullBinding(null)
        assertTrue(client.connected.value)
        retired.onBindingDied(null)
        retired.onServiceConnected(null, broker1)

        val outcome = client.sendChat(prompt = "Open Notes", timeoutMs = 1_000L)
        assertTrue(outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success)
        assertEquals(
            "Recovered cleanly after update.",
            (outcome as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success).reply.text,
        )
        assertEquals(2, bindCount.get())
        lastConn.onServiceDisconnected(null)
        assertFalse(client.connected.value)
        lastConn.onServiceConnected(null, broker2)
        assertTrue(client.connected.value)
        client.unbind()
        lastConn.onBindingDied(null)
        assertFalse(client.connected.value)
        assertEquals(2, bindCount.get())
    }

    @Test
    fun stopWaitingForCoreCannotFollowTheNextActivityBinding() = runBlocking {
        lateinit var connection: ServiceConnection
        val broker = FakeBinder()
        val transport = FakeTransport(
            onBind = { conn, attempt ->
                connection = conn
                if (attempt > 1) conn.onServiceConnected(null, broker)
                true
            },
            onRequest = { _, _, reply ->
                reply(AlphaOverlayAgentClient.BinderHttpResponse(status = 200, bodyUtf8 = "{}"))
                true
            },
        )
        val client = AlphaOverlayAgentClient(appContext = null, binderTransport = transport)
        assertTrue(client.bind())
        fun waitingStop() = async(start = CoroutineStart.UNDISPATCHED) {
            client.sendControlStop(timeoutMs = 1_000L)
        }
        val pending = waitingStop()
        client.unbind()
        assertTrue(client.bind())
        assertTrue(pending.await() is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable)
        connection.onServiceDisconnected(null)
        val resuming = waitingStop()
        connection.onServiceConnected(null, broker)
        client.unbind()
        assertTrue(client.bind())
        assertTrue(resuming.await() is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable)
        assertTrue(client.sendControlStop() is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Accepted)
        client.unbind()
    }

    @Test
    fun deadObjectDuringLookupRecoversForTheNextExplicitTurn() = runBlocking {
        val bindCount = AtomicInteger(0)
        val broker1 = FakeBinder(alive = true)
        val broker2 = FakeBinder(alive = true)
        val transport = FakeTransport(
            onBind = { conn, _ ->
                val attempt = bindCount.incrementAndGet()
                conn.onServiceConnected(null, if (attempt == 1) broker1 else broker2)
                true
            },
            onRequest = { broker, frame, onResponse ->
                if (broker === broker1) {
                    throw android.os.DeadObjectException("Core force-stopped")
                }
                if (frame.path == AlphaOverlayBrokerProtocol.PATH_CONVERSATIONS) {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"conversations":[{"id":"conv-after-kill"}]}""",
                        ),
                    )
                } else {
                    onResponse(
                        AlphaOverlayAgentClient.BinderHttpResponse(
                            status = 200,
                            bodyUtf8 = """{"text":"Auto-recovered after DeadObjectException."}""",
                        ),
                    )
                }
                true
            },
        )
        val client = AlphaOverlayAgentClient(
            appContext = null,
            binderTransport = transport,
            transientRetryBackoffMs = 5L,
        )
        assertTrue(client.bind())
        assertTrue(client.sendChat("first") is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable)
        assertEquals(2, bindCount.get())
        val outcome = client.sendChat(prompt = "Check my inbox", timeoutMs = 1_000L)
        assertTrue(outcome is AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success)
        assertEquals(
            "Auto-recovered after DeadObjectException.",
            (outcome as AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success).reply.text,
        )
    }

    @Test
    fun brokerProtocolMapsOfflineQuotaAndSanitizesRawTechnicalErrors() {
        assertEquals(
            AlphaOverlayBrokerProtocol.OFFLINE_NETWORK_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(
                500,
                """{"failureKind":"provider_issue","message":"getaddrinfo ENOTFOUND api.anthropic.com"}""",
            ),
        )
        assertEquals(
            AlphaOverlayBrokerProtocol.OFFLINE_NETWORK_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(
                500,
                """{"message":"java.net.UnknownHostException: Unable to resolve host"}""",
            ),
        )
        assertEquals(
            "Cloud access is unavailable. Check your account in Alpha Settings.",
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(
                429,
                """{"code":"insufficient_quota","message":"You exceeded your current quota"}""",
            ),
        )
        assertEquals(
            AlphaOverlayBrokerProtocol.NO_AI_ENGINE_MESSAGE,
            AlphaOverlayBrokerProtocol.formatChatFailureMessage(403, "{}"),
        )
        val refusal = """{"error":{"code":"out_of_funds","message":"Add credits to continue"}}"""
        val message = AlphaOverlayBrokerProtocol.formatChatFailureMessage(403, refusal)
        assertEquals("Cloud access is unavailable. Check your account in Alpha Settings.", message)
        assertEquals(
            AlphaOverlayBrokerProtocol.ChatFailureAction.OPEN_SETTINGS_ACCOUNT,
            AlphaOverlayBrokerProtocol.classifyChatFailureAction(403, refusal, message),
        )
        val sanitizedJson = AlphaOverlayBrokerProtocol.formatChatFailureMessage(
            500,
            """{"message":"{\"error\":\"raw_json_blob\"}"}""",
        )
        assertFalse(sanitizedJson.startsWith("{"))
        val sanitizedTrace = AlphaOverlayBrokerProtocol.formatChatFailureMessage(
            500,
            """{"message":"TypeError: cannot read properties\n\tat handleChat (index.js:12)"}""",
        )
        assertFalse(sanitizedTrace.contains("TypeError"))
    }
}

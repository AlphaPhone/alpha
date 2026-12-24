package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.nativeapp.common.ui.computeMonogramInitials
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaAgentTransportTest {

    @Test
    fun chatRoutesRequireAnInteractiveScreenWithoutBlockingBackgroundDelivery() {
        assertTrue(AlphaBinderContract.requiresInteractiveScreen("/api/chat"))
        assertTrue(AlphaBinderContract.requiresInteractiveScreen("/api/alpha/calendar/reopen-reminder"))
        assertTrue(AlphaBinderContract.requiresInteractiveScreen("/api/alpha/privacy/local-pii"))
        assertTrue(AlphaBinderContract.requiresInteractiveScreen("/api/conversations"))
        assertTrue(AlphaBinderContract.requiresInteractiveScreen("/api/conversations/chat-1/messages"))
        assertFalse(AlphaBinderContract.requiresInteractiveScreen("/api/health"))
        assertFalse(AlphaBinderContract.requiresInteractiveScreen("/api/alpha/control/stop"))
    }

    @Test
    fun signalLoopbackCapabilityIsScopedToTheVerifiedLaunch() {
        val owner = "a".repeat(64)
        val status = """{"ownerScope":"$owner","epoch":1,"state":"running","signalBackend":"android-loopback"}"""
        val active = requireNotNull(ResidentSession.read(status))
        assertTrue(active.signalLoopback)
        assertTrue(active === ResidentSession.read(status, active))
        val changed = requireNotNull(ResidentSession.read(status.replace("android-loopback", "other"), active))
        assertFalse(changed.signalLoopback)
        assertTrue(active !== changed)
        assertTrue(requireNotNull(ResidentSession.read(status, changed)).signalLoopback)
        val next = """{"ownerScope":"$owner","epoch":2,"state":"running"}"""
        assertFalse(requireNotNull(ResidentSession.read(next, active)).signalLoopback)
        assertNull(ResidentSession.read(status.replace("running", "starting"), active))
    }

    @Test
    fun onlyTheSameLiveOwnerAndEpochKeepTheSameSession() {
        val owner = "a".repeat(64)
        val next = "b".repeat(64)
        fun status(scope: String, epoch: String, state: String = "running") =
            """{"ownerScope":"$scope","epoch":$epoch,"state":"$state"}"""
        val first = requireNotNull(ResidentSession.read(status(owner, "1"), null))
        assertTrue(first === ResidentSession.read(status(owner, "1"), first))
        assertTrue(first !== ResidentSession.read(status(owner, "1"), null))
        fun stamped(stamp: String) = """{"state":"running","ownerScope":"$owner","epoch":1,"assistantDraftVisit":"$stamp"}"""
        val verified = requireNotNull(ResidentSession.read(stamped(next), first))
        assertTrue(first !== verified)
        assertEquals(next, verified.assistantDraftVisit)
        assertTrue(verified === ResidentSession.read(stamped(next), verified))
        assertTrue(verified !== ResidentSession.read(stamped(owner), verified))
        assertTrue(verified !== ResidentSession.read(status(owner, "1"), verified))
        assertNull(ResidentSession.read(stamped("bad"), verified)?.assistantDraftVisit)
        assertEquals(next, ResidentSession.read(status(next, "1"), first)?.ownerScope)
        assertEquals(2L, ResidentSession.read(status(owner, "2"), first)?.epoch)
        assertNull(ResidentSession.read(status(owner, "1", "starting"), first))
        assertNull(ResidentSession.read(status(owner, "0"), first))
        assertNull(ResidentSession.read(status(owner, "1.5"), first))
        assertNull(ResidentSession.read(status("../untrusted", "1"), first))
        assertNull(ResidentSession.read("{}", first))
        assertNull(ResidentSession.read(null, first))
    }


    @Test
    fun boundProbeDropsLateResponsesAndDoesNotReplayAfterReconnect() = runTest {
        val status = """{"ownerScope":"${"a".repeat(64)}","epoch":1,"state":"running"}"""
        val first = requireNotNull(ResidentSession.read(status, null))
        val session = MutableStateFlow<ResidentSession?>(first)
        val read = CompletableDeferred<String?>()
        val source = FakeBinderProbe(true) { frame ->
            if (frame.callId == "late") session.value = ResidentSession.read(status, null)
            BrokerResponseFrame(frame.callId, 200, "{}").apply {
                if (frame.callId == "late") reviewedRead = read
            }
        }
        val probe = object : BinderBrokerProbe by source {
            override val ownerSession = session
        }.forSession(first)
        val frame = BrokerRequestFrame("first", "POST", "/api/notes/interact", headersJson = """{"Accept":"text/plain"}""")
        assertTrue(probe.isConnected)
        assertEquals(200, probe.request(frame)?.status)
        val headers = org.json.JSONObject(source.capturedRequests.single().headersJson)
        assertEquals("text/plain", headers.getString("Accept"))
        assertEquals(first.ownerScope, headers.getString("X-Alpha-Owner-Scope"))
        assertEquals("1", headers.getString("X-Alpha-Owner-Epoch"))
        assertNull(probe.request(frame.copy(callId = "late")))
        assertFalse(read.complete("late answer"))
        assertFalse(probe.isConnected)
        assertNull(probe.request(frame))
        session.value = null
        assertNull(probe.request(frame))
        assertEquals(2, source.capturedRequests.size)
    }

    private class FakeBinderProbe(
        private val bindSucceeds: Boolean,
        private val statusJson: String? = null,
        private val handler: ((BrokerRequestFrame) -> BrokerResponseFrame?)? = null,
    ) : BinderBrokerProbe {
        var unbindCalls = 0
        val capturedRequests = mutableListOf<BrokerRequestFrame>()
        private var disconnectCallback: (() -> Unit)? = null

        override val isConnected: Boolean
            get() = bindSucceeds

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            disconnectCallback = onDisconnected
            if (bindSucceeds) {
                onConnected(statusJson)
            }
            return bindSucceeds
        }

        override fun unbind() {
            unbindCalls += 1
        }

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            capturedRequests += frame
            return handler?.invoke(frame)
        }

        fun simulateDisconnect() {
            disconnectCallback?.invoke()
        }
    }

    // spec/app/platform/index.md, "Story: Talk to the resident agent"
    @Test
    fun waitingRetriesOnceAndNeverReconnectsAReadyOrRetiredVisit() = runTest {
        val pending = FakeBinderProbe(bindSucceeds = false)
        val waiting = ResilientAlphaAgentTransport(pending)
        waiting.connect()
        waiting.awaitConnectionAttempt { true }
        assertEquals(1, pending.unbindCalls)
        waiting.awaitConnectionAttempt { false }
        assertEquals(1, pending.unbindCalls)
        val interrupted = launch { waiting.awaitConnectionAttempt { true } }
        interrupted.cancel()
        interrupted.join()
        assertEquals(1, pending.unbindCalls)

        val live = FakeBinderProbe(true, """{"state":"stopped"}""")
        val owner = MutableStateFlow<ResidentSession?>(null)
        val client = ResilientAlphaAgentTransport(object : BinderBrokerProbe by live {
            override val ownerSession = owner
        })
        client.connect()
        client.awaitConnectionAttempt { true }
        assertEquals(0, live.unbindCalls)
        assertTrue(client.retryWhileWaiting())
        assertEquals(1, live.unbindCalls)
        owner.value = requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":1}"""))
        assertFalse(client.retryWhileWaiting())
        assertEquals(1, live.unbindCalls)
        assertTrue(live.capturedRequests.isEmpty())
        assertTrue(pending.capturedRequests.isEmpty())
    }

    @Test
    fun leavingTheChatRetiresPendingActionsButStillDeliversTheReply() = runTest {
        val reply = CompletableDeferred<Unit>()
        val retired = mutableListOf<Pair<String, Boolean>>()
        var pendingId = ""
        val probe = object : BinderBrokerProbe {
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("{}")
                return true
            }
            override fun unbind() = Unit
            override fun retireChatTurn(callId: String, leavePage: Boolean) {
                retired += callId to leavePage
            }
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                pendingId = frame.callId
                reply.await()
                return BrokerResponseFrame(frame.callId, 200, """{"reply":"Still here"}""")
            }
        }
        val transport = ResilientAlphaAgentTransport(probe)
        transport.connect()
        val turn = async(start = CoroutineStart.UNDISPATCHED) {
            transport.sendAssistantPromptFor(null, "Hello", null, emptyList(), route = ConversationRoute.Existing("today"))
        }
        assertTrue(pendingId.isNotBlank())
        transport.retireChatTurn()
        transport.retireChatTurn()
        assertEquals(listOf(pendingId to true), retired)
        assertTrue(turn.isActive)
        reply.complete(Unit)
        assertEquals("Still here", turn.await().text)
    }

    @Test
    fun lateDispatchAndRetryCannotRearmAVisitThatEnded() {
        val retired = mutableListOf<Pair<String, Boolean>>()
        val turns = ChatTurnTickets { id, leave -> retired += id to leave }
        val first = turns.start()
        val id = first()
        val second = turns.start()
        assertEquals(listOf(id to false), retired)
        val late = first()
        val latest = second()
        turns.leave()
        val retry = second()
        assertEquals(listOf(id to false, late to false, latest to true, retry to false), retired)
        assertEquals(4, retired.map { it.first }.distinct().size)
    }

    @Test
    fun unavailableBinderCannotReportAnActionAsCompleted() = runTest {
        val probe = FakeBinderProbe(bindSucceeds = false)
        val transport = ResilientAlphaAgentTransport(probe)

        transport.connect()
        assertEquals(TransportMode.LOCAL_FALLBACK, transport.connectionState.value.mode)
        assertEquals(AlphaBinderContract.DEFAULT_LOCAL_MODEL, transport.connectionState.value.modelLabel)

        val failure = runCatching { transport.sendAssistantPrompt("Move my 3pm design sync with Maya to 4:30") }
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
        assertTrue(probe.capturedRequests.isEmpty())
    }

    @Test
    fun binderLiveDispatchesRealChatAndControlRequestsWithoutCallingRemovedRoutes() = runTest {
        val probe = FakeBinderProbe(
            bindSucceeds = true,
            statusJson = """{"ready":true,"localModel":"Gemma 4 E2B (Q4)"}""",
            handler = { frame ->
                when (frame.path) {
                    AlphaBinderContract.PATH_CONVERSATIONS -> BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"today"}]}""")
                    "/api/conversations/today/messages" -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"reply":"Moved sync to 4:30 PM on system calendar.","toolTitle":"Calendar Event moved","toolSummary":"Design Sync -> 4:30 PM","executionTier":"AppFunctions"}""",
                    )
                    AlphaBinderContract.PATH_CONTROL_STATE -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"mode":"VirtualDisplay ready"}""",
                    )
                    AlphaBinderContract.PATH_NOTES_ASK -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"summary":"2 packing items left before boarding.","actionItems":["Pack 65W charger","Charge earbuds"]}""",
                    )
                    else -> null
                }
            },
        )
        val transport = ResilientAlphaAgentTransport(probe)
        transport.connect()
        assertEquals(TransportMode.BINDER_LIVE, transport.connectionState.value.mode)
        assertEquals("Gemma 4 E2B (Q4)", transport.connectionState.value.modelLabel)

        transport.refreshRuntimeStatus()
        assertEquals("VirtualDisplay ready", transport.connectionState.value.controlBridgeStatus)
        assertEquals("Local privacy filter ready", transport.connectionState.value.notificationsStatus)
        assertFalse(probe.capturedRequests.any { it.path == AlphaBinderContract.PATH_NOTIFICATIONS_STATUS })

        val chatReply = transport.sendAssistantPrompt("Move design sync", threadId = "thread-today")
        assertEquals("Moved sync to 4:30 PM on system calendar.", chatReply.text)
        val posts = probe.capturedRequests.filter { it.path == "/api/conversations/today/messages" }
        assertEquals("applied", org.json.JSONObject(posts.single().headersJson).getString("x-eliza-device-cut-off-effect"))
        assertTrue(probe.capturedRequests.filterNot { it in posts }.all { !it.headersJson.contains("cut-off-effect") })
        assertEquals(1, chatReply.receipts.size)
        assertEquals(ToolReceiptCategory.CALENDAR, chatReply.receipts.first().category)
        assertTrue(probe.capturedRequests.any { it.method == "POST" && it.path == "/api/conversations/today/messages" && it.bodyJson!!.contains("thread-today") })

        val noteAnalysis = transport.analyzeNote("Packing", "", listOf("65W charger", "Earbuds"))
        assertEquals("2 packing items left before boarding.", noteAnalysis.summary)
        assertEquals(listOf("Pack 65W charger", "Charge earbuds"), noteAnalysis.actionItems)

        probe.simulateDisconnect()
        assertEquals(TransportMode.LOCAL_FALLBACK, transport.connectionState.value.mode)
        transport.disconnect()
        assertEquals(1, probe.unbindCalls)
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test
    fun savedCalendarMessageAndReadSubscriptionUseOneRequest() = runTest {
        val saved = "acc8316f-4161-45a3-8541-6903fc8b0eff"
        val session = requireNotNull(ResidentSession.read("""{"ownerScope":"${"a".repeat(64)}","epoch":1,"state":"running"}""", null))
        val source = FakeBinderProbe(true) { frame ->
            val (subscription, post) = frame.withReadSubscription()
            assertEquals("assistant-read-$saved", subscription)
            assertEquals(frame, post)
            val sent = JSONObject(requireNotNull(post.bodyJson)).getString("clientMessageId")
            assertEquals(saved, sent)
            assertFalse(JSONObject(post.headersJson).has("X-Alpha-Calendar-Owner"))
            BrokerResponseFrame(frame.callId, 200,
                """{"userMessageId":"user","messageId":"answer","clientMessageId":"$sent","fullText":"Share your next calendar event?"}""",
            )
        }
        val transport = ResilientAlphaAgentTransport(object : BinderBrokerProbe by source {
            override val ownerSession = MutableStateFlow<ResidentSession?>(session)
        })
        transport.connect()
        val answer = transport.sendAssistantPromptFor(
            session, "What's next?", "local", emptyList(), route = ConversationRoute.Existing("conv-1"),
            calendarRequest = { CalendarSubmission(saved, ownerInput = false) },
        )
        assertEquals(listOf("/api/conversations/conv-1/messages"), source.capturedRequests.map { it.path })
        assertEquals(CalendarOrigin(session.ownerScope, session.epoch, "conv-1", saved, "user"), answer.calendarOrigin)
        transport.disconnect()
    }

    @Test
    fun onlyAMissingReadRequestIdGetsANewIdentity() {
        val call = ChatTurnTickets { _, _ -> }.start().invoke()
        val frame = BrokerRequestFrame(call, "POST", "/api/conversations/conv-1/messages", """{"text":"Check"}""")
        val (subscription, post) = frame.withReadSubscription()
        assertTrue(post.callId.startsWith("msg-") && calendarRequestKey.matches(post.callId.removePrefix("msg-")))
        assertEquals(call, post.callId)
        val sent = JSONObject(requireNotNull(post.bodyJson))
        val id = sent.getString("clientMessageId")
        assertEquals("assistant-read-$id", subscription)
        assertEquals("Check", sent.getString("text"))
        assertTrue(CalendarOrigin("a".repeat(64), 1, "conv-1", id, "user").valid())
        assertEquals(subscription to post, post.withReadSubscription())
        for (value in listOf(JSONObject.NULL, "", " ", "not-an-id", "acc8316f-4161-45a3-8541-6903fc8b0eff ", 7, false)) {
            val body = sent.put("clientMessageId", value).toString()
            val error = runCatching { frame.copy(bodyJson = body).withReadSubscription() }.exceptionOrNull()
            assertEquals(AssistantSendProblem.REFUSED, (error as AssistantSendFailure).problem)
        }
    }

    @Test
    fun rejectedMessageReplyRetiresTheReadWithoutRetrying() = runTest {
        val read = CompletableDeferred<String?>()
        val probe = FakeBinderProbe(true, """{"ready":true}""") { frame ->
            BrokerResponseFrame(frame.callId, 200,
                """{"reply":"On it.","actionResults":[{"action":"PROPOSE_DEVICE_ACTION"}]}""",
            ).apply { reviewedRead = read }
        }
        val transport = ResilientAlphaAgentTransport(probe)
        transport.connect()
        val failure = runCatching {
            transport.sendAssistantPromptFor(
                null, "Check my calendar", "local", emptyList(), route = ConversationRoute.Existing("conv-1"),
            )
        }
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
        assertEquals(listOf("/api/conversations/conv-1/messages"), probe.capturedRequests.map { it.path })
        assertFalse(read.complete("late answer"))
    }

    @Test
    fun chatUsesOnlyTheReplyFieldsAndHonorsHttpAccountRefusals() = runTest {
        val cases = listOf(
            402 to AssistantSendProblem.ACCOUNT,
            403 to AssistantSendProblem.SIGN_IN,
            200 to null,
        )
        for ((status, expected) in cases) {
            val probe = FakeBinderProbe(
                bindSucceeds = true,
                statusJson = """{"ready":true}""",
                handler = { frame ->
                    if (frame.method == "GET") BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"one"}]}""")
                    else BrokerResponseFrame(frame.callId, status, """{
                        "actionResults":[{"data":{"fullText":"private diagnostic","toolTitle":"fake","toolSummary":"fake"}}],
                        "reply":{"text":"Calendar checked."}
                    }""")
                },
            )
            val transport = ResilientAlphaAgentTransport(probe)
            transport.connect()
            val result = runCatching { transport.sendAssistantPrompt("Check calendar", threadId = "today") }
            if (expected == null) {
                assertEquals("Calendar checked.", result.getOrThrow().text)
                assertTrue(result.getOrThrow().receipts.isEmpty())
            } else {
                val failure = result.exceptionOrNull() as AssistantSendFailure
                assertEquals(expected, failure.problem)
                assertFalse(failure.problem.canReview)
            }
        }
    }

    // spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer"
    @Test
    fun binderRequestRejectsCannedAckWithoutInventingAToolReceipt() = runTest {
        var body = """{"reply":"On it."}"""
        val probe = FakeBinderProbe(
            bindSucceeds = true,
            statusJson = """{"model":"Gemma 4 E2B"}""",
            handler = { frame ->
                if (frame.path == AlphaBinderContract.PATH_CONVERSATIONS) BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"today"}]}""")
                else BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = body,
                )
            },
        )
        val transport = ResilientAlphaAgentTransport(probe)
        transport.connect()

        suspend fun refusal() = runCatching { transport.sendAssistantPrompt("Check my calendar") }.exceptionOrNull() as AssistantSendFailure
        assertTrue(refusal().receipts.isEmpty())
        assertEquals(1, probe.capturedRequests.count { it.path == "/api/conversations/today/messages" })

        val receipts = """"receipts":[{"id":"r1","title":"Bluetooth","detail":"Off","verified":true,"readbackSnapId":3}]"""
        body = """{"reply":"On it.",$receipts}"""
        assertEquals(listOf("r1"), refusal().receipts.map { it.id })
        for (answer in listOf("On it. Bluetooth is now off.", "Sure! Your meeting is at 3 PM.", "I'd be happy to help. Which day?")) {
            body = """{"reply":"$answer",$receipts}"""
            val reply = transport.sendAssistantPrompt("Check my calendar")
            assertEquals(answer to listOf("r1"), reply.text to reply.receipts.map { it.id })
        }
    }

    @Test
    fun jsonCodecEscapesAndExtractsNestedStringsSafely() {
        val body = BinderJsonCodec.buildConversationMessageBody("Quote \"test\"\nLine 2", "t-1")
        assertEquals("Quote \"test\"\nLine 2", BinderJsonCodec.extractStringField(body, "text"))
        assertEquals("t-1", BinderJsonCodec.extractStringField(body, "threadId"))

        val imageBody = BinderJsonCodec.buildConversationMessageBody(
            prompt = "What's in this screenshot?",
            threadId = "t-2",
            attachments = listOf("content://image", "data:image/jpeg;base64,AQIDBA=="),
            images = listOf(
                ChatImageAttachment(
                    dataUrl = "data:image/jpeg;base64,AQIDBA==",
                    base64Data = "AQIDBA==",
                    mimeType = "image/jpeg",
                    name = "shot.jpg",
                ),
            ),
        )
        assertEquals(listOf("content://image"), BinderJsonCodec.extractStringArrayField(imageBody, "attachments"))
        assertTrue(imageBody.contains("\"images\":[{\"data\":\"AQIDBA==\",\"mimeType\":\"image/jpeg\",\"name\":\"shot.jpg\"}]"))

        val convBody = BinderJsonCodec.buildConversationMessageBody(
            prompt = "Summarize this screen",
            threadId = "t-2",
            images = listOf(
                ChatImageAttachment(
                    dataUrl = "data:image/jpeg;base64,AQIDBA==",
                    base64Data = "AQIDBA==",
                    mimeType = "image/jpeg",
                    name = "shot.jpg",
                ),
            ),
        )
        assertEquals("Summarize this screen", BinderJsonCodec.extractStringField(convBody, "text"))
        assertTrue(convBody.contains("\"images\":[{\"data\":\"AQIDBA==\",\"mimeType\":\"image/jpeg\",\"name\":\"shot.jpg\"}]"))
        assertEquals("conv-12", BinderJsonCodec.extractConversationId("""{"conversation":{"id":"conv-12"}}"""))
        assertEquals("chat", BinderJsonCodec.extractConversationId("""{"owner":{"id":"actor"},"conversations":[{"id":"chat"}]}"""))
        assertEquals(null, BinderJsonCodec.extractConversationId("""{"conversations":[],"id":"unrelated"}"""))
        assertEquals(null, BinderJsonCodec.extractConversationId("""{"conversation":{"id":42}}"""))
        assertEquals(null, BinderJsonCodec.extractConversationId("""{"conversations":[{"id":"wrong"}]}""", creating = true))
        assertEquals(null, BinderJsonCodec.extractConversationId("""{"id":" wrong "}""", creating = true))

        val largeBase64 = "B".repeat(80_000)
        val largeDataUrl = "data:image/jpeg;base64,$largeBase64"
        val largeConvBody = BinderJsonCodec.buildConversationMessageBody(
            prompt = "Check large capture",
            threadId = "t-large",
            attachments = listOf(largeDataUrl),
            images = listOf(
                ChatImageAttachment(
                    dataUrl = largeDataUrl,
                    base64Data = largeBase64,
                    mimeType = "image/jpeg",
                    name = "large.jpg",
                ),
            ),
        )
        assertTrue(largeConvBody.contains("\"data\":\"$largeBase64\""))
        val metadataSection = largeConvBody.substringAfter("\"metadata\":")
        assertFalse(metadataSection.contains("data:"))
        assertTrue(metadataSection.toByteArray(Charsets.UTF_8).size < AlphaBinderContract.MAX_METADATA_BYTES)

        val noteReq = BinderJsonCodec.buildNoteAskRequestBody("List", "Line1", listOf("Buy \"milk\"", "Eggs"))
        assertEquals(listOf("Buy \"milk\"", "Eggs"), BinderJsonCodec.extractStringArrayField(noteReq, "uncheckedItems"))
    }

    @Test
    fun onlyAnExplicitlyEmptyListCanCreateAndAFailedCreationNeverPostsToFallbackChat() = runTest {
        for (status in listOf(404, 405)) {
            val probe = FakeBinderProbe(bindSucceeds = true, handler = { frame ->
                BrokerResponseFrame(frame.callId, status, "")
            })
            val transport = ResilientAlphaAgentTransport(probe)
            transport.connect()
            val failure = runCatching { transport.sendAssistantPrompt("Only here") }.exceptionOrNull()
            assertEquals(AssistantSendProblem.UNAVAILABLE, (failure as AssistantSendFailure).problem)
            assertEquals(listOf("GET /api/conversations"), probe.capturedRequests.map { it.method + " " + it.path })
            transport.disconnect()
        }
        for (body in listOf(null, "bad", "{}", """{"conversations":[{}]}""", """{"conversations":[{"id":" x"}]}""", """{"conversations":[]}""")) {
            val probe = FakeBinderProbe(bindSucceeds = true, handler = { frame ->
                if (frame.method == "GET") body?.let { BrokerResponseFrame(frame.callId, 200, it) }
                else BrokerResponseFrame(frame.callId, 503, "")
            })
            val transport = ResilientAlphaAgentTransport(probe)
            transport.connect()
            val failure = runCatching { transport.sendAssistantPrompt("Only here") }.exceptionOrNull()
            assertTrue(failure is AssistantSendFailure)
            val expected = if (body == """{"conversations":[]}""") listOf("GET", "POST") else listOf("GET")
            assertEquals(expected, probe.capturedRequests.map { it.method })
            assertTrue(probe.capturedRequests.all { it.path == AlphaBinderContract.PATH_CONVERSATIONS })
            transport.disconnect()
        }
    }

    @Test
    fun offlineRequestsFailWithoutEchoingPrivatePrompts() = runTest {
        val transport = ResilientAlphaAgentTransport(FakeBinderProbe(bindSucceeds = false))
        val prompts = listOf(
            "Check my calendar for tomorrow",
            "Text Maya I am five minutes away",
            "Track my package from Keychron",
            "Add oat milk to my grocery note",
            "Summarize my voicemail from Dr. Priya Nair",
            "What is the weather in San Francisco?",
        )

        for (prompt in prompts) {
            val result = runCatching { transport.sendAssistantPrompt(prompt) }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertFalse(result.exceptionOrNull()?.message.orEmpty().contains(prompt))
        }
    }

    @Test
    fun callerLookupDoesNotFabricateResultsOrCallRemovedAgentRouteAndNoteAnalysisStaysGrounded() = runTest {
        val localTransport = ResilientAlphaAgentTransport(FakeBinderProbe(bindSucceeds = false))

        assertNull(localTransport.lookupCallerOrVoicemail("(415) 890-2410", null))
        assertNull(localTransport.lookupCallerOrVoicemail("(415) 555-0194", "Dr. Priya Nair"))

        val liveProbe = FakeBinderProbe(bindSucceeds = true)
        val liveTransport = ResilientAlphaAgentTransport(liveProbe)
        liveTransport.connect()
        assertEquals(TransportMode.BINDER_LIVE, liveTransport.connectionState.value.mode)
        assertNull(liveTransport.lookupCallerOrVoicemail("(415) 890-2410", null))
        assertTrue(liveProbe.capturedRequests.isEmpty())

        val noteAnalysis = localTransport.analyzeNote(
            title = "Weekend Packing",
            body = "",
            uncheckedItems = listOf("USB-C PD charger", "Passport"),
        )
        assertTrue(noteAnalysis.summary.contains("2 open checklist item"))
        assertEquals(2, noteAnalysis.actionItems.size)
        assertFalse(AntiSlopGuard.containsCannedAck(noteAnalysis.summary))
    }

    @Test
    fun computesCleanMonogramInitials() {
        assertEquals("ML", computeMonogramInitials("Maya Lin"))
        assertEquals("DN", computeMonogramInitials("Dr. Priya Nair"))
        assertEquals("S", computeMonogramInitials("Sam"))
        assertEquals("#", computeMonogramInitials("   "))
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    fun controlStatusFollowsTheServingVisitAcrossStandbyRestartAndAccountChange() = runTest {
        fun session(owner: Char, epoch: Long) = requireNotNull(
            ResidentSession.read("""{"ownerScope":"${owner.toString().repeat(64)}","epoch":$epoch,"state":"running"}"""),
        )
        val first = session('a', 1)
        val sessions = MutableStateFlow<ResidentSession?>(first)
        val requests = mutableListOf<BrokerRequestFrame>()
        val blocked = CompletableDeferred<Unit>()
        val probe = object : BinderBrokerProbe by FakeBinderProbe(true) {
            override val ownerSession = sessions
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                requests += frame
                val number = requests.size
                if (number == 2) blocked.await()
                return BrokerResponseFrame(frame.callId, 200, """{"mode":"visit-$number"}""")
            }
        }
        val transport = ResilientAlphaAgentTransport(probe)
        transport.connect()
        transport.refreshRuntimeStatus()
        val initial = transport.connectionState.value
        assertEquals("visit-1", initial.forResident(first).controlBridgeStatus)
        assertEquals("Standby", initial.forResident(null).controlBridgeStatus)
        assertEquals("Standby", initial.forResident(session('a', 1)).controlBridgeStatus)
        val late = async(start = CoroutineStart.UNDISPATCHED) { transport.refreshRuntimeStatus() }
        sessions.value = null
        transport.refreshRuntimeStatus()
        assertEquals("Standby", transport.connectionState.value.controlBridgeStatus)
        assertEquals(2, requests.size)
        val restarted = session('a', 2)
        sessions.value = restarted
        transport.refreshRuntimeStatus()
        assertEquals("visit-3", transport.connectionState.value.controlBridgeStatus)
        val other = session('b', 3)
        sessions.value = other
        assertEquals("Standby", transport.connectionState.value.forResident(other).controlBridgeStatus)
        transport.refreshRuntimeStatus()
        blocked.complete(Unit)
        late.await()
        assertEquals("visit-4", transport.connectionState.value.controlBridgeStatus)
        assertEquals(4, requests.size)
        requests.zip(listOf(first, first, restarted, other)).forEach { (request, expected) ->
            assertEquals(AlphaBinderContract.PATH_CONTROL_STATE, request.path)
            val headers = JSONObject(request.headersJson)
            assertEquals(expected.ownerScope, headers.getString("X-Alpha-Owner-Scope"))
            assertEquals(expected.epoch.toString(), headers.getString("X-Alpha-Owner-Epoch"))
        }
        transport.disconnect()
        assertEquals("Standby", transport.connectionState.value.controlBridgeStatus)
    }

    @Test
    fun refreshRuntimeStatusRunsOnceAsyncBindTransitionsToBinderLive() = runTest {
        var pendingOnConnected: ((String?) -> Unit)? = null
        val capturedPaths = mutableListOf<String>()
        val asyncProbe = object : BinderBrokerProbe {
            override var isConnected: Boolean = false
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                pendingOnConnected = { statusJson ->
                    isConnected = true
                    onConnected(statusJson)
                }
                return true
            }
            override fun unbind() {
                isConnected = false
            }
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
                capturedPaths += frame.path
                return when (frame.path) {
                    AlphaBinderContract.PATH_CONTROL_STATE -> BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"mode":"TierAccessibility"}""",
                    )
                    else -> null
                }
            }
        }
        val transport = ResilientAlphaAgentTransport(asyncProbe)
        transport.connect()
        assertEquals(TransportMode.LOCAL_FALLBACK, transport.connectionState.value.mode)

        transport.refreshRuntimeStatus()
        assertTrue(capturedPaths.isEmpty())

        pendingOnConnected?.invoke("""{"ready":true,"model":"Gemma 4 E2B"}""")
        assertEquals(TransportMode.BINDER_LIVE, transport.connectionState.value.mode)

        transport.refreshRuntimeStatus()
        assertEquals(
            listOf(AlphaBinderContract.PATH_CONTROL_STATE),
            capturedPaths,
        )
        assertEquals("TierAccessibility", transport.connectionState.value.controlBridgeStatus)
        assertEquals("Local privacy filter ready", transport.connectionState.value.notificationsStatus)
    }

    @Test
    fun crossAppAskAlphaLaunchSpecsPreferAlwaysEnabledOverlayActionAndVoiceRouting() {
        val promptSpecs = AlphaCrossAppIntents.buildAskAlphaLaunchSpecs(
            initialPrompt = "  Summarize inbox  ",
            startVoice = true,
        )
        assertEquals(2, promptSpecs.size)
        assertEquals(AlphaBinderContract.ACTION_ASK_ALPHA, promptSpecs[0].action)
        assertEquals(AlphaBinderContract.ACTION_TEXT_ASK, promptSpecs[1].action)
        assertEquals("Summarize inbox", promptSpecs[0].initialPrompt)
        assertEquals("Summarize inbox", promptSpecs[1].initialPrompt)
        assertFalse(promptSpecs[0].startVoice)
        assertFalse(promptSpecs[1].startVoice)

        val voiceSpecs = AlphaCrossAppIntents.buildAskAlphaLaunchSpecs(
            initialPrompt = "   ",
            startVoice = true,
        )
        assertEquals(AlphaBinderContract.ACTION_ASK_ALPHA, voiceSpecs[0].action)
        assertEquals(null, voiceSpecs[0].initialPrompt)
        assertTrue(voiceSpecs[0].startVoice)
        assertTrue(voiceSpecs[1].startVoice)

        val plainSpecs = AlphaCrossAppIntents.buildAskAlphaLaunchSpecs()
        assertEquals(AlphaBinderContract.ACTION_ASK_ALPHA, plainSpecs[0].action)
        assertEquals(null, plainSpecs[0].initialPrompt)
        assertFalse(plainSpecs[0].startVoice)

        val mediaSpecs = AlphaCrossAppIntents.buildAskAlphaLaunchSpecs(
            webUri = "https://example.com/",
            webTitle = "Example Domain",
            sourcePackage = "ai.alphacompute.native.browser",
            attachmentUriStrings = listOf("content://media/external/images/media/42"),
            attachmentMimeType = "image/jpeg",
            startVoice = true,
        )
        assertEquals("https://example.com/", mediaSpecs[0].webUri)
        assertEquals("Example Domain", mediaSpecs[0].webTitle)
        assertEquals("ai.alphacompute.native.browser", mediaSpecs[0].sourcePackage)
        assertEquals(listOf("content://media/external/images/media/42"), mediaSpecs[0].attachmentUriStrings)
        assertEquals("image/jpeg", mediaSpecs[0].attachmentMimeType)
        assertFalse(mediaSpecs[0].startVoice)
    }

    @Test
    fun binderJsonCodecExtractsStringArraysContainingBracketsAndEscapedQuotes() {
        val json = """{"summary":"Done","actionItems":["Check [urgent] ticket","Ship \"v2\" [final]","Verify"]}"""
        val items = BinderJsonCodec.extractStringArrayField(json, "actionItems")
        assertEquals(
            listOf("Check [urgent] ticket", "Ship \"v2\" [final]", "Verify"),
            items,
        )
    }

    @Test
    fun brokerRequestFrameDefaultsToEmptyHeadersForChannelPolicyCompatibility() = runTest {
        val frame = BrokerRequestFrame(
            callId = "call-default-headers",
            method = "GET",
            path = "/api/slack/accounts",
        )
        assertEquals("{}", frame.headersJson)
        assertFalse(frame.headersJson.contains("content-type", ignoreCase = true))

        val probe = FakeBinderProbe(
            bindSucceeds = true,
            statusJson = """{"ready":true}""",
            handler = { req ->
                BrokerResponseFrame(callId = req.callId, status = 200, bodyJson = """{"ok":true}""")
            },
        )
        val transport = ResilientAlphaAgentTransport(probe)
        transport.connect()
        transport.refreshRuntimeStatus()
        assertTrue(probe.capturedRequests.isNotEmpty())
        assertTrue(probe.capturedRequests.all { it.headersJson == "{}" })
    }

    @Test
    fun invalidDocumentsNeverAuthorizePageSharingImageLoadsOrUnreviewedActions() {
        for (invalid in listOf(
            """{"askFirst":false,"images":true,"shares":["BrowserPage"]""",
            """{"askFirst":false,"images":true,"shares":["BrowserPage"]} trailing""",
            """{"askFirst":false,"images":true,"shares":["BrowserPage"],"ask\u0046irst":false}""",
            """{"askFirst":false,"images":true,"shares":["BrowserPage"],"bad":"\u+002"}""",
            """{"askFirst":false,"images":true,"shares":["BrowserPage"],"bad":""" +
                "[".repeat(100) + "null" + "]".repeat(100) + "}",
            """{"extra":{"images":true,"askFirst":false,"shares":["BrowserPage"]}}""",
            """{"images":"true","askFirst":"false","shares":[["BrowserPage"]]}""",
        )) {
            assertTrue(AlphaShareChoices.askBeforeActing(invalid))
            assertFalse(AlphaShareChoices.imagesAllowed(invalid))
            assertFalse(AlphaShareChoices.browserPageAllowed(invalid, """{"agentBrowserPageEnabled":true}"""))
        }
        assertFalse(AlphaShareChoices.browserPageAllowed("""{"shares":["BrowserPage",false]}""", null))
        assertFalse(AlphaShareChoices.browserPageAllowed(null, """{"agentBrowserPageEnabled":true"""))
        assertFalse(AlphaShareChoices.browserPageAllowed(null, """{"agentBrowserPageEnabled":"false"}"""))
        assertFalse(AlphaShareChoices.browserPageAllowed(null, """{"agentBrowserPageEnabled":null}"""))
        val valid = """{"extra":{"askFirst":true,"images":false},"images":true,"askFirst":false,"shares":["Browser\u0050age"]}"""
        assertFalse(AlphaShareChoices.askBeforeActing(valid))
        assertTrue(AlphaShareChoices.imagesAllowed(valid))
        assertTrue(AlphaShareChoices.browserPageAllowed(valid, null))
    }

    @Test
    fun askBeforeActingPreferenceDecodesAndPropagatesThroughNativeAssistantTransport() = runTest {
        assertFalse(AlphaShareChoices.askBeforeActing(null))
        assertFalse(AlphaShareChoices.askBeforeActing("""{"askFirst":false,"images":true,"shares":[]}"""))
        assertTrue(AlphaShareChoices.askBeforeActing("""{"askFirst":true,"images":false,"shares":[]}"""))
        assertTrue(AlphaShareChoices.askBeforeActing("""{"images":true}"""))
        assertTrue(AlphaShareChoices.askBeforeActing("not json"))
        assertTrue(AlphaShareChoices.askBeforeActing("""{"askFirst":false,"""))
        assertTrue(AlphaShareChoices.askBeforeActing("""{"shares":[}"askFirst":false}"""))

        val onConv = BinderJsonCodec.buildConversationMessageBody(
            prompt = "Delete alarm",
            threadId = "t-ask",
            askBeforeActing = true,
        )
        assertTrue(onConv.contains("\"askBeforeActing\":true"))
        val offConv = BinderJsonCodec.buildConversationMessageBody(
            prompt = "Delete alarm",
            threadId = "t-ask",
            askBeforeActing = false,
        )
        assertFalse(offConv.contains("askBeforeActing"))

        val onChat = BinderJsonCodec.buildConversationMessageBody(
            prompt = "Delete alarm",
            askBeforeActing = true,
        )
        assertTrue(org.json.JSONObject(onChat).getJSONObject("metadata").getBoolean("askBeforeActing"))
        val offChat = BinderJsonCodec.buildConversationMessageBody(
            prompt = "Delete alarm",
            askBeforeActing = false,
        )
        assertFalse(offChat.contains("askBeforeActing"))

        var askFlag = true
        val probe = FakeBinderProbe(
            bindSucceeds = true,
            statusJson = """{"ready":true}""",
            handler = { req ->
                when (req.path) {
                    AlphaBinderContract.PATH_CONVERSATIONS -> BrokerResponseFrame(
                        callId = req.callId,
                        status = 200,
                        bodyJson = """{"conversations":[{"id":"conv-ask"}]}""",
                    )
                    else -> BrokerResponseFrame(
                        callId = req.callId,
                        status = 200,
                        bodyJson = """{"reply":"Please confirm before deleting."}""",
                    )
                }
            },
        )
        val transport = ResilientAlphaAgentTransport(probe = probe, askBeforeActingProvider = { askFlag })
        transport.connect()
        transport.sendAssistantPrompt("Delete my 7am alarm")
        val firstTurn = probe.capturedRequests.last { it.path.contains("/messages") }
        assertTrue(firstTurn.bodyJson.orEmpty().contains("\"askBeforeActing\":true"))

        askFlag = false
        transport.sendAssistantPrompt("Delete my 8am alarm")
        val secondTurn = probe.capturedRequests.last { it.path.contains("/messages") }
        assertFalse(secondTurn.bodyJson.orEmpty().contains("askBeforeActing"))
    }

    @Test
    fun agentBrokerBindFlagsIncludeCapabilitiesOnApi29AndAbove() {
        assertEquals(
            Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES,
            AlphaBinderContract.agentBrokerBindFlags(Build.VERSION_CODES.Q),
        )
        assertEquals(
            Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES,
            AlphaBinderContract.agentBrokerBindFlags(36),
        )
        assertEquals(
            Context.BIND_AUTO_CREATE,
            AlphaBinderContract.agentBrokerBindFlags(Build.VERSION_CODES.P),
        )
    }
}

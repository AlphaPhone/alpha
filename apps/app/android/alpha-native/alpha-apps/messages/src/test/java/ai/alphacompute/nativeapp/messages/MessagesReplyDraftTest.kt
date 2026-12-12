package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesReplyDraftTest {

    private class RecordingSmsProvider : SmsSystemProvider {
        var sendAttempts = 0
        override fun permissionsSnapshot(): SmsPermissionsSnapshot = SmsPermissionsSnapshot(true, true, true)
        override fun readPage(limit: Int, activeThreadId: String?, target: MessageNotice?): MessagePage = MessagePage(emptyList())
        override fun sendUserInitiatedSms(
            destinationAddress: String,
            body: String,
            userInitiatedTap: Boolean,
        ): SmsDispatchOutcome {
            sendAttempts += 1
            return SmsDispatchOutcome.SENT_VIA_CARRIER
        }
    }

    private class FakeReplyDraftProbe(
        var connected: Boolean = true,
        var handler: suspend (BrokerRequestFrame) -> BrokerResponseFrame? = { null },
    ) : BinderBrokerProbe {
        override val ownerSession = kotlinx.coroutines.flow.MutableStateFlow(
            ai.alphacompute.nativeapp.common.ipc.ResidentSession.read(
                """{"state":"running","epoch":1,"ownerScope":"${"f".repeat(64)}"}""",
            ),
        )
        val requests = mutableListOf<BrokerRequestFrame>()
        override val isConnected: Boolean
            get() = connected

        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = connected
        override fun unbind() = Unit

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            requests += frame
            return handler(frame)
        }
    }

    @Test
    fun requestReplyDraftPostsStrictReadThreadSchemaAndPopulatesComposerWithoutSending() = runTest {
        val probe = FakeReplyDraftProbe(connected = true) { frame ->
            assertEquals("POST", frame.method)
            assertEquals(MessagesReplyDraftCodec.PATH_REPLY_DRAFT, frame.path)
            val body = frame.bodyJson.orEmpty()
            assertTrue(body.contains("\"participant\":\"Maya Lin\""))
            assertTrue(body.contains("\"direction\":\"out\",\"date\":1765240000000,\"body\":\"Running 5 min late\""))
            assertTrue(body.contains("\"direction\":\"in\",\"date\":1765240060000,\"body\":\"Still good for 5pm?\""))
            assertTrue(body.contains("\"truncated\":false"))
            BrokerResponseFrame(frame.callId, 200, """{"draft":"Yes, see you at 5:05!"}""")
        }
        val smsProvider = RecordingSmsProvider()
        val thread = MessageThread(
            id = "t-maya",
            senderName = "Maya Lin",
            phoneNumber = "+14155550192",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_765_240_060L,
            timeLabel = "4:55 PM",
            unreadCount = 1,
            messages = listOf(
                MessageBubble(
                    id = "m1",
                    fromMe = true,
                    body = "Running 5 min late",
                    timeLabel = "4:54 PM",
                    timestampEpochMs = 1_765_240_000_000L,
                ),
                MessageBubble(
                    id = "m2",
                    fromMe = false,
                    body = "Still good for 5pm?",
                    timeLabel = "4:55 PM",
                    timestampEpochMs = 1_765_240_060_000L,
                ),
            ),
        )
        val store = MessagesStore(
            smsProvider = smsProvider,
            initialThreads = listOf(thread),
            replyDraftClient = BinderMessagesReplyDraftClient(probe),
        )
        store.openThread("t-maya")

        assertTrue(store.generateAiReplyDraft())
        assertEquals("Yes, see you at 5:05!", store.uiState.value.composerText)
        assertFalse(store.uiState.value.isDraftingReply)
        assertNull(store.uiState.value.replyDraftStatus)
        assertEquals(0, smsProvider.sendAttempts)
        assertEquals(1, probe.requests.size)
    }

    @Test
    fun replyDraftRefusesOwnerLastAndOtpThreadsAndSanitizesParticipantBodyAndOrder() = runTest {
        val probe = FakeReplyDraftProbe(connected = true) { frame ->
            BrokerResponseFrame(frame.callId, 200, """{"draft":null}""")
        }
        val ownerLastThread = MessageThread(
            id = "t-owner-last",
            senderName = "Maya Lin",
            phoneNumber = "+14155550192",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_765_240_060L,
            timeLabel = "Now",
            unreadCount = 0,
            messages = listOf(
                MessageBubble(
                    id = "m1",
                    fromMe = false,
                    body = "See you soon?",
                    timeLabel = "4:54 PM",
                    timestampEpochMs = 1_765_240_000_000L,
                ),
                MessageBubble(
                    id = "m2",
                    fromMe = true,
                    body = "On my way!",
                    timeLabel = "4:55 PM",
                    timestampEpochMs = 1_765_240_060_000L,
                ),
            ),
        )
        val otpThread = MessageThread(
            id = "t-otp",
            senderName = "Bank Alert",
            phoneNumber = "88421",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_765_240_100L,
            timeLabel = "Now",
            unreadCount = 1,
            isVerificationOtp = true,
            messages = listOf(
                MessageBubble(
                    id = "otp-1",
                    fromMe = false,
                    body = "Your verification code is 492817",
                    timeLabel = "Now",
                    timestampEpochMs = 1_765_240_100_000L,
                ),
            ),
        )
        val longMessages = (1..25).map { idx ->
            MessageBubble(
                id = "b-$idx",
                fromMe = idx < 25 && idx % 2 == 0,
                body = "Message $idx",
                timeLabel = "Now",
                timestampEpochMs = 1_765_240_000_000L + idx * 1_000L,
            )
        }
        val longThread = MessageThread(
            id = "t-long",
            senderName = "Alex\u202E" + "x".repeat(160),
            phoneNumber = "+14155550111",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_765_240_025L,
            timeLabel = "Now",
            unreadCount = 1,
            messages = longMessages,
        )
        val preparedLong = requireNotNull(MessagesReplyDraftCodec.prepareRequest(longThread))
        assertTrue(preparedLong.truncated)
        assertEquals(20, preparedLong.messages.size)
        assertEquals("in", preparedLong.messages.last().direction)
        val cleanParticipant = requireNotNull(preparedLong.participant)
        assertTrue(cleanParticipant.length <= MessagesReplyDraftCodec.PARTICIPANT_MAX_UNITS)
        assertFalse(cleanParticipant.contains('\u202E'))

        val dirtyAndUnorderedThread = MessageThread(
            id = "t-dirty",
            senderName = "Sam",
            phoneNumber = "+14155550112",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_765_240_200L,
            timeLabel = "Now",
            unreadCount = 1,
            messages = listOf(
                MessageBubble(
                    id = "later",
                    fromMe = false,
                    body = "Hi\u0007\u2066\n" + "a".repeat(1700),
                    timeLabel = "Now",
                    timestampEpochMs = 1_765_240_200_000L,
                ),
                MessageBubble(
                    id = "earlier",
                    fromMe = true,
                    body = "First",
                    timeLabel = "Now",
                    timestampEpochMs = 1_765_240_100_000L,
                ),
                MessageBubble(
                    id = "only-control",
                    fromMe = true,
                    body = "\u0000\u202E",
                    timeLabel = "Now",
                    timestampEpochMs = 1_765_240_300_000L,
                ),
            ),
        )
        val preparedDirty = requireNotNull(MessagesReplyDraftCodec.prepareRequest(dirtyAndUnorderedThread))
        assertEquals(2, preparedDirty.messages.size)
        assertEquals("out", preparedDirty.messages[0].direction)
        assertEquals("in", preparedDirty.messages[1].direction)
        assertTrue(preparedDirty.messages[1].dateMs >= preparedDirty.messages[0].dateMs)
        assertTrue(preparedDirty.messages[1].body.length <= MessagesReplyDraftCodec.BODY_MAX_UNITS)
        assertFalse(preparedDirty.messages[1].body.contains('\u0007'))
        assertFalse(preparedDirty.messages[1].body.contains('\u2066'))
        assertTrue(preparedDirty.messages[1].body.contains('\n'))

        val encodedLong = MessagesReplyDraftCodec.encodeRequestBody(longThread)
        assertNotNull(encodedLong)
        assertTrue(encodedLong!!.contains("\"truncated\":true"))
        assertFalse(encodedLong.contains("\"Message 1\""))
        assertTrue(encodedLong.contains("\"Message 25\""))

        val store = MessagesStore(
            smsProvider = RecordingSmsProvider(),
            initialThreads = listOf(ownerLastThread, otpThread, longThread),
            replyDraftClient = BinderMessagesReplyDraftClient(probe),
        )

        store.openThread("t-owner-last")
        assertFalse(store.generateAiReplyDraft())
        assertTrue(probe.requests.isEmpty())

        store.openThread("t-otp")
        assertFalse(store.generateAiReplyDraft())
        assertTrue(probe.requests.isEmpty())
        assertEquals("", store.uiState.value.composerText)

        store.openThread("t-long")
        assertFalse(store.generateAiReplyDraft())
        assertEquals(1, probe.requests.size)
        assertEquals("", store.uiState.value.composerText)
        assertEquals("No reply needed for this thread.", store.uiState.value.replyDraftStatus)
    }

    @Test
    fun replyDraftNeverOverwritesExistingOrInFlightOwnerTypedText() = runTest {
        val releaseDraft = CompletableDeferred<BrokerResponseFrame>()
        val requestStarted = CompletableDeferred<Unit>()
        val probe = FakeReplyDraftProbe(connected = true) { frame ->
            requestStarted.complete(Unit)
            releaseDraft.await().copy(callId = frame.callId)
        }
        val thread = MessageThread(
            id = "t-race",
            senderName = "Jordan",
            phoneNumber = "+14155550199",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_765_240_060L,
            timeLabel = "Now",
            unreadCount = 1,
            messages = listOf(
                MessageBubble(
                    id = "m1",
                    fromMe = false,
                    body = "Coffee at 3?",
                    timeLabel = "Now",
                    timestampEpochMs = 1_765_240_060_000L,
                ),
            ),
        )
        val store = MessagesStore(
            smsProvider = RecordingSmsProvider(),
            initialThreads = listOf(thread),
            replyDraftClient = BinderMessagesReplyDraftClient(probe),
        )
        store.openThread("t-race")

        store.updateComposer("Already typing")
        assertFalse(store.generateAiReplyDraft())
        assertTrue(probe.requests.isEmpty())
        assertEquals("Already typing", store.uiState.value.composerText)

        store.updateComposer("")
        val pending = async { store.generateAiReplyDraft() }
        requestStarted.await()
        store.updateComposer("Owner started typing")
        releaseDraft.complete(BrokerResponseFrame("c1", 200, """{"draft":"Sure, 3pm works!"}"""))

        assertFalse(pending.await())
        assertEquals("Owner started typing", store.uiState.value.composerText)
        assertFalse(store.uiState.value.isDraftingReply)

        val pendingAfterReopen = CompletableDeferred<Unit>()
        probe.handler = { frame ->
            pendingAfterReopen.await()
            BrokerResponseFrame(frame.callId, 200, """{"draft":"Outdated"}""")
        }
        store.updateComposer("")
        val original = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.generateAiReplyDraft() }
        store.closeThread()
        store.openThread(thread.id)
        pendingAfterReopen.complete(Unit)
        assertFalse(original.await())
        assertEquals("", store.uiState.value.composerText)
        assertFalse(store.uiState.value.isDraftingReply)
    }

    @Test
    fun replyDraftRethrowsCancellationAndResetsDraftingStateCleanly() = runTest {
        val gate = CompletableDeferred<BrokerResponseFrame>()
        val started = CompletableDeferred<Unit>()
        val probe = FakeReplyDraftProbe(connected = true) { _ ->
            started.complete(Unit)
            gate.await()
        }
        val thread = MessageThread(
            id = "t-cancel",
            senderName = "Jordan",
            phoneNumber = "+14155550199",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_765_240_060L,
            timeLabel = "Now",
            unreadCount = 1,
            messages = listOf(
                MessageBubble(
                    id = "m1",
                    fromMe = false,
                    body = "Still good for dinner?",
                    timeLabel = "Now",
                    timestampEpochMs = 1_765_240_060_000L,
                ),
            ),
        )
        val store = MessagesStore(
            smsProvider = RecordingSmsProvider(),
            initialThreads = listOf(thread),
            replyDraftClient = BinderMessagesReplyDraftClient(probe),
        )
        store.openThread("t-cancel")

        val job = launch { store.generateAiReplyDraft() }
        started.await()
        assertTrue(store.uiState.value.isDraftingReply)

        job.cancelAndJoin()
        assertFalse(store.uiState.value.isDraftingReply)
        assertNull(store.uiState.value.replyDraftStatus)

        val throwingProbe = FakeReplyDraftProbe(connected = true) { _ ->
            throw CancellationException("caller cancelled")
        }
        val throwingStore = MessagesStore(
            smsProvider = RecordingSmsProvider(),
            initialThreads = listOf(thread),
            replyDraftClient = BinderMessagesReplyDraftClient(throwingProbe),
        )
        throwingStore.openThread("t-cancel")
        var caughtCancellation = false
        try {
            throwingStore.generateAiReplyDraft()
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
        assertFalse(throwingStore.uiState.value.isDraftingReply)
        assertNull(throwingStore.uiState.value.replyDraftStatus)
    }
}

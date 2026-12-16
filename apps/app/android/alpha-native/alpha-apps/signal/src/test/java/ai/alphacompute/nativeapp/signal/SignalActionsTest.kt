package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonObject
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalActionsTest {

    private class RecordingSignalProbe : SignalAppTest.VerifiedProbe {
        val requests = mutableListOf<Pair<String, JsonObject?>>()
        var beforeEditResponse: () -> Unit = {}
        var failReadWith502 = false
        var failReplyWithReason: String? = null

        var delayedReply: CompletableDeferred<Unit>? = null
        override val isConnected: Boolean = true

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() {}

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            val path = frame.path.substringBefore('?')
            val body = JsonParser.parseObjectOrNull(frame.bodyJson)
            requests.add(path to body)
            if (path == "/api/signal/account/reply") delayedReply?.await()
            return when (path) {
                "/api/signal/account/status" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"configured":true,"now":1700000100000,"auth":{"stage":"Authenticated","mode":"Linked","trouble":"Fine"},"profile":{"aci":"aci:me","displayName":"Nubs","deviceId":2,"deviceName":"Alpha Phone"}}""",
                )
                "/api/signal/account/chats" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"chats":[{"chat":"aci:bob","title":"Bob","kind":"DirectMessage","unread":3,"pinned":false,"muted":false,"archived":false,"blocked":false,"requestState":"Accepted","safetyState":"Verified","disappearingSeconds":0,"isMember":true,"isAdmin":false,"adminOnly":false}],"unread":3}""",
                )
                "/api/signal/account/history" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                    {
                      "messages": [
                        {"id":101,"chat":"aci:bob","senderId":"aci:bob","senderName":"Bob","timestamp":1700000001000,"text":"Meet at 5?","out":false,"reactions":[{"emoji":"\uD83D\uDC40","count":1,"chosen":false}]},
                        {"id":102,"chat":"aci:bob","senderId":"aci:me","senderName":"You","timestamp":1700000002000,"text":"Sounds good","out":true,"replyTo":101,"quote":{"id":101,"author":"Bob","text":"Meet at 5?"},"editCount":1,"reactions":[]}
                      ]
                    }
                    """.trimIndent(),
                )
                "/api/signal/account/proposals" -> BrokerResponseFrame(frame.callId, 200, """{}""")
                "/api/signal/account/front" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                "/api/signal/account/read" -> {
                    if (failReadWith502) {
                        BrokerResponseFrame(
                            frame.callId,
                            502,
                            """{"error":{"code":"NOT_SUPPORTED_ON_ANDROID_BRIDGE","message":"Not supported"}}""",
                        )
                    } else {
                        BrokerResponseFrame(frame.callId, 200, """{"chat":"aci:bob","unread":0,"readUpTo":102}""")
                    }
                }
                "/api/signal/account/reply" -> {
                    val reason = failReplyWithReason
                    if (reason != null) {
                        failReplyWithReason = null
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"not-delivered","reason":"$reason"}""")
                    } else {
                        val replyTo = body?.longOrNull("replyTo") ?: 101L
                        val text = body?.stringOrNull("text").orEmpty()
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"outcome":"delivered","message":{"id":103,"chat":"aci:bob","senderId":"aci:me","senderName":"You","timestamp":1700000003000,"text":"$text","out":true,"replyTo":$replyTo,"quote":{"id":$replyTo,"author":"Bob","text":"Meet at 5?"},"reactions":[]}}""",
                        )
                    }
                }
                "/api/signal/account/react" -> {
                    val msgId = body?.longOrNull("message") ?: 101L
                    val emoji = body?.stringOrNull("emoji").orEmpty()
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"outcome":"delivered","message":{"id":$msgId,"chat":"aci:bob","senderId":"aci:bob","senderName":"Bob","timestamp":1700000001000,"text":"Meet at 5?","out":false,"reactions":[{"emoji":"$emoji","count":1,"chosen":true}]}}""",
                    )
                }
                "/api/signal/account/edit" -> {
                    beforeEditResponse()
                    val msgId = body?.longOrNull("message") ?: 102L
                    val text = body?.stringOrNull("text").orEmpty()
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"outcome":"delivered","message":{"id":$msgId,"chat":"aci:bob","senderId":"aci:me","senderName":"You","timestamp":1700000002000,"text":"$text","out":true,"editCount":2,"reactions":[]}}""",
                    )
                }
                "/api/signal/account/delete" -> {
                    val msgId = body?.longOrNull("message") ?: 102L
                    val forEveryone = body?.boolOrNull("forEveryone") == true
                    if (forEveryone) {
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"outcome":"delivered","message":{"id":$msgId,"chat":"aci:bob","senderId":"aci:me","senderName":"You","timestamp":1700000002000,"text":"","out":true,"deletedForEveryone":true,"reactions":[]}}""",
                        )
                    } else {
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"delivered"}""")
                    }
                }
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Missing"}}""")
            }
        }
    }

    @Test
    fun parseMessageReadsReplyToQuoteReactionsEditedAndOpenChatMarksRead() = runTest {
        val probe = RecordingSignalProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "signal-actions-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        store.refreshStatusAndData()
        assertEquals(3, store.uiState.value.chats.first().unreadCount)

        store.openChat("aci:bob")

        val readReq = probe.requests.lastOrNull { it.first == "/api/signal/account/read" }
        assertNotNull(readReq)
        assertEquals("aci:bob", readReq?.second?.stringOrNull("chat"))
        assertEquals(102L, readReq?.second?.longOrNull("upTo"))
        assertEquals(0, store.uiState.value.chats.first().unreadCount)

        val first = store.uiState.value.messages.first { it.id == "101" }
        val second = store.uiState.value.messages.first { it.id == "102" }
        assertEquals(1, first.reactions.size)
        assertEquals("\uD83D\uDC40", first.reactions.first().emoji)
        assertEquals("101", second.replyTo)
        assertEquals("Bob", second.quote?.author)
        assertTrue(second.edited)
    }

    @Test
    fun openChatSilentlyIgnores502MarkReadOnAndroidBridge() = runTest {
        val probe = RecordingSignalProbe().apply { failReadWith502 = true }
        val client = BinderResidentAgentClient(probe, clientTag = "signal-actions-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        store.refreshStatusAndData()
        store.openChat("aci:bob")

        assertNull(store.uiState.value.errorBanner)
        assertFalse(store.uiState.value.notOffered)
        assertEquals(2, store.uiState.value.messages.size)
    }

    @Test
    fun replyReactEditAndDeleteSendExactWirePayloadsAndUpdateState() = runTest {
        val probe = RecordingSignalProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "signal-actions-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        store.refreshStatusAndData()
        store.openChat("aci:bob")

        val peerMsg = store.uiState.value.messages.first { it.id == "101" }
        val ownMsg = store.uiState.value.messages.first { it.id == "102" }

        store.startReply(peerMsg)
        store.updateComposer("On my way")
        probe.failReplyWithReason = "Safety number changed"
        assertFalse(store.sendMessage(userInitiatedTap = true))
        assertEquals("Safety number changed", store.uiState.value.errorBanner)
        assertEquals("101", store.uiState.value.replyingToMessage?.id)

        assertTrue(store.sendMessage(userInitiatedTap = true))
        val replyReq = probe.requests.lastOrNull { it.first == "/api/signal/account/reply" }
        assertNotNull(replyReq)
        assertEquals("aci:bob", replyReq?.second?.stringOrNull("chat"))
        assertEquals(101L, replyReq?.second?.longOrNull("replyTo"))
        assertEquals("On my way", replyReq?.second?.stringOrNull("text"))
        assertNull(store.uiState.value.replyingToMessage)

        assertTrue(store.reactToMessage("101", "\uD83D\uDC4D"))
        val reactReq = probe.requests.lastOrNull { it.first == "/api/signal/account/react" }
        assertNotNull(reactReq)
        assertEquals(101L, reactReq?.second?.longOrNull("message"))
        assertEquals("\uD83D\uDC4D", reactReq?.second?.stringOrNull("emoji"))
        assertTrue(store.uiState.value.messages.first { it.id == "101" }.reactions.first().chosen)

        store.startEdit(peerMsg)
        assertNull(store.uiState.value.editingMessage)

        store.startEdit(ownMsg)
        store.updateComposer("Sounds even better")
        probe.beforeEditResponse = { store.updateComposer("One more correction") }
        assertTrue(store.sendMessage(userInitiatedTap = true))
        val editReq = probe.requests.lastOrNull { it.first == "/api/signal/account/edit" }
        assertNotNull(editReq)
        assertEquals(102L, editReq?.second?.longOrNull("message"))
        assertEquals("Sounds even better", editReq?.second?.stringOrNull("text"))
        assertEquals("Sounds even better", store.uiState.value.messages.first { it.id == "102" }.text)

        assertEquals("One more correction", store.uiState.value.composerText)
        assertEquals(store.uiState.value.messages.single { it.id == "102" }, store.uiState.value.editingMessage)
        probe.beforeEditResponse = {}
        assertTrue(store.sendMessage(userInitiatedTap = true))
        val edits = probe.requests.filter { it.first == "/api/signal/account/edit" }
        assertEquals(listOf(102L, 102L), edits.map { it.second?.longOrNull("message") })
        assertEquals("One more correction", edits.last().second?.stringOrNull("text"))
        assertFalse(probe.requests.any { it.first == "/api/signal/account/send" })
        assertNull(store.uiState.value.editingMessage)
        assertEquals("", store.uiState.value.composerText)

        store.requestDeleteMessage(ownMsg)
        assertTrue(store.confirmDeleteMessage(forEveryone = true))
        val delEveryoneReq = probe.requests.lastOrNull { it.first == "/api/signal/account/delete" }
        assertEquals(102L, delEveryoneReq?.second?.longOrNull("message"))
        assertEquals(true, delEveryoneReq?.second?.boolOrNull("forEveryone"))
        assertTrue(store.uiState.value.messages.first { it.id == "102" }.deletedForEveryone)

        store.requestDeleteMessage(peerMsg)
        assertTrue(store.confirmDeleteMessage(forEveryone = true))
        val delPeerReq = probe.requests.lastOrNull { it.first == "/api/signal/account/delete" }
        assertEquals(101L, delPeerReq?.second?.longOrNull("message"))
        assertEquals(false, delPeerReq?.second?.boolOrNull("forEveryone"))
        assertFalse(store.uiState.value.messages.any { it.id == "101" })
    }

    @Test
    fun lateDeliveryAfterReturningToTheSameConversationPreservesTheNewDraft() = runTest {
        val probe = RecordingSignalProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "signal-actions-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat("aci:bob")
        store.startReply(store.uiState.value.messages.first { it.id == "101" })
        store.updateComposer("Earlier draft")
        val reply = CompletableDeferred<Unit>()
        probe.delayedReply = reply
        val send = async(start = CoroutineStart.UNDISPATCHED) { store.sendMessage(userInitiatedTap = true) }
        assertFalse(send.isCompleted)
        store.closeChat()
        store.openChat("aci:bob")
        store.updateComposer("New draft")
        reply.complete(Unit)
        assertTrue(send.await())
        assertEquals("New draft", store.uiState.value.composerText)
        assertFalse(store.uiState.value.sendingMessage)
    }
}

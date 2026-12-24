package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonNumber
import ai.alphacompute.nativeapp.chatkit.JsonObject
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import java.util.Base64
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

class TelegramMessageActionsTest {

    private class RecordingTelegramProbe : TelegramAppTest.VerifiedProbe {
        val requests = mutableListOf<Pair<String, JsonObject?>>()
        var nextEditOutcome = "delivered"
        var nextReactOutcome = "delivered"
        var nextDeleteOutcome = "delivered"
        var nextMediaOutcome = "delivered"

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
            if (path == "/api/telegram/account/send-media") delayedReply?.await()
            return when (path) {
                "/api/telegram/account/status" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"configured":true,"now":1700000100000,"auth":{"stage":"Authenticated","work":"Idle","trouble":"Fine"},"user":{"id":1001,"firstName":"Nubs"}}""",
                )
                "/api/telegram/account/chats" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"chats":[{"chat":"user:42","title":"Ada","kind":"DirectMessage","unread":0,"mentions":0,"pinned":false,"archived":false,"muteUntil":0,"canPost":true}],"unread":0,"mentions":0}""",
                )
                "/api/telegram/account/history" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                    {
                      "messages": [
                        {"id":9,"chat":"user:42","date":1700000000,"text":"","out":true,"media":{"kind":"document","id":"77","mime":"application/pdf","size":1024,"name":"report.pdf"},"reactions":[]},
                        {"id":10,"chat":"user:42","date":1700000001,"text":"Hello there","out":false,"fromName":"Ada","reactions":[]},
                        {"id":11,"chat":"user:42","date":1700000002,"text":"My draft note","out":true,"reactions":[]}
                      ]
                    }
                    """.trimIndent(),
                )
                "/api/telegram/account/proposals" -> BrokerResponseFrame(frame.callId, 200, """{}""")
                "/api/telegram/account/front" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                "/api/telegram/account/read" -> BrokerResponseFrame(
                    frame.callId, 200, """{"chat":"user:42","readUpTo":11,"unread":0}""",
                )
                "/api/telegram/account/send" -> {
                    val text = body?.stringOrNull("text").orEmpty()
                    val replyTo = body?.longOrNull("replyTo")
                    val replyJson = if (replyTo != null) ""","replyTo":$replyTo""" else ""
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"outcome":"delivered","message":{"id":12,"chat":"user:42","date":1700000003,"text":"$text","out":true$replyJson,"reactions":[]}}""",
                    )
                }
                "/api/telegram/account/edit" -> {
                    if (nextEditOutcome != "delivered") {
                        val out = nextEditOutcome
                        nextEditOutcome = "delivered"
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"$out","reason":"Edit window expired"}""")
                    } else {
                        val id = body?.longOrNull("message") ?: 11L
                        val text = body?.stringOrNull("text").orEmpty()
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"outcome":"delivered","message":{"id":$id,"chat":"user:42","date":1700000002,"text":"$text","out":true,"editDate":1700000009,"reactions":[]}}""",
                        )
                    }
                }
                "/api/telegram/account/delete" -> {
                    if (nextDeleteOutcome != "delivered") {
                        val out = nextDeleteOutcome
                        nextDeleteOutcome = "delivered"
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"$out","reason":"Delete refused"}""")
                    } else {
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"delivered"}""")
                    }
                }
                "/api/telegram/account/react" -> {
                    if (nextReactOutcome != "delivered") {
                        val out = nextReactOutcome
                        nextReactOutcome = "delivered"
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"$out","reason":"Reaction not allowed"}""")
                    } else {
                        val id = body?.longOrNull("message") ?: 10L
                        val emoji = body?.stringOrNull("emoji").orEmpty()
                        val reactions = if (emoji.isEmpty()) "" else """{"emoji":"$emoji","count":1,"chosen":true}"""
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"outcome":"delivered","message":{"id":$id,"chat":"user:42","date":1700000001,"text":"Hello there","out":${id == 3L},"fromName":"Ada","reactions":[$reactions]}}""",
                        )
                    }
                }
                "/api/telegram/account/search" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"chats":[],"messages":[{"id":3,"chat":"user:42","date":1690000000,"text":"Hello there","out":true,"reactions":[]}]}""",
                )
                "/api/telegram/account/forward" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"outcome":"delivered","messages":[{"id":99,"chat":"user:42","date":1700000010,"text":"Hello there","out":true}]}""",
                )
                "/api/telegram/account/pin" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"outcome":"delivered","chat":"user:42","message":${body?.longOrNull("message")},"pinned":${body?.boolOrNull("unpin") != true}}""",
                )
                "/api/telegram/account/send-media" -> {
                    if (nextMediaOutcome != "delivered") {
                        val out = nextMediaOutcome
                        nextMediaOutcome = "delivered"
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"$out","reason":"Media blocked"}""")
                    } else {
                        val caption = body?.stringOrNull("caption").orEmpty()
                        val replyTo = body?.longOrNull("replyTo")
                        val replyJson = if (replyTo != null) ""","replyTo":$replyTo""" else ""
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"outcome":"delivered","message":{"id":13,"chat":"user:42","date":1700000004,"text":"$caption","out":true$replyJson,"media":{"kind":"photo","name":"pic.png"},"reactions":[]}}""",
                        )
                    }
                }
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Missing"}}""")
            }
        }
    }

    @Test
    fun replyFlowPopulatesReplyToOnSendAndClearsAfterSuccess() = runTest {
        val probe = RecordingTelegramProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "telegram-actions-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))

        store.refreshStatusAndData()
        store.openChat("user:42")

        val incoming = store.uiState.value.messages.first { it.id == 10L }
        store.startReply(incoming)
        assertEquals(10L, store.uiState.value.replyingToMessage?.id)

        store.updateComposer("Got it, thanks")
        assertTrue(store.sendMessage(userInitiatedTap = true))

        val sendReq = probe.requests.lastOrNull { it.first == "/api/telegram/account/send" }
        assertNotNull(sendReq)
        assertEquals("user:42", sendReq?.second?.stringOrNull("chat"))
        assertEquals("Got it, thanks", sendReq?.second?.stringOrNull("text"))
        assertEquals(10L, sendReq?.second?.longOrNull("replyTo"))
        assertNull(store.uiState.value.replyingToMessage)
        assertEquals("", store.uiState.value.composerText)
        assertEquals(10L, store.uiState.value.messages.last().replyTo)
    }

    @Test
    fun anotherChatCannotSupplyAReplyEditDeletionOrReactionTarget() = runTest {
        val probe = RecordingTelegramProbe()
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "stale")))
        store.refreshStatusAndData()
        store.openChat("user:42")
        val original = store.uiState.value.messages.first { it.out }
        val other = original.copy(chat = "user:43")
        val before = probe.requests.size
        store.startReply(other)
        store.startEdit(other)
        store.requestDeleteMessage(other)
        assertFalse(store.reactToMessage(9999L, "👍"))
        assertNull(store.uiState.value.replyingToMessage)
        assertNull(store.uiState.value.editingMessage)
        assertNull(store.uiState.value.pendingDeleteMessage)
        store.updateComposer("Do not overwrite")
        store.startEdit(original)
        assertNull(store.uiState.value.editingMessage)
        assertEquals("Do not overwrite", store.uiState.value.composerText)
        assertEquals(before, probe.requests.size)
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun editDeleteAndReactSendExactWirePayloadsAndUpdateFeed() = runTest {
        val probe = RecordingTelegramProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "telegram-actions-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))

        store.refreshStatusAndData()
        store.openChat("user:42")

        val peerMsg = store.uiState.value.messages.first { it.id == 10L }
        val ownMsg = store.uiState.value.messages.first { it.id == 11L }

        store.startEdit(peerMsg)
        assertNull(store.uiState.value.editingMessage)

        store.startEdit(ownMsg)
        assertEquals(11L, store.uiState.value.editingMessage?.id)
        store.updateComposer("My updated note")
        assertTrue(store.sendMessage(userInitiatedTap = true))

        val editReq = probe.requests.lastOrNull { it.first == "/api/telegram/account/edit" }
        assertNotNull(editReq)
        assertEquals("user:42", editReq?.second?.stringOrNull("chat"))
        assertEquals(11L, editReq?.second?.longOrNull("message"))
        assertEquals("My updated note", editReq?.second?.stringOrNull("text"))
        assertNull(store.uiState.value.editingMessage)
        assertEquals("My updated note", store.uiState.value.messages.first { it.id == 11L }.text)
        assertNotNull(store.uiState.value.messages.first { it.id == 11L }.editDateSec)

        val uncaptionedFile = store.uiState.value.messages.first { it.id == 9L }
        assertEquals("[report.pdf]", uncaptionedFile.previewText)
        store.startEdit(uncaptionedFile)
        assertEquals(9L, store.uiState.value.editingMessage?.id)
        assertEquals("", store.uiState.value.composerText)
        store.cancelEdit()

        assertTrue(store.reactToMessage(10L, "\uD83D\uDC4D"))
        val reactReq = probe.requests.lastOrNull { it.first == "/api/telegram/account/react" }
        assertNotNull(reactReq)
        assertEquals("user:42", reactReq?.second?.stringOrNull("chat"))
        assertEquals(10L, reactReq?.second?.longOrNull("message"))
        assertEquals("\uD83D\uDC4D", reactReq?.second?.stringOrNull("emoji"))
        val reacted = store.uiState.value.messages.first { it.id == 10L }
        assertEquals(1, reacted.reactions.size)
        assertTrue(reacted.reactions.first().chosen)
        assertTrue(store.reactToMessage(10L, "\uD83D\uDC4D"))
        assertEquals("", probe.requests.last { it.first.endsWith("/react") }.second?.stringOrNull("emoji"))
        assertTrue(store.uiState.value.messages.first { it.id == 10L }.reactions.isEmpty())

        store.requestDeleteMessage(ownMsg)
        assertTrue(store.confirmDeleteMessage())
        val deleteReq = probe.requests.lastOrNull { it.first == "/api/telegram/account/delete" }
        assertNotNull(deleteReq)
        assertEquals("user:42", deleteReq?.second?.stringOrNull("chat"))
        val deletedIds = deleteReq?.second?.arrayOrNull("messages")?.items?.mapNotNull { (it as? JsonNumber)?.asLongOrNull() }
        assertEquals(listOf(11L), deletedIds)
        assertFalse(store.uiState.value.messages.any { it.id == 11L })

        suspend fun findOlder(): TelegramMessage {
            store.setInChatSearchOpen(true)
            store.updateInChatSearchQuery("Hello")
            assertTrue(store.runInChatSearch())
            return store.uiState.value.inChatSearchHits.single()
        }
        fun lastTarget(route: String) = probe.requests.last { it.first.endsWith(route) }.second?.longOrNull("message")
        val older = findOlder()
        assertTrue(store.reactToMessage(older.id, "\uD83D\uDC4D"))
        assertEquals(3L, lastTarget("/react"))
        assertTrue(store.uiState.value.inChatSearchHits.single().reactions.single().chosen)
        assertTrue(store.pinMessage(older.id))
        assertEquals(3L, lastTarget("/pin"))
        store.openForwardSheet(older)
        assertTrue(store.forwardMessageTo("user:42"))
        store.startReply(older)
        assertEquals(3L, store.uiState.value.replyingToMessage?.id)
        store.cancelReply()
        store.startEdit(older)
        store.updateComposer("Hello again")
        assertTrue(store.sendMessage())
        assertEquals(3L, lastTarget("/edit"))
        assertEquals("Hello again", store.uiState.value.inChatSearchHits.single().text)
        store.startEdit(store.uiState.value.inChatSearchHits.single())
        store.setInChatSearchOpen(false)
        store.updateComposer("Hello once more")
        assertTrue(store.sendMessage())
        store.requestDeleteMessage(findOlder())
        assertTrue(store.confirmDeleteMessage())
        assertTrue(store.uiState.value.inChatSearchHits.isEmpty())
    }

    @Test
    fun mediaPolicyAndSendMediaValidateMimeSizeAndPostExactPayload() = runTest {
        val (badPhoto, badPhotoErr) = TelegramMediaPolicy.validate(
            bytes = byteArrayOf(1, 2, 3),
            rawFileName = "doc.pdf",
            rawMime = "application/pdf",
            requestedKind = TelegramMediaKind.PHOTO,
        )
        assertNull(badPhoto)
        assertEquals("Photos must be JPEG, PNG, or WebP.", badPhotoErr)

        val (badType, badTypeErr) = TelegramMediaPolicy.validate(
            bytes = byteArrayOf(1, 2, 3),
            rawFileName = "app.exe",
            rawMime = "application/x-msdownload",
            requestedKind = TelegramMediaKind.FILE,
        )
        assertNull(badType)
        assertNotNull(badTypeErr)

        val (tooBig, tooBigErr) = TelegramMediaPolicy.validate(
            bytes = ByteArray(TelegramMediaPolicy.MAX_MEDIA_BYTES + 1),
            rawFileName = "big.png",
            rawMime = "image/png",
            requestedKind = TelegramMediaKind.PHOTO,
        )
        assertNull(tooBig)
        assertEquals("Attachments must be 4 MB or smaller.", tooBigErr)

        val bytes = byteArrayOf(9, 8, 7, 6)
        val (validPhoto, validErr) = TelegramMediaPolicy.validate(
            bytes = bytes,
            rawFileName = "../camera/pic.png",
            rawMime = "image/png",
            requestedKind = TelegramMediaKind.PHOTO,
        )
        assertNull(validErr)
        assertNotNull(validPhoto)
        assertEquals("pic.png", validPhoto!!.fileName)

        val probe = RecordingTelegramProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "telegram-actions-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))

        store.refreshStatusAndData()
        store.openChat("user:42")
        val target = store.uiState.value.messages.first { it.id == 10L }
        store.startReply(target)
        assertTrue(store.stageMedia(validPhoto))
        store.updateComposer("Look at this")

        probe.nextMediaOutcome = "not-delivered"
        assertFalse(store.sendMessage(userInitiatedTap = true))
        assertEquals("Media blocked", store.uiState.value.errorBanner)
        assertNotNull(store.uiState.value.pendingMedia)

        assertTrue(store.sendMessage(userInitiatedTap = true))
        val mediaReq = probe.requests.lastOrNull { it.first == "/api/telegram/account/send-media" }
        assertNotNull(mediaReq)
        assertEquals("user:42", mediaReq?.second?.stringOrNull("chat"))
        assertEquals("photo", mediaReq?.second?.stringOrNull("kind"))
        assertEquals("image/png", mediaReq?.second?.stringOrNull("mime"))
        assertEquals("pic.png", mediaReq?.second?.stringOrNull("fileName"))
        assertEquals("Look at this", mediaReq?.second?.stringOrNull("caption"))
        assertEquals(10L, mediaReq?.second?.longOrNull("replyTo"))
        assertEquals(Base64.getEncoder().encodeToString(bytes), mediaReq?.second?.stringOrNull("base64"))
        assertNull(store.uiState.value.pendingMedia)
        assertNull(store.uiState.value.replyingToMessage)
        assertEquals("", store.uiState.value.composerText)
    }

    @Test
    fun lateDeliveryAfterReturningToTheSameConversationPreservesTheNewDraft() = runTest {
        val probe = RecordingTelegramProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "telegram-actions-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()
        store.openChat("user:42")
        val media = TelegramMediaPolicy.validate(byteArrayOf(4, 2), "photo.png", "image/png", TelegramMediaKind.PHOTO).first
        assertTrue(store.stageMedia(requireNotNull(media)))
        store.updateComposer("Earlier draft")
        val reply = CompletableDeferred<Unit>()
        probe.delayedReply = reply
        val send = async(start = CoroutineStart.UNDISPATCHED) { store.sendMessage(userInitiatedTap = true) }
        assertFalse(send.isCompleted)
        store.closeChat()
        store.openChat("user:42")
        store.updateComposer("New draft")
        reply.complete(Unit)
        assertTrue(send.await())
        assertEquals("New draft", store.uiState.value.composerText)
        assertFalse(store.uiState.value.sendingMedia)
    }
}

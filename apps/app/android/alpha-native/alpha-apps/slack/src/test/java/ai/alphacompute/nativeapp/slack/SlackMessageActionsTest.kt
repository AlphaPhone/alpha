package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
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

class SlackMessageActionsTest {

    private class RecordingSlackProbe : SlackAppTest.VerifiedProbe {
        val requests = mutableListOf<Pair<String, JsonObject?>>()
        var failNextUploadWith: String? = null
        var messagesJson: MutableList<String> = mutableListOf(
            """{"ts":"1700000001.000100","user":"U2","userName":"Ana","text":"Peer note","replyCount":0,"reactions":[],"edited":false,"own":false}""",
            """{"ts":"1700000002.000200","user":"U1","userName":"Nubs","text":"Original own text","replyCount":1,"reactions":[],"files":[{"id":"F1","name":"spec.pdf","title":"Release Spec","mimeType":"application/pdf","size":2048}],"edited":false,"own":true}""",
        )

        var historyRows = 2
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
            if (path == "/api/slack/accounts/T1/channels/C1/files") delayedReply?.await()
            return when (path) {
                "/api/slack/accounts" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"accounts":[{"accountId":"T1","teamId":"T1","teamName":"Acme","userId":"U1","userName":"nubs"}],"signIn":"available"}""",
                )
                "/api/slack/accounts/T1/conversations" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"conversations":[{"id":"C1","kind":"channel","name":"design","title":"design","latestTs":"1700000002.000200","unread":0,"mentions":0,"threadReplies":0,"muted":false}]}""",
                )
                "/api/slack/accounts/T1/conversations/C1/history" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"messages":[${messagesJson.take(historyRows).joinToString(",")}]}""",
                )
                "/api/slack/accounts/T1/conversations/C1/replies" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"messages":[${messagesJson.last()}]}""",
                )
                "/api/slack/accounts/T1/conversations/C1/mark",
                "/api/slack/front",
                "/api/slack/drafts",
                "/api/slack/accounts/T1/users",
                -> BrokerResponseFrame(frame.callId, 200, """{"ok":true,"drafts":[],"users":[]}""")
                "/api/slack/accounts/T1/messages/edit" -> {
                    val ts = body?.stringOrNull("ts").orEmpty()
                    val text = body?.stringOrNull("text").orEmpty()
                    messagesJson = messagesJson.map { raw ->
                        if (raw.contains(""""ts":"$ts"""")) {
                            """{"ts":"$ts","user":"U1","userName":"Nubs","text":"$text","replyCount":1,"reactions":[],"edited":true,"own":true}"""
                        } else {
                            raw
                        }
                    }.toMutableList()
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                "/api/slack/accounts/T1/messages/delete" -> {
                    val ts = body?.stringOrNull("ts").orEmpty()
                    messagesJson.removeAll { it.contains(""""ts":"$ts"""") }
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                "/api/slack/accounts/T1/channels/C1/files" -> {
                    val err = failNextUploadWith
                    if (err != null) {
                        failNextUploadWith = null
                        BrokerResponseFrame(frame.callId, 400, """{"error":{"code":"SLACK_UPLOAD_FAILED","message":"$err"}}""")
                    } else {
                        val name = body?.stringOrNull("fileName").orEmpty()
                        val mime = body?.stringOrNull("mimeType").orEmpty()
                        val threadTs = body?.stringOrNull("threadTs")
                        val size = Base64.getDecoder().decode(body?.stringOrNull("base64").orEmpty()).size
                        val threadField = if (threadTs != null) ""","threadTs":"$threadTs"""" else ""
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"ok":true,"fileId":"F99","fileName":"$name","mimeType":"$mime","size":$size,"channelId":"C1"$threadField}""",
                        )
                    }
                }
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Missing"}}""")
            }
        }
    }

    @Test
    fun staleSlackMessageActionsDoNotSendRequestsOrReplaceTheDraft() = runTest {
        val probe = RecordingSlackProbe()
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "stale")))
        store.refreshAll()
        store.openConversation("C1")
        val original = store.uiState.value.messages.first { it.own }
        val stale = original.copy(ts = "9999.000009")
        val before = probe.requests.size
        store.beginEditMessage(stale)
        store.requestDeleteMessage(stale)
        store.toggleReaction(stale.ts, "fire", false)
        assertNull(store.uiState.value.editingMessage)
        assertNull(store.uiState.value.pendingDeleteMessage)
        store.updateComposer("Keep this text")
        store.beginEditMessage(original)
        assertNull(store.uiState.value.editingMessage)
        assertEquals("Keep this text", store.uiState.value.composerText)
        assertEquals(before, probe.requests.size)
    }

    // spec/app/slack/index.md, "Story: Open Slack from its notice"
    @Test
    fun threadParentOlderThanTheLoadedHistoryKeepsItsActions() = runTest {
        val probe = RecordingSlackProbe().apply { historyRows = 1 }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "older-parent")))
        store.refreshAll()
        store.openConversation("C1")
        store.openThread("1700000002.000200")
        val parent = store.uiState.value.threadReplies.single()
        assertFalse(store.uiState.value.messages.any { it.ts == parent.ts })
        store.beginEditMessage(parent)
        assertEquals(parent, store.uiState.value.editingMessage)
        store.cancelEditMessage()
        store.requestDeleteMessage(parent)
        assertEquals(parent, store.uiState.value.pendingDeleteMessage)
        store.toggleReaction(parent.ts, "fire", false)
        assertEquals(parent.ts, probe.requests.last { it.first.endsWith("/reactions") }.second?.stringOrNull("ts"))
    }

    @Test
    fun editMessageSendsExactWirePathAndRefusesPeerMessage() = runTest {
        val probe = RecordingSlackProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "slack-actions-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))

        store.refreshAll()
        store.openConversation("C1")

        val peerMsg = store.uiState.value.messages.first { !it.own }
        val ownMsg = store.uiState.value.messages.first { it.own }
        assertEquals(1, ownMsg.files.size)
        assertEquals("Release Spec", ownMsg.files.first().displayName)

        store.beginEditMessage(peerMsg)
        assertNull(store.uiState.value.editingMessage)

        store.beginEditMessage(ownMsg)
        assertEquals(ownMsg.ts, store.uiState.value.editingMessage?.ts)
        assertEquals("Original own text", store.uiState.value.composerText)

        store.updateComposer("Updated own text")
        assertTrue(store.sendMessage(userInitiatedTap = true))

        val editReq = probe.requests.firstOrNull { it.first == "/api/slack/accounts/T1/messages/edit" }
        assertNotNull(editReq)
        assertEquals("C1", editReq?.second?.stringOrNull("channel"))
        assertEquals(ownMsg.ts, editReq?.second?.stringOrNull("ts"))
        assertEquals("Updated own text", editReq?.second?.stringOrNull("text"))

        assertNull(store.uiState.value.editingMessage)
        assertEquals("", store.uiState.value.composerText)
        val refreshedOwn = store.uiState.value.messages.first { it.ts == ownMsg.ts }
        assertEquals("Updated own text", refreshedOwn.text)
        assertTrue(refreshedOwn.edited)
    }

    @Test
    fun deleteMessageRequiresOwnMessageSendsExactPathAndRemovesFromFeed() = runTest {
        val probe = RecordingSlackProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "slack-actions-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))

        store.refreshAll()
        store.openConversation("C1")

        val peerMsg = store.uiState.value.messages.first { !it.own }
        val ownMsg = store.uiState.value.messages.first { it.own }

        store.requestDeleteMessage(peerMsg)
        assertNull(store.uiState.value.pendingDeleteMessage)

        store.requestDeleteMessage(ownMsg)
        assertEquals(ownMsg.ts, store.uiState.value.pendingDeleteMessage?.ts)

        assertTrue(store.confirmDeleteMessage())

        val delReq = probe.requests.firstOrNull { it.first == "/api/slack/accounts/T1/messages/delete" }
        assertNotNull(delReq)
        assertEquals("C1", delReq?.second?.stringOrNull("channel"))
        assertEquals(ownMsg.ts, delReq?.second?.stringOrNull("ts"))
        assertNull(store.uiState.value.pendingDeleteMessage)
        assertFalse(store.uiState.value.messages.any { it.ts == ownMsg.ts })
    }

    @Test
    fun fileUploadPolicyAndChannelFilesRouteHonorSizeGuardCommentAndThreadTs() = runTest {
        val (emptyUpload, emptyErr) = SlackUploadPolicy.validate(ByteArray(0), "a.txt", "text/plain")
        assertNull(emptyUpload)
        assertNotNull(emptyErr)

        val oversized = ByteArray(SlackUploadPolicy.MAX_UPLOAD_BYTES + 1)
        val (bigUpload, bigErr) = SlackUploadPolicy.validate(oversized, "huge.bin", "application/octet-stream")
        assertNull(bigUpload)
        assertEquals("Attachments must be 4 MB or smaller.", bigErr)

        val rawBytes = "hello".toByteArray()
        val (validUpload, validErr) = SlackUploadPolicy.validate(rawBytes, "../../notes/report.pdf", "application/octet-stream")
        assertNull(validErr)
        assertNotNull(validUpload)
        assertEquals("report.pdf", validUpload!!.fileName)
        assertEquals("application/pdf", validUpload.mimeType)

        val probe = RecordingSlackProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "slack-actions-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))

        store.refreshAll()
        store.openConversation("C1")
        store.openThread("1700000002.000200")

        assertTrue(store.stageUpload(validUpload))
        assertTrue(store.uiState.value.canSendMessage)
        store.updateComposer("Please review")

        probe.failNextUploadWith = "File rejected"
        assertFalse(store.sendMessage(userInitiatedTap = true))
        assertEquals("File rejected", store.uiState.value.errorBanner)
        assertNotNull(store.uiState.value.pendingUpload)

        assertTrue(store.sendMessage(userInitiatedTap = true))
        val uploadReq = probe.requests.lastOrNull { it.first == "/api/slack/accounts/T1/channels/C1/files" }
        assertNotNull(uploadReq)
        assertEquals(Base64.getEncoder().encodeToString(rawBytes), uploadReq?.second?.stringOrNull("base64"))
        assertEquals("report.pdf", uploadReq?.second?.stringOrNull("fileName"))
        assertEquals("application/pdf", uploadReq?.second?.stringOrNull("mimeType"))
        assertEquals("Please review", uploadReq?.second?.stringOrNull("comment"))
        assertEquals("1700000002.000200", uploadReq?.second?.stringOrNull("threadTs"))
        assertNull(store.uiState.value.pendingUpload)
        assertEquals("", store.uiState.value.composerText)
        assertFalse(store.uiState.value.uploadingFile)
    }

    @Test
    fun lateDeliveryAfterReturningToTheSameConversationPreservesTheNewDraft() = runTest {
        val probe = RecordingSlackProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "slack-actions-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        store.refreshAll()
        store.openConversation("C1")
        store.openThread("1700000002.000200")
        val upload = SlackUploadPolicy.validate(byteArrayOf(4, 2), "notes.txt", "text/plain").first
        assertTrue(store.stageUpload(requireNotNull(upload)))
        store.updateComposer("Earlier draft")
        val reply = CompletableDeferred<Unit>()
        probe.delayedReply = reply
        val send = async(start = CoroutineStart.UNDISPATCHED) { store.sendMessage(userInitiatedTap = true) }
        assertFalse(send.isCompleted)
        store.closeThread()
        store.openThread("1700000002.000200")
        store.updateComposer("New draft")
        reply.complete(Unit)
        assertTrue(send.await())
        assertEquals("New draft", store.uiState.value.composerText)
        assertFalse(store.uiState.value.uploadingFile)
    }
}

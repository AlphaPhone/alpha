package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.chatkit.QrCodeEncoder
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalAppTest {

    private class FakeSignalProbe : BinderBrokerProbe {
        var state = "disconnected"
        var provisioningUri: String? = null
        var useLegacyLinkStartRoute = false
        var legacyRouteHit = false
        var beforeResponse: suspend (String) -> Unit = {}
        var replyDraft: String? = "Confirmed, see you shortly!"
        val sentMessages = mutableListOf<String>()
        val sentMediaPayloads = mutableListOf<Pair<String, Int>>()
        val attachmentBytes = mutableMapOf<String, Pair<String, ByteArray>>()
        val uploadedNames = mutableMapOf<String, String>()
        var includeInboundAttachment = false
        var proposalPending = false
        var proposalApproved = false
        var onSignOut: () -> Unit = {}
        var signedOut = false
        val readCalls = mutableListOf<Pair<String, Long>>()
        val searchCalls = mutableListOf<String>()
        val recordedTimeouts = mutableListOf<Pair<String, Long>>()

        override val isConnected: Boolean = true

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() {}

        private fun statusJson(): String {
            val connected = state == "connected"
            val linking = state == "linking"
            val uriField = provisioningUri?.let { "\"$it\"" } ?: "null"
            val numberField = if (connected) "\"+14155550199\"" else "null"
            return """
                {
                  "state": "$state",
                  "connected": $connected,
                  "linking": $linking,
                  "aci": ${if (connected) "\"aci-owner-1\"" else "null"},
                  "pni": null,
                  "number": $numberField,
                  "deviceId": ${if (connected) "2" else "null"},
                  "deviceName": "Alpha Phone",
                  "provisioningUri": $uriField,
                  "chatCount": ${if (connected) "2" else "0"},
                  "unreadCount": ${if (connected) "1" else "0"},
                  "websocketConnected": $connected,
                  "lastSyncAt": 1764750000000,
                  "error": null,
                  "backend": "android-loopback"
                }
            """.trimIndent()
        }

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            val path = frame.path.substringBefore('?')
            recordedTimeouts.add(path to timeoutMs)
            beforeResponse(path)
            val body = JsonParser.parseObjectOrNull(frame.bodyJson)
            return when (path) {
                "/api/signal/account/status" -> BrokerResponseFrame(frame.callId, 200, statusJson())
                "/api/signal/account/sign-in/qr" -> {
                    if (useLegacyLinkStartRoute) {
                        return BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Not found"}}""")
                    }
                    state = "linking"
                    provisioningUri = "sgnl://linkdevice?uuid=6b9e2d4f-8a14-4d9c-9f22-1c2d3e4f5a6b&pub_key=BQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQU%3D"
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"state":"linking","provisioningUuid":"6b9e2d4f-8a14-4d9c-9f22-1c2d3e4f5a6b","provisioningUri":"$provisioningUri","deviceName":"${body?.stringOrNull("deviceName") ?: "Alpha Phone"}","expiresAt":1764750300000}""",
                    )
                }
                "/api/signal/account/link/start" -> {
                    legacyRouteHit = true
                    state = "linking"
                    provisioningUri = "sgnl://linkdevice?uuid=legacy-uuid&pub_key=QUFBQUFBQUFBQUFB"
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"state":"linking","provisioningUuid":"legacy-uuid","provisioningUri":"$provisioningUri","deviceName":"Alpha Phone","expiresAt":1764750300000}""",
                    )
                }
                "/api/signal/account/sign-out" -> {
                    onSignOut()
                    state = "disconnected"
                    provisioningUri = null
                    signedOut = true
                    BrokerResponseFrame(frame.callId, 200, """{"state":"disconnected","connected":false,"linking":false}""")
                }
                "/api/signal/account/read" -> {
                    readCalls.add(body?.stringOrNull("chat").orEmpty() to (body?.longOrNull("upTo") ?: 0L))
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                "/api/signal/account/chats" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                    {
                      "chats": [
                        {"id":"aci:maya","type":"direct","title":"Maya Lin","number":"+14155550142","aci":"aci:maya","lastMessage":"Meet at the studio at 5?","lastMessageAt":1764750000000,"unreadCount":1},
                        {"id":"grp:alpha","type":"group","title":"Alpha Core","number":null,"aci":null,"lastMessage":"Build is green","lastMessageAt":1764749000000,"unreadCount":0}
                      ],
                      "totalUnread": 1
                    }
                    """.trimIndent(),
                )
                "/api/signal/account/history" -> {
                    val attJson = if (includeInboundAttachment) {
                        """, "attachments":[{"id":"att_photo_1","contentType":"image/png","fileName":"lab.png","size":12,"width":100,"height":80,"caption":null,"cdnNumber":3,"cached":true}]"""
                    } else {
                        ""
                    }
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """
                        {
                          "chatId": "aci:maya",
                          "messages": [
                            {"id":"m2","chatId":"aci:maya","senderId":"aci:maya","senderName":"Maya Lin","direction":"inbound","text":"Meet at the studio at 5?","timestamp":1764750000000,"read":false$attJson},
                            {"id":"m1","chatId":"aci:maya","senderId":"aci-owner-1","senderName":"You","direction":"outbound","text":"Heading out soon","timestamp":1764749500000,"read":true}
                          ]
                        }
                        """.trimIndent(),
                    )
                }
                "/api/signal/account/attachments" -> {
                    val mime = body?.stringOrNull("mime") ?: "application/octet-stream"
                    val rawBytes = Base64.getDecoder().decode(body?.stringOrNull("base64").orEmpty())
                    val attId = "att_sent_${uploadedNames.size + 1}"
                    attachmentBytes[attId] = mime to rawBytes
                    uploadedNames[attId] = body?.stringOrNull("fileName") ?: "file.bin"
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"id":"$attId","mime":"$mime","base64":"${Base64.getEncoder().encodeToString(rawBytes)}","fileName":"${uploadedNames[attId]}"}""",
                    )
                }
                "/api/signal/account/search" -> {
                    searchCalls.add(frame.path)
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"query":"studio","results":[{"chatId":"aci:maya","chatTitle":"Maya Lin","messageId":"m2","senderId":"aci:maya","senderName":"Maya Lin","text":"Meet at the studio at 5?","timestamp":1764750000000}]}""",
                    )
                }
                "/api/signal/account/send" -> {
                    val chat = body?.stringOrNull("chat").orEmpty()
                    val text = body?.stringOrNull("text").orEmpty()
                    val attachmentIds = body?.arrayOrNull("attachmentIds")?.strings().orEmpty()
                    if (attachmentIds.isEmpty()) {
                        sentMessages.add("$chat:$text")
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"sent":true,"message":{"id":"m3","chatId":"$chat","senderId":"aci-owner-1","senderName":"You","direction":"outbound","text":"$text","timestamp":1764750060000,"read":true}}""",
                        )
                    } else {
                        sentMediaPayloads.add(chat to attachmentIds.size)
                        val attJson = attachmentIds.joinToString(",") { id ->
                            val (mime, bytes) = attachmentBytes.getValue(id)
                            """{"id":"$id","contentType":"$mime","fileName":"${uploadedNames[id]}","size":${bytes.size},"width":0,"height":0,"caption":null,"cdnNumber":3,"cached":true}"""
                        }
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"sent":true,"message":{"id":"m-media-1","chatId":"$chat","senderId":"aci-owner-1","senderName":"You","direction":"outbound","text":"$text","timestamp":1764750090000,"read":true,"attachments":[$attJson]}}""",
                        )
                    }
                }
                "/api/signal/account/front" -> BrokerResponseFrame(frame.callId, 200, """{"chat":"${body?.stringOrNull("chat").orEmpty()}"}""")
                "/api/signal/account/proposals" -> {
                    val json = if (proposalPending) {
                        """{"pending":{"id":4,"revision":1,"chatId":"aci:maya","chatTitle":"Maya Lin","text":"On my way now","createdAt":1764750010000}}"""
                    } else {
                        "{}"
                    }
                    BrokerResponseFrame(frame.callId, 200, json)
                }
                "/api/signal/account/proposals/approve" -> {
                    proposalPending = false
                    proposalApproved = true
                    BrokerResponseFrame(frame.callId, 200, """{"id":4,"outcome":"sent"}""")
                }
                "/api/signal/account/proposals/decline" -> {
                    proposalPending = false
                    BrokerResponseFrame(frame.callId, 200, """{"id":4,"outcome":"declined"}""")
                }
                "/api/messages/reply-draft" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    if (replyDraft != null) """{"draft":"$replyDraft"}""" else """{"draft":null}""",
                )
                else -> if (path.startsWith("/api/signal/account/attachments/")) {
                    val attId = path.removePrefix("/api/signal/account/attachments/")
                    val stored = attachmentBytes[attId]
                    if (stored == null) {
                        BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"ATTACHMENT_NOT_FOUND","message":"Missing attachment"}}""")
                    } else {
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"id":"$attId","mime":"${stored.first}","base64":"${Base64.getEncoder().encodeToString(stored.second)}","fileName":"lab.png"}""",
                        )
                    }
                } else {
                    BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Unknown"}}""")
                }
            }
        }
    }

    @Test
    fun qrDeviceLinkingPollsToConnectedChatsDraftSendAndUnlink() = runTest {
        val probe = FakeSignalProbe()
        val client = BinderResidentAgentClient(probe, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        store.refreshStatusAndData()
        assertFalse(store.uiState.value.isLinked)
        assertTrue(SignalContextBuilder.fromState(store.uiState.value).sensitive)

        store.updateDeviceName("Alpha Phone Pro")
        assertTrue(store.startDeviceLinking())
        val uri = requireNotNull(store.uiState.value.activeProvisioningUri)
        assertTrue(uri.startsWith("sgnl://linkdevice?"))
        val qrMatrix = QrCodeEncoder.encode(uri)
        assertTrue(qrMatrix.size >= 33)

        val linkingCtx = SignalContextBuilder.fromState(store.uiState.value)
        assertTrue(linkingCtx.sensitive)
        assertFalse(linkingCtx.toBoundedSnapshotJson().contains("pub_key"))

        probe.state = "connected"
        probe.provisioningUri = null
        assertTrue(store.pollLinkStatus())
        assertTrue(store.uiState.value.isLinked)
        assertEquals(2, store.uiState.value.chats.size)
        assertEquals("aci:maya", store.uiState.value.chats.first().id)

        store.openChat("aci:maya")
        assertEquals(2, store.uiState.value.messages.size)
        assertEquals("m1", store.uiState.value.messages.first().id)
        assertEquals("m2", store.uiState.value.messages.last().id)

        assertTrue(store.generateAiDraftReply())
        assertEquals("Confirmed, see you shortly!", store.uiState.value.composerText)
        assertNull(store.uiState.value.statusMessage)

        assertFalse(store.sendMessage(userInitiatedTap = false))
        assertTrue(probe.sentMessages.isEmpty())

        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals(listOf("aci:maya:Confirmed, see you shortly!"), probe.sentMessages)
        assertEquals("", store.uiState.value.composerText)
        assertEquals(3, store.uiState.value.messages.size)
        assertTrue(probe.readCalls.any { it.first == "aci:maya" })

        store.updateSearchQuery("studio")
        store.runSearch()
        assertEquals(1, store.uiState.value.searchResults.size)

        assertTrue(store.unlinkDevice())
        assertTrue(probe.signedOut)
        assertEquals("Device unlinked.", store.uiState.value.statusMessage)
        assertFalse(store.uiState.value.isLinked)
        assertTrue(store.uiState.value.chats.isEmpty())
    }

    @Test
    fun delayedSendCannotMoveContentOrClearAnotherChatsDraft() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(probe, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat("aci:maya", prefillDraft = "Original")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        probe.beforeResponse = { path ->
            if (path == "/api/signal/account/send") {
                entered.complete(Unit)
                release.await()
            }
        }
        val sent = async { store.sendMessage(userInitiatedTap = true) }
        entered.await()
        store.openChat("grp:alpha", prefillDraft = "Keep this")
        val opened = store.uiState.value
        release.complete(Unit)
        assertTrue(sent.await())
        val current = store.uiState.value
        assertEquals("grp:alpha", current.activeChatId)
        assertEquals("Keep this", current.composerText)
        assertEquals(opened.messages, current.messages)
        assertEquals(opened.activeChatSnapshot, current.activeChatSnapshot)
        assertFalse(current.sendingMessage)
        assertEquals(listOf("aci:maya:Original"), probe.sentMessages)
    }

    @Test
    fun delayedDraftCannotOverwriteTypingOrAFreshVisitToTheSameChat() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(probe, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        for (reopen in listOf(false, true)) {
            store.openChat("aci:maya")
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            probe.beforeResponse = { path ->
                if (path == "/api/messages/reply-draft") {
                    entered.complete(Unit)
                    release.await()
                }
            }
            val draft = async { store.generateAiDraftReply() }
            entered.await()
            if (reopen) {
                store.closeChat()
                store.openChat("aci:maya")
            } else {
                store.updateComposer("New words")
            }
            release.complete(Unit)
            draft.await()
            assertEquals(if (reopen) "" else "New words", store.uiState.value.composerText)
            assertFalse(store.uiState.value.draftingReply)
        }
        assertTrue(probe.sentMessages.isEmpty())
    }

    @Test
    fun delayedSendPreservesTheNextTypedMessage() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(probe, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat("aci:maya", prefillDraft = "First")
        probe.beforeResponse = { path ->
            if (path == "/api/signal/account/send") store.updateComposer("Second")
        }
        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals("Second", store.uiState.value.composerText)
        assertEquals("First", store.uiState.value.messages.last().text)
        assertEquals(listOf("aci:maya:First"), probe.sentMessages)
    }

    @Test
    fun legacyLinkStartFallbackWorksWhenSignInQrReturns404() = runTest {
        val probe = FakeSignalProbe().apply { useLegacyLinkStartRoute = true }
        val client = BinderResidentAgentClient(probe, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        assertTrue(store.startDeviceLinking())
        assertTrue(probe.legacyRouteHit)
        assertTrue(store.uiState.value.activeProvisioningUri!!.startsWith("sgnl://linkdevice?"))
    }

    // spec/app/signal/index.md, "The signed Signal activity offers the labels of its current ordinary view and keeps message changes behind review"
    @Test
    fun screenActionsProposalsDeepLinksAndAgentOpenRespectSafety() = runTest {
        val probe = FakeSignalProbe().apply {
            state = "connected"
            proposalPending = true
        }
        val client = BinderResidentAgentClient(probe, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()

        val mounts = SignalScreenMounts {}
        val frameCache = SignalScreenFrameCache(mounts)
        val actions = ScreenActions<Any, SignalScreenFrame> { store.signalScreenSurface(it, frameCache) }
        val assistant = Any()
        var visible = setOf("All", "Unread", "Groups", "Requests", "Archived", "Note to Self", SIGNAL_SYNC_LABEL)
        var clearDrawn = true
        fun drawing(text: String) = SearchPillDrawing(text, clearVisible = clearDrawn && text.isNotEmpty(), emptyHintVisible = text.isEmpty())
        val listPill = MountedSearchPill { drawing(store.uiState.value.searchQuery) }
        mounts.listPlaced(listPill, true)
        mounts.chatPlaced(MountedSearchPill { drawing(store.uiState.value.inChatSearchQuery) }, true)
        fun frame(state: SignalUiState = store.uiState.value) = frameCache.rendered(
            state,
            if (state.activeChatId == null) visible else setOf(SIGNAL_BACK_LABEL, SIGNAL_CHAT_SEARCH_BUTTON, SIGNAL_MESSAGE_FIELD_LABEL),
        )
        fun offer() = requireNotNull(actions.offer(assistant, frame()))
        var autoDraw = true
        backgroundScope.launch { store.uiState.collect { if (autoDraw) frame(it) } }
        assertNotNull(store.uiState.value.pendingProposal)
        assertNull(actions.offer(assistant, frame()))
        assertTrue(store.approvePendingProposal())
        assertTrue(probe.proposalApproved)
        assertNull(store.uiState.value.pendingProposal)

        val listOffer = offer()
        assertEquals("signal-chats", listOffer.layer)
        assertEquals(setOf(SIGNAL_SEARCH_LABEL, "Unread", "Groups"), listOffer.targets.map { it.label }.toSet())
        assertFalse(listOffer.targets.any { it.label == SIGNAL_SYNC_LABEL })
        store.setOverlay(SignalOverlay.LIST_OPTIONS)
        assertNull(actions.offer(assistant, frame()))
        store.setOverlay(null)
        val clipped = offer().targets.single { it.label == "Groups" }
        visible = visible - "Groups"
        assertEquals(false, actions.perform(assistant, frame(), clipped.id, ScreenInput.Press))
        assertEquals(SignalChatFilter.ALL, store.uiState.value.filter)
        val unread = offer().targets.single { it.label == "Unread" }
        assertEquals(true, actions.perform(assistant, frame(), unread.id, ScreenInput.Press))
        assertEquals(SignalChatFilter.UNREAD, store.uiState.value.filter)
        assertFalse(offer().targets.any { it.label == "Unread" })
        val all = offer().targets.single { it.label == "All" }
        assertEquals(true, actions.perform(assistant, frame(), all.id, ScreenInput.Press))
        val searchId = offer().targets.single { it.label == SIGNAL_SEARCH_LABEL }.id
        assertTrue(actions.perform(assistant, frame(), searchId, ScreenInput.Fill("Maya")) == true)
        assertEquals("Maya", store.uiState.value.searchQuery)
        val submitted = store.uiState.value.searchEdit
        store.runSearch(submitted)
        assertEquals(1, probe.searchCalls.size)
        val staleClear = offer().targets.single { it.label == CLEAR_SEARCH_LABEL }
        clearDrawn = false
        assertEquals(false, actions.perform(assistant, frame(), staleClear.id, ScreenInput.Press))
        assertEquals("Maya", store.uiState.value.searchQuery)
        clearDrawn = true
        val clear = offer().targets.single { it.label == CLEAR_SEARCH_LABEL }
        assertEquals(true, actions.perform(assistant, frame(), clear.id, ScreenInput.Press))
        assertEquals("", store.uiState.value.searchQuery)
        assertTrue(store.uiState.value.searchResults.isEmpty())
        store.runSearch(submitted)
        assertEquals(1, probe.searchCalls.size)
        mounts.listPlaced(listPill, false)
        assertFalse(offer().targets.any { it.label == SIGNAL_SEARCH_LABEL || it.label == CLEAR_SEARCH_LABEL })
        mounts.listPlaced(listPill, true)
        store.setOverlay(SignalOverlay.NEW_CHAT)
        assertNull(actions.offer(assistant, frame()))
        assertTrue(SignalContextBuilder.fromState(store.uiState.value).sensitive)
        store.setOverlay(null)

        // Non-digit username deep link must NEVER falsely match a phone-numbered chat.
        val nonMatchDeepLink = requireNotNull(SignalIntentParser.parse("android.intent.action.VIEW", "sgnl://chat?u=unknownperson&text=Hello"))
        store.handleDeepLink(nonMatchDeepLink)
        assertNull(store.uiState.value.activeChatId)

        val differentArea = requireNotNull(SignalIntentParser.parse("android.intent.action.VIEW", "sgnl://chat?phone=%2B16505550142&text=Wrong"))
        store.handleDeepLink(differentArea)
        assertNull(store.uiState.value.activeChatId)
        assertEquals("", store.uiState.value.composerText)
        assertTrue(probe.sentMessages.isEmpty())

        assertNull(SignalIntentParser.parse("android.intent.action.VIEW", "sgnl://linkdevice?uuid=abc&pub_key=xyz"))
        val deepLink = requireNotNull(SignalIntentParser.parse("android.intent.action.VIEW", "sgnl://chat?phone=%2B14155550142&text=Hi+Maya"))
        store.handleDeepLink(deepLink)
        assertEquals("aci:maya", store.uiState.value.activeChatId)
        assertEquals("Hi Maya", store.uiState.value.composerText)
        assertTrue(probe.sentMessages.isEmpty())

        val conversation = offer()
        assertEquals("signal-conversation", conversation.layer)
        assertEquals(setOf(SIGNAL_BACK_LABEL, SIGNAL_CHAT_SEARCH_BUTTON, SIGNAL_MESSAGE_FIELD_LABEL),
            conversation.targets.map { it.label }.toSet())
        val searchChat = conversation.targets.single { it.label == SIGNAL_CHAT_SEARCH_BUTTON }
        assertEquals(true, actions.perform(assistant, frame(), searchChat.id, ScreenInput.Press))
        val searchField = offer().targets.single { it.label == SIGNAL_CHAT_SEARCH_FIELD }
        assertEquals(true, actions.perform(assistant, frame(), searchField.id, ScreenInput.Fill("studio")))
        assertEquals(1, store.uiState.value.inChatSearchResults.size)
        store.runInChatSearch(store.uiState.value.inChatSearchEdit)
        assertEquals(2, probe.searchCalls.size)
        val clearChat = offer().targets.single { it.label == CLEAR_SEARCH_LABEL }
        assertEquals(true, actions.perform(assistant, frame(), clearChat.id, ScreenInput.Press))
        assertEquals("", store.uiState.value.inChatSearchQuery)
        assertTrue(store.uiState.value.inChatSearchResults.isEmpty())
        assertFalse(offer().targets.any { it.label == CLEAR_SEARCH_LABEL })
        val outgoing = store.uiState.value.messages.first { it.isOutbound }
        val staleDraft = requireNotNull(actions.offer(assistant, frame())).targets
            .single { it.label == SIGNAL_MESSAGE_FIELD_LABEL }
        fun assertPrivate() {
            assertNull(actions.offer(assistant, frame()))
            assertTrue(SignalContextBuilder.fromState(store.uiState.value).sensitive)
        }
        for (overlay in listOf(SignalOverlay.CHAT_OPTIONS, SignalOverlay.DISAPPEARING)) {
            store.setOverlay(overlay)
            assertPrivate()
        }
        store.setOverlay(null)
        store.setActionTarget(outgoing)
        assertEquals(false, actions.perform(assistant, frame(), staleDraft.id, ScreenInput.Fill("Stale")))
        assertPrivate()
        store.setActionTarget(null)
        store.setPhotoViewerOpen(true)
        assertPrivate()
        store.setPhotoViewerOpen(false)
        store.requestDeleteMessage(outgoing)
        assertPrivate()
        store.dismissDeleteMessage()
        store.startReply(outgoing)
        assertPrivate()
        store.cancelReply()
        store.startEdit(outgoing)
        assertPrivate()
        assertEquals(outgoing.text, store.uiState.value.composerText)
        store.cancelEdit()
        autoDraw = false
        fun fillDraft(value: String) = async(start = CoroutineStart.UNDISPATCHED) {
            val draftField = offer().targets.single { it.label == SIGNAL_MESSAGE_FIELD_LABEL }
            actions.perform(assistant, frame(), draftField.id, ScreenInput.Fill(value))
        }
        val interrupted = fillDraft("Interrupted")
        assertFalse(interrupted.isCompleted)
        frameCache.rendered(null)
        frame()
        assertNull(interrupted.await())
        val filled = fillDraft("Still a draft")
        assertFalse(filled.isCompleted)
        frame()
        assertEquals(true, filled.await())
        autoDraw = true
        assertEquals("Still a draft", store.uiState.value.composerText)
        val back = offer().targets.single { it.label == SIGNAL_BACK_LABEL }
        assertEquals(true, actions.perform(assistant, frame(), back.id, ScreenInput.Press))
        assertNull(store.uiState.value.activeChatId)
        assertTrue(probe.sentMessages.isEmpty())

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val verified = VerifiedAgentOpen(
            uri = "alpha://signal/chat/grp:alpha?draft=Status+update",
            claimId = "sig-1",
            ticket = 1,
            nonce = "n-sig",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(SignalAgentOpenHandler.apply(store, verified))
        assertEquals("grp:alpha", store.uiState.value.activeChatId)
        assertEquals("Status update", store.uiState.value.composerText)
        assertTrue(probe.sentMessages.isEmpty())
        assertEquals(true to null, replies.single())

        val staleMessage = offer().targets.single { it.label == SIGNAL_MESSAGE_FIELD_LABEL }
        store.setUnlinkConfirmOpen(true)
        assertNull(actions.offer(assistant, frame()))
        var withheldWhileUnlinking = false
        probe.onSignOut = {
            withheldWhileUnlinking = actions.offer(assistant, frame()) == null && SignalContextBuilder.fromState(store.uiState.value).sensitive
        }
        assertTrue(store.unlinkDevice())
        assertTrue(withheldWhileUnlinking)
        assertNull(actions.offer(assistant, frame()))
        assertEquals(false, actions.perform(assistant, frame(), staleMessage.id, ScreenInput.Fill("stale")))
        assertTrue(store.uiState.value.composerText.isEmpty())
    }

    @Test
    fun inChatSearchAndProposalDeclineWorkCorrectly() = runTest {
        val probe = FakeSignalProbe().apply {
            state = "connected"
            proposalPending = true
        }
        val client = BinderResidentAgentClient(probe, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()

        assertTrue(store.declinePendingProposal())
        assertNull(store.uiState.value.pendingProposal)

        store.openChat("aci:maya")
        store.setInChatSearchOpen(true)
        store.updateInChatSearchQuery("studio")
        store.runInChatSearch()
        assertEquals(1, store.uiState.value.inChatSearchResults.size)
        store.setInChatSearchOpen(false)
        assertTrue(store.uiState.value.inChatSearchResults.isEmpty())
    }

    @Test
    fun otpThreadIsRedactedFromContextScreenActionsAndAiDraft() = runTest {
        val otpProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val path = frame.path.substringBefore('?')
                return when (path) {
                    "/api/signal/account/status" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"state":"connected","connected":true,"linking":false,"number":"+14155550199","deviceName":"Alpha Phone","chatCount":1,"unreadCount":1,"websocketConnected":true}""",
                    )
                    "/api/signal/account/chats" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"chats":[{"id":"aci:auth","type":"direct","title":"Auth Bot","lastMessage":"Your verification code is 884210","lastMessageAt":1764750000000,"unreadCount":1}],"totalUnread":1}""",
                    )
                    "/api/signal/account/history" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"chatId":"aci:auth","messages":[{"id":"otp1","chatId":"aci:auth","senderId":"aci:auth","senderName":"Auth Bot","direction":"inbound","text":"Your verification code is 884210","timestamp":1764750000000,"read":false}]}""",
                    )
                    "/api/signal/account/front" -> BrokerResponseFrame(frame.callId, 200, """{"chat":"aci:auth"}""")
                    "/api/signal/account/proposals" -> BrokerResponseFrame(frame.callId, 200, """{}""")
                    else -> BrokerResponseFrame(frame.callId, 404, """{}""")
                }
            }
        }
        val client = BinderResidentAgentClient(otpProbe, "signal-otp")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat("aci:auth")

        val ctx = SignalContextBuilder.fromState(store.uiState.value)
        assertTrue(ctx.sensitive)
        assertNull(ctx.focusedEntityId)
        assertFalse(ctx.toBoundedSnapshotJson().contains("884210"))

        val mounts = SignalScreenMounts {}
        val frameCache = SignalScreenFrameCache(mounts)
        val actions = ScreenActions<Any, SignalScreenFrame> { store.signalScreenSurface(it, frameCache) }
        assertNull(actions.offer(Any(), frameCache.rendered(store.uiState.value, setOf(SIGNAL_BACK_LABEL, SIGNAL_MESSAGE_FIELD_LABEL))))
        assertFalse(store.generateAiDraftReply())
    }

    @Test
    fun unreachableAndNotOfferedStatesStayEmptyWithoutDummyData() = runTest {
        val offlineProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = false
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() {}
        }
        val offlineClient = BinderResidentAgentClient(offlineProbe, "signal-offline")
        offlineClient.connect()
        val offlineStore = SignalStore(SignalApiClient(offlineClient))
        offlineStore.refreshStatusAndData()
        assertTrue(offlineStore.uiState.value.unreachable)
        assertTrue(offlineStore.uiState.value.chats.isEmpty())

        val missingProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame =
                BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Not enabled"}}""")
        }
        val missingClient = BinderResidentAgentClient(missingProbe, "signal-404")
        missingClient.connect()
        val missingStore = SignalStore(SignalApiClient(missingClient))
        missingStore.refreshStatusAndData()
        assertTrue(missingStore.uiState.value.notOffered)
        assertTrue(missingStore.uiState.value.chats.isEmpty())
    }

    @Test
    fun bareAgentOpenSucceedsWhenUnlinkedWhileChatAndSearchRequireLink() = runTest {
        val probe = FakeSignalProbe().apply { state = "unlinked" }
        val client = BinderResidentAgentClient(probe, "signal-unlinked")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        assertFalse(store.uiState.value.isLinked)

        val bareReplies = mutableListOf<Pair<Boolean, String?>>()
        val bareOpen = VerifiedAgentOpen(
            uri = "alpha://signal/",
            claimId = "sig-bare",
            ticket = 1,
            nonce = "n-bare",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> bareReplies.add(switched to err) },
        )
        assertTrue(SignalAgentOpenHandler.apply(store, bareOpen))
        assertEquals(true to null, bareReplies.single())

        val chatReplies = mutableListOf<Pair<Boolean, String?>>()
        val chatOpen = VerifiedAgentOpen(
            uri = "alpha://signal/chat/grp:alpha",
            claimId = "sig-chat",
            ticket = 2,
            nonce = "n-chat",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> chatReplies.add(switched to err) },
        )
        assertFalse(SignalAgentOpenHandler.apply(store, chatOpen))
        assertEquals(false to ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY, chatReplies.single())

        val searchReplies = mutableListOf<Pair<Boolean, String?>>()
        val searchOpen = VerifiedAgentOpen(
            uri = "alpha://signal/?search=studio",
            claimId = "sig-search",
            ticket = 3,
            nonce = "n-search",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> searchReplies.add(switched to err) },
        )
        assertFalse(SignalAgentOpenHandler.apply(store, searchOpen))
        assertEquals(false to ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY, searchReplies.single())
    }

    @Test
    fun startQrLinkUsesExtendedTimeoutForPrimaryAndLegacyRoutes() = runTest {
        val primaryProbe = FakeSignalProbe()
        val primaryClient = BinderResidentAgentClient(primaryProbe, "signal-timeout-primary")
        primaryClient.connect()
        val primaryApi = SignalApiClient(primaryClient)

        assertTrue(primaryApi.getStatus() is SignalApiResult.Ok)
        assertTrue(primaryApi.startQrLink("Alpha Phone") is SignalApiResult.Ok)
        assertEquals(
            SignalApiClient.LINK_START_TIMEOUT_MS,
            primaryProbe.recordedTimeouts.single { it.first == "/api/signal/account/sign-in/qr" }.second,
        )
        assertTrue(
            primaryProbe.recordedTimeouts.single { it.first == "/api/signal/account/status" }.second < SignalApiClient.LINK_START_TIMEOUT_MS,
        )

        val fallbackProbe = FakeSignalProbe().apply { useLegacyLinkStartRoute = true }
        val fallbackClient = BinderResidentAgentClient(fallbackProbe, "signal-timeout-fallback")
        fallbackClient.connect()
        val fallbackApi = SignalApiClient(fallbackClient)

        assertTrue(fallbackApi.startQrLink("Alpha Phone") is SignalApiResult.Ok)
        assertEquals(
            SignalApiClient.LINK_START_TIMEOUT_MS,
            fallbackProbe.recordedTimeouts.single { it.first == "/api/signal/account/sign-in/qr" }.second,
        )
        assertEquals(
            SignalApiClient.LINK_START_TIMEOUT_MS,
            fallbackProbe.recordedTimeouts.single { it.first == "/api/signal/account/link/start" }.second,
        )
    }

    @Test
    fun encryptedMediaAttachmentsSendDownloadCacheAndEnforceLimits() = runTest {
        val sampleInboundBytes = "decrypted-photo-bytes".toByteArray()
        val probe = FakeSignalProbe().apply {
            state = "connected"
            includeInboundAttachment = true
            attachmentBytes["att_photo_1"] = "image/png" to sampleInboundBytes
        }
        val client = BinderResidentAgentClient(probe, "signal-media")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        store.refreshStatusAndData()
        store.openChat("aci:maya")

        val inboundMsg = store.uiState.value.messages.single { it.id == "m2" }
        assertEquals(1, inboundMsg.attachments.size)
        assertEquals("att_photo_1", inboundMsg.attachments.first().id)
        assertTrue(inboundMsg.attachments.first().isImage)

        assertTrue(store.loadAttachment("att_photo_1"))
        val loaded = store.uiState.value.attachmentPayloads["att_photo_1"]
        assertNotNull(loaded)
        assertTrue(loaded!!.bytes.contentEquals(sampleInboundBytes))
        assertEquals(
            SignalApiClient.MEDIA_TIMEOUT_MS,
            probe.recordedTimeouts.single { it.first == "/api/signal/account/attachments/att_photo_1" }.second,
        )

        assertFalse(store.loadAttachment("att_missing"))
        assertNotNull(store.uiState.value.attachmentErrors["att_missing"])

        val oversized = PendingSignalAttachment(
            localId = "over",
            contentType = "application/octet-stream",
            fileName = "huge.bin",
            bytes = ByteArray(SignalStore.MAX_MESSAGE_ATTACHMENT_BYTES + 1) { 1 },
        )
        assertFalse(store.addPendingAttachment(oversized))
        assertNotNull(store.uiState.value.errorBanner)

        val pdfBytes = "%PDF-1.7 test doc".toByteArray()
        val doc = PendingSignalAttachment(
            localId = "doc-1",
            contentType = "application/pdf",
            fileName = "brief.pdf",
            bytes = pdfBytes,
        )
        assertTrue(store.addPendingAttachment(doc))
        assertTrue(store.uiState.value.canSendMessage)
        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals(listOf("aci:maya" to 1), probe.sentMediaPayloads)
        assertTrue(store.uiState.value.pendingAttachments.isEmpty())
        assertEquals("[File: brief.pdf]", store.uiState.value.chats.first { it.id == "aci:maya" }.lastMessage)
        assertTrue(store.uiState.value.attachmentPayloads["att_sent_1"]!!.bytes.contentEquals(pdfBytes))
        assertEquals(
            SignalApiClient.MEDIA_TIMEOUT_MS,
            probe.recordedTimeouts.single { it.first == "/api/signal/account/attachments" }.second,
        )

        val otpAttachmentMsg = SignalMessage(
            id = "otp-att",
            chatId = "aci:maya",
            senderId = "aci:maya",
            senderName = "Auth",
            direction = "inbound",
            text = "",
            timestamp = 1_764_750_100_000L,
            read = false,
            attachments = listOf(
                SignalAttachment(
                    id = "att_otp",
                    contentType = "image/png",
                    caption = "Your one-time verification code is 492018",
                ),
            ),
        )
        assertTrue(SignalStore.isSensitiveThread("aci:maya", listOf(otpAttachmentMsg)))

        val chunk = SignalStore.MAX_CACHED_ATTACHMENT_BYTES.toInt() / 3
        val capped = (1..4).fold(store.uiState.value.attachmentPayloads) { cached, n ->
            val att = SignalAttachment(id = "att_big_$n", contentType = "image/jpeg", sizeBytes = chunk)
            SignalStore.withCachedPayload(cached, att.id, SignalAttachmentPayload(att, ByteArray(chunk)))
        }
        assertEquals(listOf("att_big_2", "att_big_3", "att_big_4"), capped.keys.toList())
        assertTrue(capped.values.sumOf { it.bytes.size.toLong() } <= SignalStore.MAX_CACHED_ATTACHMENT_BYTES)

        store.closeChat()
        assertTrue(store.uiState.value.attachmentPayloads.isEmpty())
        store.openChat("aci:maya")
        assertTrue(store.loadAttachment("att_photo_1"))

        assertTrue(store.unlinkDevice())
        assertTrue(store.uiState.value.attachmentPayloads.isEmpty())
    }

    @Test
    fun parsesPluginSignalWireSchemaEndToEnd() = runTest {
        var stage = "SignedOut"
        var qrUri: String? = null
        var proposalJson = """{"pending":{"id":11,"opKind":"SendText","chat":"aci:jordan","title":"Jordan","targetMsg":0,"text":"Running 5 mins late","revision":2,"createdAt":1764750200000}}"""
        val sampleBytes = "plugin-photo-bytes".toByteArray()
        val pluginProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val path = frame.path.substringBefore('?')
                val body = JsonParser.parseObjectOrNull(frame.bodyJson)
                return when (path) {
                    "/api/signal/account/status" -> {
                        val profile = if (stage == "Authenticated") {
                            ""","profile":{"aci":"aci-self-1","phone":"+14155550199","displayName":"Alpha Pixel","deviceId":2,"deviceName":"Alpha Pixel","mode":"LinkedDevice","regLock":false}"""
                        } else {
                            ""
                        }
                        val qrField = qrUri?.let { ""","qrUri":"$it"""" } ?: ""
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"configured":true,"now":1764750200000,"auth":{"stage":"$stage","mode":"${if (stage == "Authenticated") "LinkedDevice" else "NoMode"}","deviceId":${if (stage == "Authenticated") 2 else 0},"qrExpiresAt":1764750500000,"trouble":"Fine"}$profile$qrField}""",
                        )
                    }
                    "/api/signal/account/sign-in/qr" -> {
                        stage = "LinkSecondaryNaming"
                        qrUri = "sgnl://linkdevice?uuid=plugin-uuid-42&pub_key=PluginKey123"
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"configured":true,"now":1764750200000,"auth":{"stage":"LinkSecondaryNaming","mode":"LinkedDevice","deviceId":0,"qrExpiresAt":1764750500000,"trouble":"Fine"},"qrUri":"$qrUri"}""",
                        )
                    }
                    "/api/signal/account/chats" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """
                        {
                          "chats": [
                            {
                              "chat": "aci:jordan",
                              "title": "Jordan",
                              "kind": "DirectChat",
                              "phone": "+14155550142",
                              "aci": "jordan-uuid",
                              "unread": 2,
                              "pinned": false,
                              "muted": false,
                              "archived": false,
                              "blocked": false,
                              "lastMessage": {
                                "id": 501,
                                "chat": "aci:jordan",
                                "senderId": "jordan-uuid",
                                "senderName": "Jordan",
                                "timestamp": 1764750100000,
                                "text": "Meet at 6?",
                                "out": false,
                                "reactions": []
                              }
                            },
                            {
                              "chat": "group:crew1",
                              "title": "Launch Crew",
                              "kind": "GroupV2",
                              "unread": 1,
                              "pinned": false,
                              "muted": false,
                              "archived": false,
                              "blocked": false,
                              "lastMessage": {
                                "id": 502,
                                "chat": "group:crew1",
                                "senderId": "sam-uuid",
                                "senderName": "Sam",
                                "timestamp": 1764750050000,
                                "text": "",
                                "out": false,
                                "reactions": [],
                                "attachments": [{"id":"att_grp_1","mime":"image/jpeg","size":4096,"fileName":"board.jpg"}]
                              }
                            }
                          ],
                          "cursor": "",
                          "found": 2,
                          "unread": 3,
                          "requests": 0,
                          "now": 1764750200000
                        }
                        """.trimIndent(),
                    )
                    "/api/signal/account/history" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """
                        {
                          "messages": [
                            {
                              "id": 501,
                              "chat": "aci:jordan",
                              "senderId": "jordan-uuid",
                              "senderName": "Jordan",
                              "timestamp": 1764750100000,
                              "text": "Meet at 6?",
                              "out": false,
                              "reactions": [],
                              "attachments": [{"id":"att_img_9","mime":"image/jpeg","size":18,"fileName":"pic.jpg","width":640,"height":480}]
                            },
                            {
                              "id": 503,
                              "chat": "aci:jordan",
                              "senderId": "aci-self-1",
                              "senderName": "You",
                              "timestamp": 1764750150000,
                              "text": "Yes!",
                              "out": true,
                              "receiptStatus": "read",
                              "reactions": []
                            }
                          ],
                          "cursor": "",
                          "unread": 0,
                          "readUpTo": 503
                        }
                        """.trimIndent(),
                    )
                    "/api/signal/account/search" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """
                        {
                          "messages": [
                            {"id":501,"chat":"aci:jordan","senderId":"jordan-uuid","senderName":"Jordan","timestamp":1764750100000,"text":"Meet at 6?","out":false,"reactions":[]}
                          ],
                          "chats": [
                            {"chat":"aci:jordan","title":"Jordan","kind":"DirectChat","unread":2,"pinned":false,"muted":false,"archived":false,"blocked":false}
                          ],
                          "cursor": ""
                        }
                        """.trimIndent(),
                    )
                    "/api/signal/account/send" -> {
                        val chat = body?.stringOrNull("chat").orEmpty()
                        val text = body?.stringOrNull("text").orEmpty()
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"outcome":"delivered","message":{"id":504,"chat":"$chat","senderId":"aci-self-1","senderName":"You","timestamp":1764750190000,"text":"$text","out":true,"receiptStatus":"sent","reactions":[]}}""",
                        )
                    }
                    "/api/signal/account/attachments/att_img_9" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"id":"att_img_9","mime":"image/jpeg","base64":"${Base64.getEncoder().encodeToString(sampleBytes)}","fileName":"pic.jpg"}""",
                    )
                    "/api/signal/account/front" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                    "/api/signal/account/proposals" -> BrokerResponseFrame(frame.callId, 200, proposalJson)
                    else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Unknown"}}""")
                }
            }
        }

        val client = BinderResidentAgentClient(pluginProbe, "signal-plugin-wire")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        store.refreshStatusAndData()
        assertFalse(store.uiState.value.isLinked)

        assertTrue(store.startDeviceLinking())
        assertTrue(store.uiState.value.isLinkingFlow)
        assertEquals("plugin-uuid-42", store.uiState.value.activeLink?.provisioningUuid)
        assertEquals(1_764_750_500_000L, store.uiState.value.activeLink?.expiresAt)

        stage = "Authenticated"
        qrUri = null
        assertTrue(store.pollLinkStatus())
        assertTrue(store.uiState.value.isLinked)
        assertEquals("+14155550199", store.uiState.value.status?.number)
        assertEquals(2, store.uiState.value.status?.deviceId)
        assertEquals("Alpha Pixel", store.uiState.value.status?.deviceName)

        assertEquals(2, store.uiState.value.chats.size)
        val jordan = store.uiState.value.chats.first { it.id == "aci:jordan" }
        assertEquals("Jordan", jordan.title)
        assertEquals("Meet at 6?", jordan.lastMessage)
        assertEquals(2, jordan.unreadCount)
        assertFalse(jordan.isGroup)
        val crew = store.uiState.value.chats.first { it.id == "group:crew1" }
        assertTrue(crew.isGroup)
        assertEquals("[Photo]", crew.lastMessage)

        val pendingText = store.uiState.value.pendingProposal
        assertNotNull(pendingText)
        assertEquals(11L, pendingText!!.id)
        assertEquals("aci:jordan", pendingText.chatId)
        assertEquals("Jordan", pendingText.chatTitle)
        assertEquals("Running 5 mins late", pendingText.text)
        assertEquals("SendText", pendingText.opKind)
        assertEquals("Suggested message", pendingText.displayActionHeading)

        store.openChat("aci:jordan")
        assertEquals(2, store.uiState.value.messages.size)
        val inbound = store.uiState.value.messages.first { it.id == "501" }
        assertFalse(inbound.isOutbound)
        assertTrue(inbound.attachments.first().isImage)
        assertEquals("image/jpeg", inbound.attachments.first().contentType)
        val outbound = store.uiState.value.messages.first { it.id == "503" }
        assertTrue(outbound.isOutbound)
        assertTrue(outbound.read)

        assertTrue(store.loadAttachment("att_img_9"))
        assertTrue(store.uiState.value.attachmentPayloads["att_img_9"]!!.bytes.contentEquals(sampleBytes))

        store.updateComposer("See you soon")
        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertTrue(store.uiState.value.messages.any { it.id == "504" && it.isOutbound && it.text == "See you soon" })

        store.closeChat()
        store.updateSearchQuery("Meet")
        store.runSearch()
        assertEquals(1, store.uiState.value.searchResults.size)
        assertEquals("501", store.uiState.value.searchResults.first().messageId)
        assertEquals("Jordan", store.uiState.value.searchResults.first().chatTitle)

        proposalJson = """{"pending":{"id":12,"opKind":"DeleteMsg","chat":"aci:jordan","title":"Jordan","targetMsg":501,"text":"","revision":1,"createdAt":1764750210000}}"""
        store.refreshProposal()
        val nonTextProposal = store.uiState.value.pendingProposal
        assertNotNull(nonTextProposal)
        assertEquals("DeleteMsg", nonTextProposal!!.opKind)
        assertTrue(nonTextProposal.text.contains("#501"))
        assertEquals("Delete message", nonTextProposal.displayActionHeading)

        val invalidSend = SignalApiClient.parseProposal(
            JsonParser.parseObjectOrNull("""{"id":13,"opKind":"SendText","chat":"aci:jordan","title":"Jordan","text":"","revision":1}""")!!,
        )
        assertNull(invalidSend)
    }

    @Test
    fun mapsAllStagesTroublesOpKindsConfirmLinkSearchOpenAndFullFeatures() = runTest {
        // 1. All 14 Trouble values map to clean user copy (zero raw PascalCase leaks).
        val allTroubles = listOf(
            "InvalidPhone", "CaptchaRequired", "WrongCode", "ExpiredCode", "FloodWait",
            "PinMismatch", "PinLocked", "QrExpired", "InvalidLinkUri",
            "TransferSasMismatch", "BackupCorrupt", "SessionRevoked", "Unreachable",
        )
        for (trouble in allTroubles) {
            val msg = SignalApiClient.formatTroubleMessage(trouble)
            assertNotNull("Missing message for $trouble", msg)
            assertFalse("Raw enum leaked in '$msg'", msg!!.contains(trouble))
        }
        assertNull(SignalApiClient.formatTroubleMessage("Fine"))

        // 2. All 13 real OpKind values have clean non-slop headings.
        val allOpKinds = listOf(
            "SendText", "ReplyText", "ForwardMsg", "React", "EditMsg", "DeleteMsg", "SetTimer",
            "ManageChat", "ManageGroup", "VerifySafety", "LinkCompanion", "UnlinkDevice", "ChangePolicy",
        )
        for (op in allOpKinds) {
            val heading = SignalSendProposal(1L, 1, "aci:x", "X", "hi", 0L, op).displayActionHeading
            assertFalse("Clunky slop in heading: $heading", heading.contains("waiting for approval", ignoreCase = true))
            assertFalse("Raw opKind leaked in heading: $heading", heading.contains(op))
        }

        // 3. Pinned chats sort above unpinned chats regardless of timestamp.
        val sorted = SignalStore.sortChats(
            listOf(
                SignalChat(id = "a", type = "direct", title = "Recent", lastMessageAt = 9_000L, pinned = false),
                SignalChat(id = "b", type = "direct", title = "Pinned", lastMessageAt = 1_000L, pinned = true),
            ),
        )
        assertEquals(listOf("b", "a"), sorted.map { it.id })

        // 4. Full confirmLink, registration, migration, reply/react/edit/delete, disappearing, safety number, policy PATCH.
        var confirmLinkCalled = false
        var patchPolicyCalled = false
        var reactCalled = false
        var editCalled = false
        var deleteCalled = false
        var safetyVerified = false
        var stage = "SignedOut"
        val fullProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val path = frame.path.substringBefore('?')
                val body = JsonParser.parseObjectOrNull(frame.bodyJson)
                return when {
                    path == "/api/signal/account/status" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"auth":{"stage":"$stage","mode":"LinkedDevice","trouble":"Fine"}}""",
                    )
                    path == "/api/signal/account/link/confirm" -> {
                        confirmLinkCalled = true
                        stage = "Authenticated"
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"auth":{"stage":"Authenticated","mode":"LinkedDevice","deviceId":2,"trouble":"Fine"},"profile":{"aci":"aci:self","phone":"+14155550199","deviceName":"Alpha Phone"}}""",
                        )
                    }
                    path == "/api/signal/account/register/start" -> {
                        stage = "RegisterVerify"
                        BrokerResponseFrame(frame.callId, 200, """{"auth":{"stage":"RegisterVerify","mode":"PrimaryDevice","trouble":"Fine"}}""")
                    }
                    path == "/api/signal/account/chats" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"chats":[{"chat":"aci:maya","title":"Maya","kind":"DirectChat","unread":0,"pinned":true,"disappearingSeconds":300,"safetyState":"Unverified"}],"unread":0,"requests":0}""",
                    )
                    path == "/api/signal/account/history" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"messages":[{"id":101,"chat":"aci:hidden","senderId":"aci:self","senderName":"You","text":"Original","timestamp":1764750100000,"out":true,"receiptStatus":"delivered"}]}""",
                    )
                    path == "/api/signal/account/front" || path == "/api/signal/account/read" ->
                        BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                    path == "/api/signal/account/proposals" -> BrokerResponseFrame(frame.callId, 200, """{}""")
                    path == "/api/signal/account/reply" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"outcome":"delivered","message":{"id":102,"chat":"aci:hidden","senderId":"aci:self","senderName":"You","text":"${body?.stringOrNull("text")}","timestamp":1764750200000,"out":true,"replyTo":101,"receiptStatus":"sent"}}""",
                    )
                    path == "/api/signal/account/react" -> {
                        reactCalled = true
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"delivered"}""")
                    }
                    path == "/api/signal/account/edit" -> {
                        editCalled = true
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"outcome":"delivered","message":{"id":101,"chat":"aci:hidden","senderId":"aci:self","senderName":"You","text":"${body?.stringOrNull("text")}","timestamp":1764750100000,"out":true,"editCount":1,"editedAt":1764750250000,"receiptStatus":"delivered"}}""",
                        )
                    }
                    path == "/api/signal/account/delete" -> {
                        deleteCalled = true
                        BrokerResponseFrame(frame.callId, 200, """{"outcome":"delivered"}""")
                    }
                    path == "/api/signal/account/safety-number/aci%3Ahidden" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"chat":"aci:hidden","digits":"${"12345".repeat(12)}","state":"${if (safetyVerified) "Verified" else "Unverified"}"}""",
                    )
                    path == "/api/signal/account/safety-number/aci%3Ahidden/verify" -> {
                        safetyVerified = true
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"chat":"aci:hidden","digits":"${"12345".repeat(12)}","state":"Verified"}""",
                        )
                    }
                    path == "/api/signal/account/policy" && frame.method == "GET" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"mode":"ProposalOnly","autoChats":[],"allowAutoReact":false,"undoWindowMs":5000}""",
                    )
                    path == "/api/signal/account/policy" && frame.method == "PATCH" -> {
                        patchPolicyCalled = true
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"mode":"AutoReplyAllowlist","autoChats":[],"allowAutoReact":true,"undoWindowMs":5000}""",
                        )
                    }
                    path == "/api/signal/account/devices" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"devices":[{"id":1,"name":"Primary phone","isPrimary":true},{"id":2,"name":"Alpha Phone","isCurrent":true}]}""",
                    )
                    else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Not found"}}""")
                }
            }
        }
        val client = BinderResidentAgentClient(fullProbe, "signal-full")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        // Registration start transitions stage cleanly.
        store.updateRegisterPhone("+14155550199")
        assertTrue(store.startRegistration("Sms"))
        assertEquals(SignalAuthStage.REGISTER_VERIFY, store.uiState.value.status?.parsedStage)

        // Confirm link completes LinkSecondaryNaming -> Authenticated.
        assertTrue(store.confirmDeviceLink())
        assertTrue(confirmLinkCalled)
        assertTrue(store.uiState.value.isLinked)

        // Opening a chat NOT in uiState.chats (e.g. from search result) still resolves uiState.activeChat!
        store.openChat("aci:hidden", fallbackTitle = "Hidden Contact")
        assertNotNull(store.uiState.value.activeChat)
        assertEquals("Hidden Contact", store.uiState.value.activeChat?.title)

        // Reply, react, edit, delete, safety number, policy PATCH, and pending export persistence.
        val msg = store.uiState.value.messages.first()
        assertEquals("✓✓", msg.receiptIndicator)
        store.startReply(msg)
        store.updateComposer("Replying now")
        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertTrue(store.uiState.value.messages.any { it.id == "102" && it.replyTo == "101" })

        assertTrue(store.reactToMessage(msg.id, "👍"))
        assertTrue(reactCalled)

        store.startEdit(msg)
        store.updateComposer("Updated text")
        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertTrue(editCalled)
        assertTrue(store.uiState.value.messages.any { it.id == "101" && it.text == "Updated text" && it.isEdited })

        store.requestDeleteMessage(msg)
        assertTrue(store.confirmDeleteMessage(forEveryone = true))
        assertTrue(deleteCalled)

        assertTrue(store.openSafetyNumber("aci:hidden"))
        assertEquals(12, store.uiState.value.safetyNumberSheet?.digitGroups?.size)
        assertTrue(SignalContextBuilder.fromState(store.uiState.value).sensitive)
        assertTrue(store.verifySafetyNumber("aci:hidden"))
        assertEquals("Verified", store.uiState.value.safetyNumberSheet?.state)
        store.closeSafetyNumber()

        store.setSettingsOpen(true)
        assertEquals(2, store.uiState.value.linkedDevices.size)
        assertTrue(store.updatePolicy(SignalAgentPolicy(mode = "AutoReplyAllowlist", allowAutoReact = true)))
        assertTrue(patchPolicyCalled)
        assertEquals("AutoReplyAllowlist", store.uiState.value.agentPolicy.mode)

        // Pending export lives in SignalStore (survives Activity recreation).
        val sampleAtt = SignalAttachment(id = "att_exp", contentType = "image/png", fileName = "shot.png")
        store.stagePendingExport(sampleAtt, byteArrayOf(1, 2, 3))
        val exported = store.consumePendingExport()
        assertNotNull(exported)
        assertEquals("shot.png", exported?.attachment?.fileName)
        assertNull(store.consumePendingExport())
    }

    @Test
    fun expiredQrServerDisconnectCancelNamingConfirmAndSendErrorReasonWork() = runTest {
        var stage = "SignedOut"
        var trouble = "Fine"
        var nowMs = 1_764_750_200_000L
        var qrExpiresAt = 1_764_750_500_000L
        var qrUri: String? = null
        var failSendDelivery = false

        val probe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val path = frame.path.substringBefore('?')
                return when (path) {
                    "/api/signal/account/status" -> {
                        val qrField = qrUri?.let { ""","qrUri":"$it"""" } ?: ""
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"configured":true,"now":$nowMs,"auth":{"stage":"$stage","mode":"LinkedDevice","deviceId":${if (stage == "Authenticated") 2 else 0},"qrExpiresAt":$qrExpiresAt,"trouble":"$trouble"}$qrField}""",
                        )
                    }
                    "/api/signal/account/sign-in/qr" -> {
                        stage = "LinkSecondaryQr"
                        trouble = "Fine"
                        qrUri = "sgnl://linkdevice?uuid=exp-test&pub_key=Key123"
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"configured":true,"now":$nowMs,"auth":{"stage":"$stage","mode":"LinkedDevice","deviceId":0,"qrExpiresAt":$qrExpiresAt,"trouble":"Fine"},"qrUri":"$qrUri"}""",
                        )
                    }
                    "/api/signal/account/link/confirm" -> {
                        stage = "Authenticated"
                        qrUri = null
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"configured":true,"now":$nowMs,"auth":{"stage":"Authenticated","mode":"LinkedDevice","deviceId":2,"qrExpiresAt":0,"trouble":"Fine"}}""",
                        )
                    }
                    "/api/signal/account/chats" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"chats":[],"unread":0}""",
                    )
                    "/api/signal/account/history" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"messages":[]}""",
                    )
                    "/api/signal/account/front" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                    "/api/signal/account/proposals" -> BrokerResponseFrame(frame.callId, 200, """{}""")
                    "/api/signal/account/send" -> {
                        if (failSendDelivery) {
                            BrokerResponseFrame(
                                frame.callId,
                                200,
                                """{"outcome":"not-delivered","reason":"Recipient session unavailable."}""",
                            )
                        } else {
                            BrokerResponseFrame(
                                frame.callId,
                                200,
                                """{"outcome":"delivered","message":{"id":900,"chat":"aci:other","senderId":"self","senderName":"You","timestamp":$nowMs,"text":"Hi","out":true}}""",
                            )
                        }
                    }
                    else -> BrokerResponseFrame(frame.callId, 404, """{}""")
                }
            }
        }

        val client = BinderResidentAgentClient(probe, "signal-recovery")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()

        assertTrue(store.startDeviceLinking())
        assertTrue(store.uiState.value.isLinkingFlow)
        assertFalse(store.uiState.value.isQrExpired)

        nowMs = qrExpiresAt + 5_000L
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertTrue(store.uiState.value.isQrExpired)

        stage = "SignedOut"
        trouble = "QrExpired"
        qrUri = null
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertFalse(store.uiState.value.isLinkingFlow)
        assertNull(store.uiState.value.activeLink)
        assertNotNull(store.uiState.value.errorBanner)

        nowMs = 1_764_750_200_000L
        assertTrue(store.startDeviceLinking())
        store.cancelDeviceLinking()
        assertFalse(store.uiState.value.isLinkingFlow)
        assertNull(store.uiState.value.activeLink)
        store.refreshStatusAndData()
        assertFalse(store.uiState.value.isLinkingFlow)

        assertTrue(store.startDeviceLinking())
        stage = "LinkSecondaryNaming"
        trouble = "Fine"
        qrUri = null
        store.refreshStatusAndData()
        assertTrue(store.uiState.value.needsLinkNamingConfirmation)
        store.cancelDeviceLinking()
        assertFalse(store.uiState.value.needsLinkNamingConfirmation)
        assertFalse(store.uiState.value.isLinkingFlow)
        store.refreshStatusAndData()
        assertFalse(store.uiState.value.needsLinkNamingConfirmation)
        assertFalse(store.uiState.value.isLinkingFlow)

        assertTrue(store.startDeviceLinking())
        stage = "LinkSecondaryNaming"
        qrUri = null
        store.refreshStatusAndData()
        assertTrue(store.uiState.value.needsLinkNamingConfirmation)
        assertTrue(store.confirmDeviceLinking())
        assertTrue(store.uiState.value.isLinked)

        store.openChat("aci:other")
        assertNotNull(store.uiState.value.activeChat)
        assertEquals("aci:other", store.uiState.value.activeChat!!.id)

        failSendDelivery = true
        store.updateComposer("Check delivery")
        assertFalse(store.sendMessage(userInitiatedTap = true))
        assertEquals("Recipient session unavailable.", store.uiState.value.errorBanner)

        store.refreshStatusAndData(isBackgroundPoll = true)
        assertEquals("Recipient session unavailable.", store.uiState.value.errorBanner)
    }
}

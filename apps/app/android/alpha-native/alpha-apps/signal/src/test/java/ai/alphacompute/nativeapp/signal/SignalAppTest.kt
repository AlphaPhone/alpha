package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.chatkit.QrCodeEncoder
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalAppTest {

    internal interface VerifiedProbe : BinderBrokerProbe {
        override val ownerSession
            get() = session

        companion object {
            private val session = kotlinx.coroutines.flow.MutableStateFlow(
                ai.alphacompute.nativeapp.common.ipc.ResidentSession.read(
                    """{"state":"running","epoch":1,"ownerScope":"${"a".repeat(64)}"}""",
                    null,
                ),
            )
        }
    }

    private class FakeSignalProbe : VerifiedProbe {
        val frontChats = mutableListOf<String>()
        var reads = 0
        var inboundId = "m2"
        var historyGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var sendGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var state = "disconnected"
        var provisioningUri: String? = null
        var useLegacyLinkStartRoute = false
        var legacyRouteHit = false
        var replyDraft: String? = "Confirmed, see you shortly!"
        val sentMessages = mutableListOf<String>()
        val sentMediaPayloads = mutableListOf<Pair<String, Int>>()
        val attachmentBytes = mutableMapOf<String, Pair<String, ByteArray>>()
        val uploadedNames = mutableMapOf<String, String>()
        var includeInboundAttachment = false
        var proposalPending = false
        var proposalRevision = 1
        var decisionReply = """{"id":4,"told":"Delivered"}"""
        var proposalGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var approvalGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var approvalCount = 0
        var messageOutcome: String? = null
        var proposalApproved = false
        var wipedOnSignOut = false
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
                    state = "disconnected"
                    provisioningUri = null
                    wipedOnSignOut = body?.boolOrNull("wipe") == true
                    BrokerResponseFrame(frame.callId, 200, """{"state":"disconnected","wiped":$wipedOnSignOut}""")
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
                    historyGate?.await()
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
                            {"id":"$inboundId","chatId":"aci:maya","senderId":"aci:maya","senderName":"Maya Lin","direction":"inbound","text":"Meet at the studio at 5?","timestamp":1764750000000,"read":false$attJson},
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
                "/api/signal/account/search" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"query":"studio","results":[{"chatId":"aci:maya","chatTitle":"Maya Lin","messageId":"m2","senderId":"aci:maya","senderName":"Maya Lin","text":"Meet at the studio at 5?","timestamp":1764750000000}]}""",
                )
                "/api/signal/account/send" -> {
                    sendGate?.await()
                    val outcomeField = messageOutcome?.let { """"outcome":"$it",""" }.orEmpty()
                    val chat = body?.stringOrNull("chat").orEmpty()
                    val text = body?.stringOrNull("text").orEmpty()
                    val attachmentIds = body?.arrayOrNull("attachmentIds")?.strings().orEmpty()
                    if (attachmentIds.isEmpty()) {
                        sentMessages.add("$chat:$text")
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{${outcomeField}"sent":true,"message":{"id":"m3","chatId":"$chat","senderId":"aci-owner-1","senderName":"You","direction":"outbound","text":"$text","timestamp":1764750060000,"read":true}}""",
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
                "/api/signal/account/front" -> {
                    val chat = body?.stringOrNull("chat").orEmpty()
                    frontChats += chat
                    BrokerResponseFrame(frame.callId, 200, """{"chat":"$chat"}""")
                }
                "/api/signal/account/read" -> {
                    reads++
                    BrokerResponseFrame(frame.callId, 200, """{"unread":0}""")
                }
                "/api/signal/account/proposals" -> {
                    val json = if (proposalPending) {
                        """{"pending":{"id":4,"revision":$proposalRevision,"chatId":"aci:maya","chatTitle":"Maya Lin","text":"On my way now","createdAt":1764750010000}}"""
                    } else {
                        "{}"
                    }
                    proposalGate?.await()
                    BrokerResponseFrame(frame.callId, 200, json)
                }
                "/api/signal/account/proposals/approve" -> {
                    approvalCount++
                    approvalGate?.await()
                    proposalPending = false
                    proposalApproved = true
                    BrokerResponseFrame(frame.callId, 200, decisionReply)
                }
                "/api/signal/account/proposals/decline" -> {
                    proposalPending = false
                    BrokerResponseFrame(frame.callId, 200, """{"id":4,"told":"NotDelivered"}""")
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
    fun proposalDecisionsRequireTheDisplayedRevisionAndIgnoreStalePolls() = runTest {
        val probe = FakeSignalProbe().apply {
            state = "connected"
            proposalPending = true
        }
        val client = BinderResidentAgentClient(probe, "proposal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        val old = requireNotNull(store.uiState.value.pendingProposal)
        assertTrue(SignalContextBuilder.fromState(store.uiState.value).sensitive)
        assertNull(store.signalScreenSurface(SignalScreenFrame(store.uiState.value)))
        probe.proposalRevision++
        store.refreshProposal()
        assertFalse(store.decideProposal(old, approve = true))
        val latest = requireNotNull(store.uiState.value.pendingProposal)
        probe.proposalGate = kotlinx.coroutines.CompletableDeferred()
        val poll = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.refreshProposal() }
        probe.approvalGate = kotlinx.coroutines.CompletableDeferred()
        val deciding = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            store.decideProposal(latest, approve = true)
        }
        assertFalse(store.decideProposal(latest, approve = true))
        assertFalse(store.decideProposal(latest, approve = false))
        assertEquals(1, probe.approvalCount)
        probe.approvalGate!!.complete(Unit)
        assertTrue(deciding.await())
        probe.proposalGate!!.complete(Unit)
        poll.await()
        assertNull(store.uiState.value.pendingProposal)
    }

    @Test
    fun decisionRequiresConfirmedReceiptForTheRightIdAndOwner() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(probe, "decision-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        for (reply in listOf(
            """{"id":4,"told":"Stale"}""",
            """{"id":4,"told":"Unsure"}""",
            """{"id":5,"told":"Delivered"}""",
            """{}""",
        )) {
            probe.proposalPending = true
            probe.decisionReply = reply
            store.refreshProposal()
            assertFalse(store.decideProposal(store.uiState.value.pendingProposal, approve = true))
            assertNotNull(store.uiState.value.errorBanner)
            assertFalse(store.uiState.value.proposalBusy)
        }
        probe.proposalPending = true
        probe.approvalGate = kotlinx.coroutines.CompletableDeferred()
        store.refreshProposal()
        val deciding = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            store.decideProposal(store.uiState.value.pendingProposal, approve = true)
        }
        probe.state = "disconnected"
        store.refreshStatusAndData()
        probe.state = "connected"
        probe.proposalRevision++
        store.refreshStatusAndData()
        val current = requireNotNull(store.uiState.value.pendingProposal)
        probe.approvalGate!!.complete(Unit)
        assertFalse(deciding.await())
        assertTrue(current === store.uiState.value.pendingProposal)
    }

    @Test
    fun deepLinksRequireAnExactTargetAndUnconfirmedDeliveryDoesNotClearDraft() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(probe, "deeplink-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.handleDeepLink(ParsedSignalIntent("other person", "private"))
        assertNull(store.uiState.value.activeChatId)
        store.handleDeepLink(ParsedSignalIntent("+1 718 555 0142", "private"))
        assertNull(store.uiState.value.activeChatId)
        store.handleDeepLink(ParsedSignalIntent("Alpha Core", "private"))
        assertEquals("grp:alpha", store.uiState.value.activeChatId)
        assertTrue(store.uiState.value.messages.isEmpty())
        assertNotNull(store.uiState.value.errorBanner)
        store.handleDeepLink(ParsedSignalIntent("Maya Lin", "new"))
        assertEquals("grp:alpha", store.uiState.value.activeChatId)
        probe.messageOutcome = "unknown"
        assertFalse(store.sendMessage())
        assertEquals("private", store.uiState.value.composerText)
        assertNotNull(store.uiState.value.errorBanner)
    }

    @Test
    fun pausedConversationReleasesNoticesAndNeverAcknowledgesLateHistory() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val probe = FakeSignalProbe().apply {
            state = "connected"
            inboundId = "42"
            historyGate = gate
        }
        val client = BinderResidentAgentClient(probe, "signal-foreground")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        val opening = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            store.openChat("aci:maya")
        }
        assertTrue(store.uiState.value.loadingMessages)
        store.setResumed(false)
        gate.complete(Unit)
        opening.await()
        assertEquals(listOf("aci:maya", ""), probe.frontChats)
        assertEquals(0, probe.reads)
        assertFalse(store.uiState.value.loadingMessages)
        assertTrue(store.uiState.value.messages.isEmpty())
        store.setResumed(true)
        store.refreshStatusAndData()
        assertEquals(1, probe.reads)
        assertEquals(0, store.uiState.value.activeChat?.unreadCount)
        assertTrue(store.unlinkDevice())
        assertEquals(listOf("aci:maya", "", "aci:maya", ""), probe.frontChats)
    }

    @Test
    fun hiddenConversationWaitsForResumeBeforeClaimingOrReading() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected"; inboundId = "42" }
        val client = BinderResidentAgentClient(probe, "signal-paused")
        client.connect()
        val store = SignalStore(SignalApiClient(client), initiallyResumed = false)
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertTrue(probe.frontChats.isEmpty())
        assertEquals(0, probe.reads)
        store.setResumed(true)
        store.refreshStatusAndData()
        store.closeChat()
        assertEquals(listOf("aci:maya", ""), probe.frontChats)
        assertEquals(1, probe.reads)
    }

    @Test
    fun delayedSendCannotCrossVisitsOrClearNewerEdits() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(probe, "send-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        suspend fun checkSend(navigate: suspend () -> Unit) {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            probe.sendGate = gate
            store.updateComposer("old message")
            val send = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.sendMessage() }
            assertTrue(store.uiState.value.sendingMessage)
            navigate()
            store.updateComposer("replacement")
            gate.complete(Unit)
            assertTrue(send.await())
            assertFalse(store.uiState.value.sendingMessage)
            assertEquals("replacement", store.uiState.value.composerText)
        }
        checkSend { store.openChat("aci:omar") }
        assertFalse(store.uiState.value.messages.any { it.text == "old message" })
        store.openChat("aci:maya")
        checkSend {
            store.closeChat()
            store.openChat("aci:maya")
        }
        assertFalse(store.uiState.value.messages.any { it.text == "old message" })
        checkSend {}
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

        assertFalse(store.sendMessage(userInitiatedTap = false))
        assertTrue(probe.sentMessages.isEmpty())

        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals(listOf("aci:maya:Confirmed, see you shortly!"), probe.sentMessages)
        assertEquals("", store.uiState.value.composerText)
        assertEquals(3, store.uiState.value.messages.size)

        store.updateSearchQuery("studio")
        store.runSearch()
        assertEquals(1, store.uiState.value.searchResults.size)

        assertTrue(store.unlinkDevice(wipe = true))
        assertTrue(probe.wipedOnSignOut)
        assertFalse(store.uiState.value.isLinked)
        assertTrue(store.uiState.value.chats.isEmpty())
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

    @Test
    fun resumeWaitsForProviderIdentityBeforeSuppressingNoticesOrRevealingThePreviousChat() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(fake, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        store.updateComposer("Private draft")
        store.setResumed(false)
        store.setResumed(true)
        assertTrue(store.uiState.value.checkingIdentity)
        assertEquals(listOf("aci:maya", ""), fake.frontChats)
        fake.state = "disconnected"
        store.refreshStatusAndData()
        assertFalse(store.uiState.value.checkingIdentity)
        assertNull(store.uiState.value.activeChatId)
        assertTrue(store.uiState.value.composerText.isEmpty())
        assertEquals(listOf("aci:maya", ""), fake.frontChats)
    }

    @Test
    fun retainedConversationAndPendingSendSurvivePauseButReconnectDropsPickerAndDraft() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        val identity = MutableStateFlow(fake.ownerSession.value)
        val probe = object : BinderBrokerProbe by fake {
            override val ownerSession = identity
        }
        val sessions = SignalSessions(backgroundScope, probe)
        sessions.client.connect()
        sessions.setResumed(true)
        testScheduler.runCurrent()
        val original = requireNotNull(sessions.binding.value)
        val store = original.store
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        store.updateComposer("First draft")
        fake.sendGate = CompletableDeferred()
        sessions.submit(store) { sendMessage() }
        testScheduler.runCurrent()
        assertTrue(store.uiState.value.sendingMessage)
        store.updateComposer("Next draft")
        sessions.setResumed(false)
        sessions.setResumed(true)
        fake.sendGate!!.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(original === sessions.binding.value)
        assertEquals(listOf("aci:maya:First draft"), fake.sentMessages)
        assertEquals("Next draft", store.uiState.value.composerText)
        assertFalse(store.uiState.value.sendingMessage)

        sessions.pendingImportVisit = store.chatVisit
        identity.value = null
        assertFalse(sessions.isCurrent(store))
        sessions.submit(store) { sendMessage() }
        testScheduler.runCurrent()
        assertNull(sessions.binding.value)
        assertNull(sessions.pendingImportVisit)
        identity.value = fake.ownerSession.value
        testScheduler.runCurrent()
        val rebound = requireNotNull(sessions.binding.value).store
        assertFalse(rebound === store)
        assertNull(rebound.uiState.value.activeChatId)
        assertTrue(rebound.uiState.value.composerText.isEmpty())
        assertEquals(1, fake.sentMessages.size)
    }

    @Test
    fun replacementOwnerCancelsQueuedActionsEvenBeforeTheActivityIsRecreated() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        val identity = MutableStateFlow(fake.ownerSession.value)
        val sessions = SignalSessions(backgroundScope, object : BinderBrokerProbe by fake {
            override val ownerSession = identity
        })
        testScheduler.runCurrent()
        val previous = requireNotNull(sessions.binding.value)
        val wait = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        sessions.submit(previous.store) {
            try {
                wait.await()
            } finally {
                stopped.complete(Unit)
            }
        }
        testScheduler.runCurrent()
        assertFalse(stopped.isCompleted)
        identity.value = ResidentSession.read(
            """{"state":"running","epoch":2,"ownerScope":"${"b".repeat(64)}"}""", null,
        )
        testScheduler.runCurrent()
        assertTrue(stopped.isCompleted)
        assertFalse(previous.jobs.coroutineContext[kotlinx.coroutines.Job]!!.isActive)
        assertFalse(sessions.isCurrent(previous.store))
        assertTrue(sessions.isCurrent(requireNotNull(sessions.binding.value).store))
    }

    @Test
    fun handoffsAndStaleMessageActionsCannotReplaceUserEditsOrTargetAnotherChat() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(fake, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat("aci:maya", prefillDraft = "Initial")
        store.updateComposer("User edit")
        val own = store.uiState.value.messages.first { it.isOutbound }
        store.startEdit(own)
        assertNull(store.uiState.value.editingMessage)
        for (target in listOf("chat/aci:other", "list", "inbox?search=another")) {
            val verified = VerifiedAgentOpen(
                uri = "alpha://signal/$target",
                claimId = "signal",
                ticket = 1,
                nonce = "draft",
                payload = null,
                replySink = AgentOpenReplySink { _, switched, _, _ -> assertFalse(switched) },
            )
            assertFalse(SignalAgentOpenHandler.apply(store, verified))
            assertEquals("aci:maya", store.uiState.value.activeChatId)
            assertEquals("User edit", store.uiState.value.composerText)
        }
        store.updateComposer("")
        val foreign = own.copy(chatId = "aci:other")
        store.startReply(foreign)
        store.startEdit(foreign)
        store.requestDeleteMessage(foreign)
        assertFalse(store.reactToMessage("999", "👍"))
        assertNull(store.uiState.value.replyingToMessage)
        assertNull(store.uiState.value.editingMessage)
        assertNull(store.uiState.value.pendingDeleteMessage)
        assertTrue(fake.sentMessages.isEmpty())
    }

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

        assertNotNull(store.uiState.value.pendingProposal)
        assertTrue(store.decideProposal(store.uiState.value.pendingProposal, approve = true))
        assertTrue(probe.proposalApproved)
        assertNull(store.uiState.value.pendingProposal)

        val frameCache = SignalScreenFrameCache()
        val actions = ScreenActions<Any, SignalScreenFrame> { store.signalScreenSurface(it) }
        val assistant = Any()
        val listFrame = requireNotNull(frameCache.frame(store.uiState.value))
        val listOffer = requireNotNull(actions.offer(assistant, listFrame))
        assertEquals("signal-chats", listOffer.layer)
        val searchId = listOffer.targets.single { it.label == SIGNAL_SEARCH_LABEL }.id
        assertTrue(actions.perform(assistant, frameCache.frame(store.uiState.value), searchId, ScreenInput.Fill("Maya")) == true)
        assertEquals("Maya", store.uiState.value.searchQuery)

        assertTrue(SignalIntentParser.isPairingLink("android.intent.action.VIEW", "SGNL://LinkDevice?uuid=abc&pub_key=xyz"))
        assertFalse(SignalIntentParser.isPairingLink("android.intent.action.VIEW", "sgnl://chat?text=linkdevice"))
        assertNull(SignalIntentParser.parse("android.intent.action.VIEW", "sgnl://linkdevice?uuid=abc&pub_key=xyz"))
        val deepLink = requireNotNull(SignalIntentParser.parse("android.intent.action.VIEW", "sgnl://chat?phone=%2B14155550142&text=Hi+Maya"))
        store.handleDeepLink(deepLink)
        assertEquals("aci:maya", store.uiState.value.activeChatId)
        assertEquals("Hi Maya", store.uiState.value.composerText)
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

        assertTrue(store.decideProposal(store.uiState.value.pendingProposal, approve = false))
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
        val otpProbe = object : VerifiedProbe {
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

        val actions = ScreenActions<Any, SignalScreenFrame> { store.signalScreenSurface(it) }
        assertNull(actions.offer(Any(), SignalScreenFrameCache().frame(store.uiState.value)))
        assertFalse(store.generateAiDraftReply())
    }

    @Test
    fun unreachableAndNotOfferedStatesStayEmptyWithoutDummyData() = runTest {
        val offlineProbe = object : VerifiedProbe {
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

        val missingProbe = object : VerifiedProbe {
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
        assertFalse(store.uiState.value.canSendMessage)
        assertFalse(store.sendMessage(userInitiatedTap = true))
        assertTrue(probe.uploadedNames.isEmpty())
        store.updateComposer("Here is the brief")
        assertTrue(store.uiState.value.canSendMessage)
        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals(listOf("aci:maya" to 1), probe.sentMediaPayloads)
        assertTrue(store.uiState.value.pendingAttachments.isEmpty())
        assertEquals("Here is the brief", store.uiState.value.chats.first { it.id == "aci:maya" }.lastMessage)
        val sent = store.uiState.value
        val payload = sent.attachmentPayloads.getValue("att_sent_1")
        val attachment = sent.messages.flatMap { it.attachments }.single { it.id == "att_sent_1" }
        assertTrue(payload.bytes.contentEquals(pdfBytes))
        assertTrue(sent.containsAttachment(attachment, payload.bytes))
        assertFalse(sent.containsAttachment(attachment, payload.bytes.copyOf()))
        assertFalse(sent.copy(activeChatId = null).containsAttachment(attachment, payload.bytes))
        assertFalse(sent.copy(activeChatId = "aci:other").containsAttachment(attachment, payload.bytes))
        assertFalse(sent.copy(messages = emptyList()).containsAttachment(attachment, payload.bytes))
        assertFalse(sent.copy(messages = sent.messages.map { it.copy(deletedForEveryone = true) })
            .containsAttachment(attachment, payload.bytes))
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

        assertTrue(store.unlinkDevice(wipe = true))
        assertTrue(store.uiState.value.attachmentPayloads.isEmpty())
    }

    @Test
    fun parsesPluginSignalWireSchemaEndToEnd() = runTest {
        var stage = "SignedOut"
        var qrUri: String? = null
        var proposalJson = """{"pending":{"id":11,"opKind":"SendMessage","chat":"aci:jordan","title":"Jordan","targetMsg":0,"text":"Running 5 mins late","revision":2,"createdAt":1764750200000}}"""
        val sampleBytes = "plugin-photo-bytes".toByteArray()
        val pluginProbe = object : VerifiedProbe {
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
        assertEquals("SendMessage", pendingText.opKind)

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

        proposalJson = """{"pending":{"id":12,"opKind":"DeleteMessage","chat":"aci:jordan","title":"Jordan","targetMsg":501,"text":"","revision":1,"createdAt":1764750210000}}"""
        store.refreshProposal()
        val nonTextProposal = store.uiState.value.pendingProposal
        assertNotNull(nonTextProposal)
        assertEquals("DeleteMessage", nonTextProposal!!.opKind)
        assertTrue(nonTextProposal.text.contains("#501"))
        assertEquals("Agent Signal delete waiting for approval", nonTextProposal.displayActionHeading)

        assertNull(
            SignalApiClient.parseProposal(
                JsonParser.parseObjectOrNull("""{"id":13,"opKind":"SendText","chat":"aci:jordan","text":"","revision":1}""")!!,
            ),
        )
        assertNull(
            SignalApiClient.parseProposal(
                JsonParser.parseObjectOrNull("""{"id":13,"opKind":"FutureOp","chat":"aci:jordan","text":"hello","revision":1}""")!!,
            ),
        )
        val invalidSend = SignalApiClient.parseProposal(
            JsonParser.parseObjectOrNull("""{"id":13,"opKind":"SendMessage","chat":"aci:jordan","title":"Jordan","text":"","revision":1}""")!!,
        )
        assertNull(invalidSend)
    }

    @Test
    fun expiredQrServerDisconnectCancelNamingConfirmAndSendErrorReasonWork() = runTest {
        var stage = "SignedOut"
        var trouble = "Fine"
        var nowMs = 1_764_750_200_000L
        var qrExpiresAt = 1_764_750_500_000L
        var qrUri: String? = null
        var failSendDelivery = false

        val probe = object : VerifiedProbe {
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

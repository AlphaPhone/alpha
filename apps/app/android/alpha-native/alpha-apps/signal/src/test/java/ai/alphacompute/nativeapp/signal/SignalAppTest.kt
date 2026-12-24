package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.chatkit.QrCodeEncoder
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalAppTest {
    @Test
    fun unmessagedChatsKeepThePhoneInboxOrderWhilePinsAndNewerMessagesStayFirst() {
        val first = SignalChat(id = "first", type = "direct", title = "Zulu")
        val second = first.copy(id = "second", title = "Alpha", lastMessageAt = 0L)
        val recent = first.copy(id = "recent", lastMessageAt = 20L)
        val pinned = first.copy(id = "pin", pinned = true)
        val rows = listOf(first, recent, pinned, second)
        assertEquals(listOf("pin", "recent", "first", "second"), SignalStore.sortChats(rows).map { it.id })
        assertEquals(listOf("second", "first"), SignalStore.sortChats(listOf(second, first)).map { it.id })
    }

    @Test
    fun unnamedPeopleUseOnlyAnExactUnambiguousContactAndKeepTheOriginalRoutingIdentity() {
        val id = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb"
        val phone = "+14155550101"
        val unknown = SignalChat("aci:$id", "direct", id, aci = id)
        assertEquals("Signal contact", unknown.safeLabel())
        assertNull(unknown.nameLookupNumber())
        val numbered = unknown.copy(number = phone)
        assertEquals(phone, numbered.safeLabel())
        assertEquals(phone, numbered.nameLookupNumber())
        assertEquals(phone, numbered.copy(title = "ACI:$id").safeLabel())
        val prefixed = numbered.copy(title = "ACI: $id")
        assertEquals(phone, prefixed.safeLabel())
        assertEquals(phone, prefixed.nameLookupNumber())
        assertEquals("Signal contact", unknown.copy(title = "PNI: $id").safeLabel())
        assertEquals("aci:$id", numbered.id)
        assertEquals(id, numbered.title)
        assertEquals("Mina", numbered.copy(title = "Mina").safeLabel())
        assertNull(numbered.copy(title = "Mina").nameLookupNumber())
        assertNull(numbered.copy(number = "5550101").nameLookupNumber())
        assertNull(numbered.copy(type = "group").nameLookupNumber())
        assertNull(numbered.copy(type = "note-to-self").nameLookupNumber())
        assertEquals("Note to Self", numbered.copy(type = "note-to-self").safeLabel())
        val row = SignalNameCandidate(11L, phone, "Mina")
        assertEquals("Mina", exactSignalName(phone, listOf(row, row)))
        assertNull(exactSignalName(phone, listOf(row, row.copy(contactId = 12L))))
        assertNull(exactSignalName(phone, listOf(row, row.copy(name = "Someone else"))))
        assertNull(exactSignalName(phone, listOf(row.copy(number = "+44155550101"))))
        assertNull(exactSignalName(phone, listOf(row.copy(name = id))))
        assertNull(exactSignalName(phone, listOf(row.copy(name = "UUID: $id"))))
        assertNull(exactSignalName(phone, emptyList()))
    }

    @Test
    fun anonymousPatternsAreLocalStableAndNeverReplaceAnActualNameOrNumber() {
        val owner = "bbbbbbbb-2222-4333-8444-cccccccccccc"
        val first = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb"
        val second = "dddddddd-1111-4222-8333-eeeeeeeeeeee"
        val chat = SignalChat("aci:$first", "direct", first, aci = first)
        val marker = requireNotNull(chat.signalPattern(owner))
        assertEquals(marker, chat.copy(aci = "aci:$first", pinned = true).signalPattern("aci:$owner"))
        assertFalse(marker == chat.copy(id = "aci:$second", title = second, aci = second).signalPattern(owner))
        assertFalse(marker == chat.signalPattern(second))
        assertFalse(marker.description.contains(first))
        assertEquals("Signal contact", chat.safeLabel())
        assertNull(chat.signalPattern(null))
        assertNull(chat.copy(title = "River").signalPattern(owner))
        assertNull(chat.copy(type = "group").signalPattern(owner))
        assertNull(chat.copy(type = "note-to-self").signalPattern(owner))
        val phone = "+14155550101"
        val numbered = SignalChat(phone, "direct", phone)
        assertEquals(phone, numbered.contactNumber())
        assertNull(numbered.signalPattern(owner))
        assertNull(numbered.copy(number = "+14155550102").contactNumber())
        val unique = SignalNameCandidate(42, phone, null)
        assertEquals(42L, exactSignalContactId(phone, listOf(unique)))
        assertNull(exactSignalContactId(phone, listOf(unique, unique.copy(contactId = 43))))
        assertNull(exactSignalContactId(phone, listOf(unique.copy(number = "5550101"))))
    }

    @Test
    fun chatImagesStayOutOfDiagnosticsAndUnnamedGroupsKeepTheirInternalRoute() = runTest {
        val image = "/9j/AAAA"
        val fake = FakeSignalProbe()
        fake.intercept = { frame ->
            if (frame.path.substringBefore('?') == "/api/signal/account/chats") BrokerResponseFrame(
                frame.callId, 200,
                """{"chats":[{"chat":"group:fixture","title":"group:fixture","kind":"GroupV2","nativeContactThumbnail":"$image"},
                    {"chat":"group:team","title":"Book club","kind":"GroupV2","nativeContactThumbnail":"invalid"}]}""",
            ) else null
        }
        val client = BinderResidentAgentClient(fake, "signal")
        client.connect()
        val result = SignalApiClient(client).listChats()
        check(result is SignalApiResult.Ok)
        val chats = result.value.chats
        assertEquals("group:fixture", chats.first().id)
        assertEquals("Signal Group", chats.first().title)
        assertEquals(image, chats.first().thumbnail?.encoded)
        assertFalse(chats.toString().contains(image))
        assertEquals("Book club", chats.last().title)
        assertNull(chats.last().thumbnail)
        assertNull(SignalThumbnail.fromList("/9j/" + "A".repeat(4096)))
        client.disconnect()
    }

    @Test
    fun listChatsSupportsThumbnailBudgetAbove32KiB() = runTest {
        val image = "/9j/" + "A".repeat(2396) // 2400 chars valid base64 JPEG prefix (< 5464 cap)
        val count = 18 // 18 * 2400 = 43,200 chars (> 32 KiB cap, well under 192 KiB cap)
        val rows = (0 until count).joinToString(",") { idx ->
            """{"chat":"11111111-1111-4111-8111-${idx.toString().padStart(12, '0')}","title":"Contact $idx","kind":"DirectChat","nativeContactThumbnail":"$image"}"""
        }
        val fake = FakeSignalProbe()
        fake.intercept = { frame ->
            if (frame.path.substringBefore('?') == "/api/signal/account/chats") {
                BrokerResponseFrame(frame.callId, 200, """{"chats":[$rows]}""")
            } else {
                null
            }
        }
        val client = BinderResidentAgentClient(fake, "signal-thumbs")
        client.connect()
        val result = SignalApiClient(client).listChats()
        check(result is SignalApiResult.Ok)
        assertEquals(count, result.value.chats.size)
        assertEquals(count, result.value.chats.count { it.thumbnail != null })
        client.disconnect()
    }

    @Test
    fun groupSenderLabelShowsBackendResolvedDirectoryNameWithoutDirectChatRow() = runTest {
        val id = "cccccccc-1111-4222-8333-dddddddddddd"
        val group = """{"chat":"group:fixture","title":"Alpha Team","kind":"GroupV2"}"""
        val fixture = ListedSignal(group)
        fixture.history = """{"chat":"group:fixture","messages":[
            {"id":11,"text":"Ship it","senderId":"$id","senderName":"Devon Brooks","timestamp":11},
            {"id":12,"text":"Anonymous","senderId":"$id","senderName":"$id","timestamp":12}
        ]}"""
        val store = fixture.store
        store.refreshStatusAndData()
        store.openChat("group:fixture")
        val shown = store.uiState.value
        assertEquals("Devon Brooks", shown.groupSenderLabel(shown.messages[0]))
        assertEquals("Signal contact", shown.groupSenderLabel(shown.messages[1]))
    }

    private val digits60 = "272118869461206461925804777114775942157899894487988143090366"
    private val scannable = "CAISIgogdvBHyjr9sTpq6uGmCcW20y7xDJ4gpGvL1qMFTlq+R7IaIgogFKYOs2vlJVXEtpbLzd72ElJGPRDrq6bsn/AeQ0j6wQA="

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
        var intercept: suspend (BrokerRequestFrame) -> BrokerResponseFrame? = { null }
        val frontChats = mutableListOf<String>()
        val reads: Int get() = readCalls.size
        var inboundId = "m2"
        var historyGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var sendGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var state = "disconnected"
        var provisioningUri: String? = null
        var useFallbackLinkStartRoute = false
        var fallbackRouteHit = false
        var beforeResponse: suspend (String) -> Unit = {}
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
            intercept(frame)?.let { return it }
            recordedTimeouts.add(path to timeoutMs)
            beforeResponse(path)
            val body = JsonParser.parseObjectOrNull(frame.bodyJson)
            return when (path) {
                "/api/signal/account/status" -> BrokerResponseFrame(frame.callId, 200, statusJson())
                "/api/signal/account/sign-in/qr" -> {
                    if (useFallbackLinkStartRoute) {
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
                    fallbackRouteHit = true
                    state = "linking"
                    provisioningUri = "sgnl://linkdevice?uuid=fallback-uuid&pub_key=QUFBQUFBQUFBQUFB"
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"state":"linking","provisioningUuid":"fallback-uuid","provisioningUri":"$provisioningUri","deviceName":"Alpha Phone","expiresAt":1764750300000}""",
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
                        {"id":"aci:maya","type":"direct","title":"Maya Lin","number":"+14155550142","aci":"aci:maya","lastMessage":"Meet at the studio at 5?","lastMessageAt":1764750000000,"unreadCount":${if (readCalls.isEmpty()) 1 else 0}},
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
                "/api/signal/account/search" -> {
                    searchCalls.add(frame.path)
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"query":"studio","results":[{"chatId":"aci:maya","chatTitle":"Maya Lin","messageId":"m2","senderId":"aci:maya","senderName":"Maya Lin","text":"Meet at the studio at 5?","timestamp":1764750000000}]}""",
                    )
                }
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
    fun loopbackRetainsQrLinkingWithoutCollectingPrimaryAccountSecrets() = runTest {
        val fake = FakeSignalProbe()
        val client = BinderResidentAgentClient(fake, "signal-capabilities")
        client.connect()
        val store = SignalStore(SignalApiClient(client), linkedDeviceOnly = true)
        store.refreshStatusAndData()
        assertTrue(store.uiState.value.linkedDeviceOnly)
        store.selectOnboardingChoice(SignalOnboardingChoice.REGISTER)
        assertEquals(SignalOnboardingChoice.HUB, store.uiState.value.onboardingChoice)
        store.updateRegisterPhone("+14155550199")
        assertFalse(store.startRegistration("Sms"))
        store.selectOnboardingChoice(SignalOnboardingChoice.MIGRATE)
        assertEquals(SignalOnboardingChoice.HUB, store.uiState.value.onboardingChoice)
        assertFalse(store.startMigration("DirectDeviceTransfer"))
        assertFalse(fake.recordedTimeouts.any { (path, _) -> "/register/" in path || "/migrate/" in path })
        store.selectOnboardingChoice(SignalOnboardingChoice.LINK)
        assertTrue(store.startDeviceLinking())
        assertNotNull(store.uiState.value.activeProvisioningUri)
        store.cancelDeviceLinking()
        assertTrue(store.uiState.value.linkedDeviceOnly)
        assertEquals("", store.uiState.value.registerPhoneInput)
    }

    @Test
    fun unsupportedProviderReturnsToTheHubWithoutLeavingSecretsOrRetrying() = runTest {
        val fake = FakeSignalProbe()
        var attempts = 0
        fake.intercept = { frame ->
            if ("/register/" in frame.path) {
                attempts++
                BrokerResponseFrame(frame.callId, 501, """{"error":{"code":"BRIDGE_UNSUPPORTED","message":"Unsupported."}}""")
            } else null
        }
        val client = BinderResidentAgentClient(fake, "provider-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.selectOnboardingChoice(SignalOnboardingChoice.REGISTER)
        store.updateRegisterPhone("+14155550199")
        assertFalse(store.startRegistration())
        assertEquals(1, attempts)
        assertTrue(store.uiState.value.linkedDeviceOnly)
        assertEquals(SignalOnboardingChoice.HUB, store.uiState.value.onboardingChoice)
        assertEquals("", store.uiState.value.registerPhoneInput)
        assertTrue(store.uiState.value.errorBanner.orEmpty().contains("Link existing account"))
        assertFalse(store.startMigration())
        assertEquals(1, attempts)
        assertTrue(store.startDeviceLinking())
    }

    @Test
    fun safetyNumberRequiresTheSameVisitDigitsFingerprintAndVerifiedReceipt() = runTest {
        val digits = digits60.chunked(5).joinToString(" ")
        val fake = FakeSignalProbe().apply { state = "connected" }
        var fingerprint = scannable
        var chat = "aci:maya"
        var supplied = digits
        var verified = false
        var posts = 0
        var wait: CompletableDeferred<Unit>? = null
        fake.intercept = { frame ->
            if ("/safety-number/" !in frame.path) null else {
                val post = frame.method == "POST"
                if (post) posts++ else wait?.await()
                val state = if (post && verified) "Verified" else "Unverified"
                BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"chat":"$chat","digits60":"$supplied","fingerprint":"$fingerprint","state":"$state"}""",
                )
            }
        }
        val client = BinderResidentAgentClient(fake, "safety-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat(chat)
        for (invalid in listOf("12345", digits60.take(32), digits60.reversed())) {
            supplied = invalid
            assertFalse(store.openSafetyNumber(chat))
        }
        supplied = digits
        for (invalid in listOf("", "abcd".repeat(8), "0".repeat(100), scannable.replaceFirst("CAIS", "CAES"))) {
            fingerprint = invalid
            assertFalse(store.openSafetyNumber(chat))
        }
        fingerprint = scannable
        chat = "aci:other"
        assertFalse(store.openSafetyNumber("aci:maya"))
        chat = "aci:maya"
        assertTrue(store.openSafetyNumber(chat))
        val first = requireNotNull(store.uiState.value.safetyNumberSheet)
        assertEquals(12, first.digitGroups.size)
        assertNull(SignalScreenFrameCache(SignalScreenMounts {}).rendered(store.uiState.value, setOf(SIGNAL_MESSAGE_FIELD_LABEL)))
        fingerprint = Base64.getEncoder().encodeToString(
            Base64.getDecoder().decode(scannable).also { it[72] = (it[72].toInt() xor 1).toByte() },
        )
        assertFalse(store.verifySafetyNumber(chat, first))
        assertNull(store.uiState.value.safetyNumberSheet)
        assertTrue(store.openSafetyNumber(chat))
        assertFalse(store.verifySafetyNumber(chat, first))
        wait = CompletableDeferred()
        val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.verifySafetyNumber(chat) }
        store.closeChat()
        store.openChat(chat)
        wait!!.complete(Unit)
        assertFalse(pending.await())
        assertEquals(0, posts)
        assertNull(store.uiState.value.safetyNumberSheet)
        assertTrue(store.openSafetyNumber(chat))
        assertFalse(store.verifySafetyNumber(chat))
        assertEquals(1, posts)
        verified = true
        assertTrue(store.openSafetyNumber(chat))
        assertTrue(store.verifySafetyNumber(chat))
        assertFalse(store.verifySafetyNumber(chat))
        assertEquals(2, posts)
        assertEquals("Verified", store.uiState.value.safetyNumberSheet?.state)
    }

    private fun listedRow(
        id: String,
        preview: String = id,
        message: String = "8",
        request: String = "Accepted",
        unread: Int = 1,
        blocked: Boolean = false,
    ): String = """{"chat":"$id","title":"$id","requestState":"$request","unread":$unread,"blocked":$blocked,
        "lastMessage":{"chat":"$preview","id":$message,"text":"Preview","timestamp":100}}"""

    private class ListedSignal(var rows: String) {
        val calls = mutableListOf<Pair<String, Long>>()
        var revision = 1
        var history: String? = null
        var receipt: suspend (String, Long) -> String = { chat, id -> """{"chat":"$chat","unread":0,"readUpTo":$id}""" }
        var serve: suspend (BrokerRequestFrame) -> String? = { null }
        val store: SignalStore

        init {
            val probe = FakeSignalProbe().apply { state = "connected" }
            probe.intercept = { frame ->
                serve(frame)?.let { BrokerResponseFrame(frame.callId, 200, it) } ?: when (frame.path.substringBefore('?')) {
                    "/api/signal/account/status" -> BrokerResponseFrame(
                        frame.callId, 200,
                        """{"auth":{"stage":"Authenticated","deviceId":2,"credentialRev":$revision},"profile":{"aci":"aci:owner"}}""",
                    )
                    "/api/signal/account/chats" -> BrokerResponseFrame(frame.callId, 200, """{"chats":[$rows]}""")
                    "/api/signal/account/history" -> history?.let { BrokerResponseFrame(frame.callId, 200, it) }
                    "/api/signal/account/read" -> {
                        val body = requireNotNull(JsonParser.parseObjectOrNull(frame.bodyJson))
                        val chat = requireNotNull(body.stringOrNull("chat"))
                        val id = requireNotNull(body.longOrNull("upTo"))
                        calls.add(chat to id)
                        BrokerResponseFrame(frame.callId, 200, receipt(chat, id))
                    }
                    else -> null
                }
            }
            val client = BinderResidentAgentClient(probe, "signal-listed")
            client.connect()
            store = SignalStore(SignalApiClient(client))
        }

        fun menu(): SignalUiState {
            store.setOverlay(SignalOverlay.LIST_OPTIONS)
            return store.uiState.value
        }
    }

    private fun historyOf(vararg messages: Triple<Int, Int, Boolean>): String =
        """{"chat":"aci:maya","messages":[${messages.joinToString(",") { (id, at, out) ->
            """{"id":$id,"chat":"aci:maya","text":"Message $id","timestamp":$at,"out":$out}"""
        }}]}"""

    // spec/app/signal/index.md, "The open chat is read again when its row in the list names a newer message than the chat shows"
    @Test
    fun messagesThatCrossTheOwnersSendAppearAndAreMarkedRead() = runTest {
        val fixture = ListedSignal(listedRow("aci:maya", unread = 0))
        val store = fixture.store
        fun shown() = store.uiState.value.messages.map { it.id }
        fixture.history = historyOf(Triple(1, 90, false))
        fixture.serve = { frame ->
            if (frame.path.endsWith("/send")) {
                fixture.history = historyOf(Triple(1, 90, false), Triple(2, 100, false), Triple(3, 101, true))
                """{"outcome":"delivered","message":{"id":3,"chat":"aci:maya","text":"Message 3","timestamp":101,"out":true}}"""
            } else null
        }
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        store.updateComposer("Message 3")
        assertTrue(store.sendMessage())
        assertEquals(listOf("1", "2", "3"), shown())
        assertEquals(listOf(1L, 3L), fixture.calls.map { it.second })

        fixture.history = historyOf(Triple(1, 90, false), Triple(2, 100, false), Triple(4, 100, false), Triple(3, 101, true))
        fixture.rows = listedRow("aci:maya", unread = 1)
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertEquals(listOf("1", "2", "4", "3"), shown())
        assertEquals(listOf(1L, 3L, 3L), fixture.calls.map { it.second })

        val firstRead = CompletableDeferred<Unit>()
        val send = fixture.serve
        var reads = 0
        fixture.serve = { frame ->
            if ("/history?" in frame.path && reads++ == 0) firstRead.await()
            send(frame)
        }
        store.closeChat()
        val opening = async(start = CoroutineStart.UNDISPATCHED) { store.openChat("aci:maya") }
        store.updateComposer("Message 3")
        assertTrue(store.sendMessage())
        firstRead.complete(Unit)
        opening.await()
        assertEquals(listOf("1", "2", "3"), shown())
    }

    // spec/app/signal/index.md, "The open chat is read again when its row in the list names a newer message than the chat shows"
    @Test
    fun aChatOutsideTheChosenFilterKeepsReceivingMessagesAndShowsConfirmedChanges() = runTest {
        val fixture = ListedSignal(listedRow("aci:maya", unread = 0) + "," + listedRow("aci:request", request = "PendingRequest"))
        val store = fixture.store
        fixture.history = historyOf(Triple(1, 90, false))
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        fixture.rows = ""
        fixture.history = historyOf(Triple(1, 90, false), Triple(2, 100, false))
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertEquals(listOf("1", "2"), store.uiState.value.messages.map { it.id })
        assertEquals(listOf(1L, 2L), fixture.calls.map { it.second })

        val changes = mutableListOf<String>()
        fixture.serve = { frame ->
            if (frame.path.startsWith("/api/signal/account/chats/") || frame.path.startsWith("/api/signal/account/groups/")) {
                changes += frame.path.removePrefix("/api/signal/account/") + frame.bodyJson
                """{"outcome":"delivered"}"""
            } else null
        }
        fun open() = requireNotNull(store.uiState.value.activeChat)
        assertTrue(store.toggleArchiveChat(open()))
        assertTrue(open().archived)
        assertTrue(store.toggleArchiveChat(open()))
        assertFalse(open().archived)
        store.closeChat()
        store.openChat("aci:request")
        assertFalse(open().canWrite)
        assertTrue(store.respondToRequest("aci:request", "accept"))
        assertTrue(open().canWrite)
        store.closeChat()
        assertTrue(store.togglePinChat(SignalChat("+14155550142", "direct", "Mina")))
        assertTrue(store.leaveGroup("group:ref_x"))
        assertEquals(
            listOf(
                """chats/aci:maya/archive{"archived":true}""",
                """chats/aci:maya/archive{"archived":false}""",
                """chats/aci:request/request{"decision":"accept"}""",
                """chats/+14155550142/pin{"pinned":true}""",
                "groups/group:ref_x/leave{}",
            ),
            changes,
        )
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    fun startingAChatByNumberOpensTheConversationSignalAlreadyHas() = runTest {
        fun person(id: String, phone: String) = """{"chat":"$id","title":"$id","phone":"$phone"}"""
        val fixture = ListedSignal(person("aci:maya", "+14155550142"))
        val store = fixture.store
        val created = mutableListOf<String?>()
        fixture.serve = { frame ->
            when {
                frame.path.endsWith("/chats/new") -> {
                    created += JsonParser.parseObjectOrNull(frame.bodyJson)?.stringOrNull("recipient")
                    """{"chat":"${created.last()}","title":"New"}"""
                }
                frame.path.endsWith("/send") ->
                    """{"outcome":"delivered","message":{"id":3,"chat":"aci:ines","text":"Hello","timestamp":101,"out":true}}"""
                "/chats?" !in frame.path -> null
                "filter=archived" in frame.path -> """{"chats":[${person("aci:omar", "+12125550142")}]}"""
                "filter=" in frame.path -> """{"chats":[]}"""
                "cursor=" in frame.path -> """{"chats":[${person("aci:lena", "+13125550142")}]}"""
                else -> """{"chats":[${fixture.rows}],"cursor":"${if (created.isEmpty()) "" else "p:50"}"}"""
            }
        }
        store.refreshStatusAndData()
        assertTrue(store.createNewChat("+1 (415) 555-0142"))
        assertEquals("aci:maya", store.uiState.value.activeChatId)
        store.closeChat()
        assertTrue(store.createNewChat("+12125550142"))
        assertEquals("aci:omar", store.uiState.value.activeChatId)
        assertTrue(created.isEmpty())
        store.closeChat()
        assertTrue(store.createNewChat("+13125550142"))
        assertEquals("aci:lena", store.uiState.value.activeChatId)
        store.closeChat()
        assertTrue(store.createNewChat("+1 718 555 0142"))
        assertEquals("+17185550142", store.uiState.value.activeChatId)
        assertEquals(listOf<String?>("+13125550142", "+17185550142"), created)
        store.updateComposer("Hello")
        assertTrue(store.sendMessage())
        assertEquals("aci:ines" to "", store.uiState.value.run { activeChatId to composerText })
    }

    @Test
    fun groupSenderUsesOnlyTheCurrentNativeDirectNameAndKeepsTheOriginalAuthor() = runTest {
        val id = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb"
        val group = """{"chat":"group:fixture","title":"Book club","kind":"GroupV2"}"""
        val peer = """{"chat":"aci:$id","title":"Mina","kind":"DirectChat","nativeUniqueDirectName":true}"""
        val fixture = ListedSignal("$group,$peer")
        fixture.history = """{"chat":"group:fixture","messages":[
            {"id":7,"text":"Hello","senderId":"$id","senderName":"ACI:$id","timestamp":7}
        ]}"""
        val store = fixture.store
        store.refreshStatusAndData()
        store.openChat("group:fixture")
        val shown = store.uiState.value
        val message = shown.messages.single()
        assertEquals("Mina", shown.groupSenderLabel(message))
        assertEquals("ACI:$id", message.senderName)
        assertEquals(id, message.senderId)
        assertEquals("Signal contact", shown.groupSenderLabel(message.copy(senderId = "pni:$id")))
        assertEquals("Signal contact", shown.groupSenderLabel(message.copy(senderId = "bbbbbbbb-1111-4222-8333-bbbbbbbbbbbb")))
        assertEquals("Ada", shown.groupSenderLabel(message.copy(senderName = "Ada")))
        assertEquals("+14155550101", shown.groupSenderLabel(message.copy(senderName = "+14155550101")))
        assertEquals("Signal contact", shown.copy(listCurrent = false).groupSenderLabel(message))
        val direct = shown.chats.single { !it.isGroup }
        val plain = shown.copy(chats = shown.chats.map { it.copy(nativeUniqueDirectName = false) })
        assertEquals("Signal contact", plain.groupSenderLabel(message))
        val conflict = shown.copy(chats = shown.chats + direct.copy(id = id))
        assertEquals("Signal contact", conflict.groupSenderLabel(message))
        fixture.rows = group
        store.refreshChats()
        assertTrue(store.uiState.value.chatsById.containsKey("aci:$id"))
        assertEquals("Signal contact", store.uiState.value.groupSenderLabel(message))
        fixture.rows = "$group,$peer"
        store.refreshChats()
        assertEquals("Mina", store.uiState.value.groupSenderLabel(message))
        fixture.revision++
        store.refreshStatusAndData()
        assertEquals("Signal contact", store.uiState.value.groupSenderLabel(message))
    }

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    @Test
    fun listedReadsUseOnlyMatchingPositivePreviewIdsInTheDisplayedSearchAndKeepLaterArrivals() = runTest {
        val fixture = ListedSignal(
            listOf(
                listedRow("shown", unread = 2),
                listedRow("shown-missing", preview = ""),
                listedRow("shown-different", preview = "other"),
                listedRow("shown-invalid", message = "8.5"),
                listedRow("shown-empty", message = "0"),
                listedRow("shown-request", request = "PendingRequest"),
                listedRow("shown-blocked", blocked = true),
                listedRow("shown-read", unread = 0),
                listedRow("hidden"),
            ).joinToString(","),
        )
        val store = fixture.store
        fixture.receipt = { chat, _ -> """{"chat":"$chat","unread":1,"readUpTo":100}""" }
        store.refreshStatusAndData()
        store.updateSearchQuery("shown")
        val menu = fixture.menu()
        assertTrue(menu.canMarkListed)
        assertFalse(menu.canOfferScreen())
        assertFalse(store.markListedRead(menu))
        assertEquals(listOf("shown" to 8L), fixture.calls)
        val result = store.uiState.value
        assertEquals(1, result.chatsById.getValue("shown").unreadCount)
        assertEquals(1, result.chatsById.getValue("hidden").unreadCount)
        assertEquals(SIGNAL_LISTED_FAILED, result.errorBanner)
        assertNull(result.overlay)
        assertNull(result.markingListed)
    }

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    @Test
    fun onlyConfirmedListedReadsLeaveTheUnreadFilterAndFailedRefreshesCannotReuseIt() = runTest {
        val fixture = ListedSignal(listedRow("chat"))
        val store = fixture.store
        store.refreshStatusAndData()
        val stale = fixture.menu()
        store.setFilter(SignalChatFilter.UNREAD)
        assertFalse(store.markListedRead(stale))
        assertTrue(fixture.calls.isEmpty())
        fixture.receipt = { _, _ -> """{"chat":"chat","unread":0,"readUpTo":9}""" }
        assertFalse(store.markListedRead(fixture.menu()))
        assertEquals(1, store.uiState.value.chats.single().unreadCount)
        fixture.receipt = { _, _ -> """{"chat":"chat","unread":0,"readUpTo":8}""" }
        assertTrue(store.markListedRead(fixture.menu()))
        assertTrue(store.uiState.value.chats.isEmpty())
        assertEquals(0, store.uiState.value.chatsById.getValue("chat").unreadCount)
        assertEquals(SIGNAL_LISTED_DONE, store.uiState.value.statusMessage)
        assertTrue(store.setFilter(SignalChatFilter.ALL))
        fixture.rows = "null"
        assertFalse(store.setFilter(SignalChatFilter.GROUPS))
        store.dismissBanner()
        assertFalse(store.markListedRead(fixture.menu()))
        assertEquals(2, fixture.calls.size)
    }

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    @Test
    fun changingIdentityPageOrForegroundRetiresPendingAndQueuedMarks() = runTest {
        for (change in listOf("account", "pause", "filter", "preview")) {
            val fixture = ListedSignal(listedRow("first") + "," + listedRow("next"))
            val store = fixture.store
            val release = CompletableDeferred<Unit>()
            fixture.receipt = { chat, id ->
                release.await()
                """{"chat":"$chat","unread":0,"readUpTo":$id}"""
            }
            store.refreshStatusAndData()
            val origin = fixture.menu()
            val pending = async(start = CoroutineStart.UNDISPATCHED) { store.markListedRead(origin) }
            assertEquals(1, fixture.calls.size)
            assertFalse(store.uiState.value.canOfferScreen())
            assertFalse(store.markListedRead(origin))
            when (change) {
                "account" -> fixture.revision++
                "pause" -> {
                    store.setResumed(false)
                    store.setResumed(true)
                }
                "filter" -> {
                    store.setFilter(SignalChatFilter.UNREAD)
                    store.setFilter(SignalChatFilter.ALL)
                }
                "preview" -> fixture.rows = listedRow("first", message = "9") + "," + listedRow("next")
            }
            store.refreshStatusAndData()
            release.complete(Unit)
            assertFalse(pending.await())
            assertEquals(1, fixture.calls.size)
            assertEquals(1, store.uiState.value.chatsById.getValue("first").unreadCount)
            assertNull(store.uiState.value.markingListed)
            assertNull(store.uiState.value.statusMessage)
            if (change != "preview") assertNull(store.uiState.value.errorBanner)
        }
    }

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    @Test
    fun historyUsesTheNewestDisplayedMessageAndRefusesAnOlderReceipt() = runTest {
        val fixture = ListedSignal(listedRow("aci:maya"))
        fixture.history = """{"chat":"aci:maya","messages":[
            {"id":102,"timestamp":200,"text":"Newer"},
            {"id":900,"timestamp":100,"text":"Older"}
        ]}"""
        fixture.receipt = { chat, _ -> """{"chat":"$chat","unread":0,"readUpTo":900}""" }
        fixture.store.refreshStatusAndData()
        fixture.store.openChat("aci:maya")
        assertEquals(listOf("aci:maya" to 102L), fixture.calls)
        assertEquals(1, fixture.store.uiState.value.activeChat?.unreadCount)
    }

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    @Test
    fun aListedReadTimeoutStopsTheQueueAndOpeningARequestNeverAcknowledgesIt() = runTest {
        val fixture = ListedSignal(listedRow("first") + "," + listedRow("next") + "," + listedRow("aci:maya", request = "PendingRequest"))
        val store = fixture.store
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        assertEquals("aci:maya", store.uiState.value.loadedHistoryChatId)
        assertTrue(fixture.calls.isEmpty())
        store.closeChat()
        fixture.receipt = { _, _ -> kotlinx.coroutines.awaitCancellation() }
        assertFalse(store.markListedRead(fixture.menu()))
        assertEquals(1, fixture.calls.size)
        assertNull(store.uiState.value.markingListed)
        assertEquals(SIGNAL_LISTED_FAILED, store.uiState.value.errorBanner)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun phoneSyncCooldownIsTemporaryAndNeverRetriesOrHidesAnEmptyListOrRealError() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        var requests = 0
        var status = 429
        var code = "RATE_LIMITED"
        var revision = 1
        fake.intercept = { frame ->
            when (frame.path.substringBefore('?')) {
                "/api/signal/account/status" -> BrokerResponseFrame(
                    frame.callId, 200,
                    """{"auth":{"stage":"Authenticated","deviceId":2,"credentialRev":$revision},"profile":{"aci":"aci:test"}}""",
                )
                "/api/signal/account/chats" -> BrokerResponseFrame(frame.callId, 200, """{"chats":[]}""")
                "/api/signal/account/sync" -> {
                    requests++
                    BrokerResponseFrame(frame.callId, status, """{"ok":false,"requested":false,"code":"$code","error":"Please wait."}""")
                }
                else -> null
            }
        }
        val client = BinderResidentAgentClient(fake, "signal-cooldown")
        client.connect()
        val store = SignalStore(SignalApiClient(client), linkedDeviceOnly = true)
        store.refreshStatusAndData()
        fun sync() = async(start = CoroutineStart.UNDISPATCHED) { store.syncFromPhone() }
        val started = testScheduler.currentTime
        val busy = sync()
        assertTrue(store.uiState.value.syncCoolingDown)
        assertFalse(store.uiState.value.canRequestSync)
        assertFalse(store.uiState.value.syncingFromPhone)
        assertFalse(store.syncFromPhone())
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertTrue(store.uiState.value.chats.isEmpty())
        assertNull(store.uiState.value.errorBanner)
        assertFalse(store.uiState.value.statusMessage.isNullOrBlank())
        assertFalse(busy.await())
        assertEquals(3_000L, testScheduler.currentTime - started)
        assertTrue(store.uiState.value.canRequestSync)
        assertNull(store.uiState.value.statusMessage)
        assertEquals(1, requests)

        for ((http, reason) in listOf(429 to "OTHER", 503 to "RATE_LIMITED", 502 to "UNCONFIRMED")) {
            status = http
            code = reason
            assertFalse(store.syncFromPhone())
            assertEquals("Please wait.", store.uiState.value.errorBanner)
            assertFalse(store.uiState.value.syncCoolingDown)
        }
        status = 429
        code = "RATE_LIMITED"
        val retired = sync()
        assertEquals("Please wait.", store.uiState.value.errorBanner)
        revision++
        store.refreshStatusAndData()
        assertNull(store.uiState.value.statusMessage)
        assertTrue(store.uiState.value.canRequestSync)
        kotlinx.coroutines.delay(1_000L)
        val current = sync()
        assertFalse(retired.await())
        assertTrue(store.uiState.value.syncCoolingDown)
        assertFalse(current.await())
        assertEquals(6, requests)

        val remote = SignalStore(SignalApiClient(client))
        remote.refreshStatusAndData()
        assertFalse(remote.syncFromPhone())
        assertEquals("Please wait.", remote.uiState.value.errorBanner)
        assertNull(remote.uiState.value.statusMessage)
    }

    @Test
    fun phoneSyncRequiresForegroundAndConfirmationAndDropsRetiredReceipts() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        var revision = 1
        var requested = 0
        val gate = CompletableDeferred<Unit>()
        var receipt = """{"ok":true,"requested":true}"""
        fake.intercept = { frame ->
            val json = when (frame.path) {
                "/api/signal/account/status" ->
                    """{"auth":{"stage":"Authenticated","deviceId":2,"credentialRev":$revision},"profile":{"aci":"aci:test"}}"""
                "/api/signal/account/sync" -> {
                    requested++
                    gate.await()
                    receipt
                }
                else -> null
            }
            json?.let { BrokerResponseFrame(frame.callId, 200, it) }
        }
        val client = BinderResidentAgentClient(fake, "signal-sync-account-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.setOverlay(SignalOverlay.LIST_OPTIONS)
        assertTrue(SignalContextBuilder.fromState(store.uiState.value).sensitive)
        assertFalse(store.syncFromPhone())
        store.setOverlay(null)
        val previous = async(start = CoroutineStart.UNDISPATCHED) { store.syncFromPhone() }
        assertTrue(store.uiState.value.syncingFromPhone)
        assertTrue(SignalContextBuilder.fromState(store.uiState.value).sensitive)
        assertFalse(store.syncFromPhone())
        assertEquals(1, requested)
        revision++
        store.refreshStatusAndData()
        gate.complete(Unit)
        assertFalse(previous.await())
        assertNull(store.uiState.value.statusMessage)
        assertNull(store.uiState.value.errorBanner)
        assertFalse(store.uiState.value.syncingFromPhone)
        store.setResumed(false)
        assertFalse(store.syncFromPhone())
        store.setResumed(true)
        assertFalse(store.syncFromPhone())
        assertEquals(1, requested)
        store.refreshStatusAndData()
        receipt = """{"ok":true,"requested":false,"reason":"primary_device"}"""
        assertTrue(store.syncFromPhone())
        assertEquals("Phone sync is unavailable. Refreshed chats on this device.", store.uiState.value.statusMessage)
        for (body in listOf(
            "{}", """{"ok":false}""", """{"ok":"true","requested":true}""", """{"ok":true}""",
            """{"ok":true,"requested":false}""", """{"ok":true,"requested":"true"}""",
        )) {
            receipt = body
            assertFalse(store.syncFromPhone())
            assertNotNull(store.uiState.value.errorBanner)
            assertNull(store.uiState.value.statusMessage)
            assertFalse(store.uiState.value.syncingFromPhone)
        }
    }

    @Test
    fun credentialRotationInvalidatesDelayedConversationCreationSettingsAndExports() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        var revision = 1
        var creations = 0
        val gate = CompletableDeferred<Unit>()
        fake.intercept = { frame ->
            val json = when (frame.path) {
                "/api/signal/account/status" ->
                    """{"auth":{"stage":"Authenticated","deviceId":2,"credentialRev":$revision},"profile":{"aci":"aci:test"}}"""
                "/api/signal/account/chats/new" -> {
                    creations++
                    gate.await()
                    """{"chat":"aci:first","title":"Earlier owner"}"""
                }
                "/api/signal/account/devices" -> {
                    gate.await()
                    """{"devices":[{"deviceId":2,"name":"Earlier device","lastSeenAt":10}]}"""
                }
                else -> null
            }
            json?.let { BrokerResponseFrame(frame.callId, 200, it) }
        }
        val client = BinderResidentAgentClient(fake, "ownership-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        val create = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.createNewChat("private") }
        assertFalse(store.createNewChat("second"))
        assertEquals(1, creations)
        val settings = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.setSettingsOpen(true) }
        assertTrue(store.uiState.value.settingsOpen)
        store.stagePendingExport(SignalAttachment("private", "text/plain"), byteArrayOf(1))
        revision++
        store.refreshStatusAndData()
        gate.complete(Unit)
        settings.await()
        assertFalse(create.await())
        assertFalse(store.uiState.value.settingsOpen)
        assertTrue(store.uiState.value.linkedDevices.isEmpty())
        assertNull(store.uiState.value.activeChatId)
        assertNull(store.consumePendingExport())
        assertFalse(store.uiState.value.chatsById.containsKey("aci:first"))
    }

    @Test
    fun registrationAndMigrationUseCanonicalFieldsAndNeverConfirmAnUnseenCode() = runTest {
        val fake = FakeSignalProbe()
        var code = ""
        var ticket = 7L
        var pending = true
        var confirmed = 0
        var resend = 0
        fake.intercept = { frame ->
            val json = when (frame.path) {
                "/api/signal/account/register/start" -> """{"auth":{"stage":"RegisterVerify"}}"""
                "/api/signal/account/register/resend" -> {
                    resend++
                    """{"auth":{"stage":"RegisterVerify"}}"""
                }
                "/api/signal/account/onboarding/cancel" -> """{"auth":{"stage":"SignedOut"}}"""
                "/api/signal/account/status", "/api/signal/account/migrate/start" ->
                    """{"auth":{"stage":"MigrateDeviceTransfer","ticket":$ticket,"sasPending":$pending},"sasCode":"$code"}"""
                "/api/signal/account/migrate/verify" -> {
                    confirmed++
                    """{"auth":{"stage":"Authenticated","deviceId":1}}"""
                }
                else -> null
            }
            json?.let { BrokerResponseFrame(frame.callId, 200, it) }
        }
        val client = BinderResidentAgentClient(fake, "transfer-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.updateRegisterPhone("+14155550123")
        assertTrue(store.startRegistration("Sms"))
        assertTrue(store.startRegistration("Voice"))
        assertEquals(1, resend)
        store.updateRegisterCode("123456")
        store.cancelOnboarding()
        assertEquals("", store.uiState.value.registerPhoneInput)
        assertEquals("", store.uiState.value.registerCodeInput)
        for (candidate in listOf("", "1234", "48ab10", "123 45 6", "1234567")) {
            code = candidate
            assertTrue(store.startMigration("DirectDeviceTransfer"))
            assertNull(store.uiState.value.status?.transferSasCode)
            assertFalse(store.confirmTransferSas(true))
        }
        code = "482 910"
        assertTrue(store.startMigration("DirectDeviceTransfer"))
        assertEquals("482910", store.uiState.value.status?.transferSasCode)
        assertFalse(store.confirmTransferSas(true, "777777"))
        ticket++
        assertFalse(store.confirmTransferSas(true, "482910"))
        ticket--
        pending = false
        assertFalse(store.confirmTransferSas(true, "482910"))
        pending = true
        code = "482911"
        assertFalse(store.confirmTransferSas(true, "482910"))
        code = "482910"
        assertEquals(0, confirmed)
        assertTrue(store.confirmTransferSas(true, code))
        assertEquals(1, confirmed)
        assertTrue(store.uiState.value.isLinked)
        assertFalse(store.startDeviceLinking())
    }

    @Test
    fun pollingRetriesUnavailableAccountsAndReloadsHistoryOnlyWhenMessagesAdvance() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(fake, "poll-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        fake.intercept = { frame -> BrokerResponseFrame(frame.callId, 404, "{}") }
        store.refreshStatusAndData()
        assertTrue(store.uiState.value.notOffered)
        assertEquals(5_000L, store.uiState.value.pollIntervalMs)
        fake.intercept = { null }
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertTrue(store.uiState.value.isLinked)
        store.openChat("aci:maya")
        fun historyCalls() = fake.recordedTimeouts.count { it.first.endsWith("/history") }
        assertEquals(1, historyCalls())
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertEquals(1, historyCalls())
        fake.intercept = { frame ->
            when {
                frame.path.substringBefore('?').endsWith("/chats") -> BrokerResponseFrame(
                    frame.callId, 200, """{"chats":[{"id":"aci:maya","title":"Maya","lastMessageAt":1764750001000}]}""",
                )
                frame.path.endsWith("/request") -> BrokerResponseFrame(frame.callId, 200, """{"outcome":"unknown"}""")
                else -> null
            }
        }
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertEquals(2, historyCalls())
        assertFalse(store.respondToRequest("aci:maya", "delete"))
        assertEquals("aci:maya", store.uiState.value.activeChatId)
    }

    @Test
    fun editingSuggestionsCopiesOnlyTheDisplayedSendIntoAnEmptyDraft() = runTest {
        val fake = FakeSignalProbe().apply {
            state = "connected"
            proposalPending = true
        }
        val client = BinderResidentAgentClient(fake, "proposal-edit-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        val old = requireNotNull(store.uiState.value.pendingProposal)
        fake.proposalRevision++
        store.refreshProposal()
        assertFalse(store.editProposal(old))
        val shown = requireNotNull(store.uiState.value.pendingProposal)
        assertFalse(shown.copy(opKind = "ReplyText").canEditDraft)
        assertFalse(shown.copy(opKind = "DeleteMsg").canEditDraft)
        assertEquals("Approve", shown.copy(opKind = "DeleteMsg").approveLabel)
        assertEquals("Approve & Send", shown.approveLabel)
        assertTrue(store.editProposal(shown))
        assertEquals("On my way now", store.uiState.value.composerText)
        assertEquals("aci:maya", store.uiState.value.activeChatId)
        assertTrue(shown === store.uiState.value.pendingProposal)
        store.updateComposer("Edited")
        assertFalse(store.editProposal(shown))
        assertEquals("Edited", store.uiState.value.composerText)
        assertEquals(0, fake.approvalCount)
        assertTrue(fake.sentMessages.isEmpty())
    }

    @Test
    fun reopeningSameConversationDuringSuggestionLoadInvalidatesTheEdit() = runTest {
        val fake = FakeSignalProbe().apply {
            state = "connected"
            proposalPending = true
        }
        val client = BinderResidentAgentClient(fake, "proposal-visit-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        val gate = CompletableDeferred<Unit>()
        fake.historyGate = gate
        val edit = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            store.editProposal(store.uiState.value.pendingProposal)
        }
        assertEquals("aci:maya", store.uiState.value.activeChatId)
        fake.historyGate = null
        store.closeChat()
        store.openChat("aci:maya")
        gate.complete(Unit)
        assertFalse(edit.await())
        assertEquals("", store.uiState.value.composerText)
    }

    @Test
    fun noticeRoutesRequireListedChatsAndPreserveCurrentDrafts() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(fake, "notice-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        suspend fun route(uri: String) = SignalAgentOpenHandler.apply(
            store,
            VerifiedAgentOpen(
                uri = uri,
                claimId = "signal",
                ticket = 1,
                nonce = "notice",
                payload = null,
                replySink = AgentOpenReplySink { _, _, _, _ -> },
            ),
        )
        assertTrue(route("alpha://signal/chats/aci:maya"))
        store.updateComposer("Unsent")
        assertTrue(route("alpha://signal/chats/aci:maya"))
        assertEquals("Unsent", store.uiState.value.composerText)
        assertFalse(route("alpha://signal/chats/aci:other"))
        store.updateComposer("")
        assertFalse(route("alpha://signal/chat/aci:other?draft=Private"))
        assertTrue(route("alpha://signal/chats/aci:other"))
        assertNull(store.uiState.value.activeChatId)
        assertEquals(1, fake.recordedTimeouts.count { it.first.endsWith("/history") })
    }

    @Test
    fun repeatedSearchTextNeverAcceptsAResponseFromBeforeClearingTheQuery() = runTest {
        val fake = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(fake, "search-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        val gate = CompletableDeferred<Unit>()
        fake.intercept = { frame ->
            gate.await()
            BrokerResponseFrame(frame.callId, 200, """{"results":[{"chatId":"aci:maya","messageId":"old","text":"Earlier"}]}""")
        }
        store.updateSearchQuery("studio")
        val first = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.runSearch() }
        store.updateSearchQuery("")
        store.updateSearchQuery("studio")
        fake.intercept = { null }
        store.runSearch()
        gate.complete(Unit)
        first.await()
        store.runSearch()
        assertEquals("m2", store.uiState.value.searchResults.single().messageId)
        assertEquals(1, fake.searchCalls.size)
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
        assertNull(SignalScreenFrameCache(SignalScreenMounts {}).rendered(store.uiState.value, setOf(SIGNAL_MESSAGE_FIELD_LABEL)))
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
    fun linkStartFallbackWorksWhenSignInQrReturns404() = runTest {
        val probe = FakeSignalProbe().apply { useFallbackLinkStartRoute = true }
        val client = BinderResidentAgentClient(probe, "signal-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        assertTrue(store.startDeviceLinking())
        assertTrue(probe.fallbackRouteHit)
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
        val first = store.uiState.value
        assertTrue(sessions.ownsScreen(store, first))
        store.updateComposer("First draft")
        assertFalse(sessions.ownsScreen(store, first))
        fake.sendGate = CompletableDeferred()
        sessions.submit(store) { sendMessage() }
        testScheduler.runCurrent()
        assertTrue(store.uiState.value.sendingMessage)
        store.updateComposer("Next draft")
        sessions.setResumed(false)
        assertFalse(sessions.ownsScreen(store, store.uiState.value))
        sessions.setResumed(true)
        fake.sendGate!!.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(original === sessions.binding.value)
        assertEquals(listOf("aci:maya:First draft"), fake.sentMessages)
        assertEquals("Next draft", store.uiState.value.composerText)
        assertFalse(store.uiState.value.sendingMessage)

        sessions.pendingImportVisit = store.chatVisit
        identity.value = null
        assertFalse(sessions.ownsScreen(store, store.uiState.value))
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
        assertTrue(store.decideProposal(store.uiState.value.pendingProposal, approve = true))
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

        assertTrue(SignalIntentParser.isPairingLink("android.intent.action.VIEW", "SGNL://LinkDevice?uuid=abc&pub_key=xyz"))
        assertFalse(SignalIntentParser.isPairingLink("android.intent.action.VIEW", "sgnl://chat?text=linkdevice"))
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
        assertNull(store.uiState.value.editingMessage)
        assertEquals("Hi Maya", store.uiState.value.composerText)
        store.updateComposer("")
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
        assertFalse(offer().targets.any { it.label == SIGNAL_BACK_LABEL })
        store.updateComposer("")
        val back = offer().targets.single { it.label == SIGNAL_BACK_LABEL }
        assertEquals(true, actions.perform(assistant, frame(), back.id, ScreenInput.Press))
        assertNull(store.uiState.value.activeChatId)
        assertTrue(probe.sentMessages.isEmpty())

        val replies = mutableListOf<Pair<Boolean, String?>>()
        probe.intercept = { frame ->
            if (frame.path.startsWith("/api/signal/account/history?chat=grp%3Aalpha")) {
                BrokerResponseFrame(frame.callId, 200, """{"chatId":"grp:alpha","messages":[]}""")
            } else null
        }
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
        val list = store.uiState.value
        assertTrue(SignalContextBuilder.fromState(list).sensitive)
        assertNull(SignalScreenFrameCache(SignalScreenMounts {}).rendered(list, setOf(SignalChatFilter.ALL.label)))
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
    fun draftsAndScreenControlRejectPrivateHistoryRegardlessOfDirectionOrAttachmentOrder() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(probe, "signal-private")
        client.connect()
        val api = SignalApiClient(client)
        val store = SignalStore(api)
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        val state = store.uiState.value
        val chat = requireNotNull(state.activeChat)
        val visible = SignalContextBuilder.fromState(state)
        assertFalse(visible.sensitive)
        assertEquals("Signal conversation", visible.summary)
        assertEquals("/signal/chat", visible.route)
        assertNull(visible.focusedEntityId)
        assertTrue(visible.metadata.isEmpty())
        val wire = visible.toBoundedSnapshotJson()
        assertFalse(wire.contains(chat.title))
        assertFalse(wire.contains(chat.id))
        val listContext = SignalContextBuilder.fromState(state.copy(activeChatId = null))
        assertEquals("Signal chats", listContext.summary)
        assertTrue(listContext.metadata.isEmpty())
        val outbound = state.messages.first { it.isOutbound }
        val secret = "Your verification code is 482-910"
        val unrelated = List(4) { SignalAttachment("sample$it", "image/png", fileName = "sample$it.png") }
        for (privateMessage in listOf(
            outbound.copy(text = secret),
            outbound.copy(quote = SignalQuote("m0", "Sender", secret)),
            outbound.copy(attachments = listOf(SignalAttachment("private", "text/plain", caption = secret)) + unrelated),
            outbound.copy(attachments = listOf(SignalAttachment("private", "text/plain", fileName = secret)) + unrelated),
        )) {
            val transcript = listOf(privateMessage) + List(4) { state.messages.last() }
            val changed = state.copy(messages = transcript)
            assertTrue(SignalContextBuilder.fromState(changed).sensitive)
            assertFalse(changed.canRequestAiDraft)
            assertTrue(api.requestReplyDraft(chat, transcript) is ReplyDraftResult.Failed)
        }
        assertTrue(api.requestReplyDraft(chat, listOf(outbound.copy(chatId = "other"))) is ReplyDraftResult.Failed)
        assertTrue(api.requestReplyDraft(chat.copy(title = secret), state.messages) is ReplyDraftResult.Failed)
        val hit = SignalSearchResult(chat.id, chat.title, "m3", "sender", "Name", secret, 1L)
        assertTrue(state.copy(inChatSearchOpen = true, inChatSearchResults = listOf(hit)).containsCredentials)
        assertTrue(state.copy(activeChatId = null, searchQuery = "match", searchResults = listOf(hit)).containsCredentials)
        assertFalse(state.containsCredentials)

        val assistant = Any()
        val frameCache = SignalScreenFrameCache(SignalScreenMounts {})
        val frame = requireNotNull(frameCache.rendered(state, setOf(SIGNAL_MESSAGE_FIELD_LABEL)))
        val actions = ScreenActions<Any, SignalScreenFrame> { store.signalScreenSurface(it, frameCache) }
        val offer = requireNotNull(actions.offer(assistant, frame))
        val fillId = offer.targets.single { it.label == SIGNAL_MESSAGE_FIELD_LABEL }.id
        store.updateComposer(secret)
        assertEquals(false, actions.perform(assistant, frame, fillId, ScreenInput.Fill("New")))
        assertEquals(secret, store.uiState.value.composerText)
        assertNull(SignalScreenFrameCache(SignalScreenMounts {}).rendered(store.uiState.value, setOf(SIGNAL_MESSAGE_FIELD_LABEL)))
        assertFalse(store.generateAiDraftReply())
        assertTrue(probe.recordedTimeouts.none { it.first.endsWith("/reply-draft") })
    }

    @Test
    fun freshVerificationMessagesInvalidatePendingSuggestionsAndPreventAnotherDraft() = runTest {
        val probe = FakeSignalProbe().apply { state = "connected" }
        val client = BinderResidentAgentClient(probe, "signal-draft-refresh")
        client.connect()
        val store = SignalStore(SignalApiClient(client))
        store.refreshStatusAndData()
        store.openChat("aci:maya")
        val gate = CompletableDeferred<Unit>()
        var requested = 0
        probe.intercept = { frame ->
            when (frame.path.substringBefore('?')) {
                "/api/messages/reply-draft" -> {
                    requested++
                    gate.await()
                    BrokerResponseFrame(frame.callId, 200, """{"draft":"Old suggestion"}""")
                }
                "/api/signal/account/history" -> BrokerResponseFrame(
                    frame.callId, 200,
                    """{"chat":"aci:maya","messages":[{"id":4,"chat":"aci:maya","text":"Your login code is 482 910","timestamp":1764750000001}]}""",
                )
                else -> null
            }
        }
        val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.generateAiDraftReply() }
        assertEquals(1, requested)
        store.refreshStatusAndData()
        gate.complete(Unit)
        assertFalse(pending.await())
        assertFalse(store.uiState.value.draftingReply)
        assertEquals("", store.uiState.value.composerText)
        assertTrue(SignalContextBuilder.fromState(store.uiState.value).sensitive)
        assertFalse(store.generateAiDraftReply())
        assertEquals(1, requested)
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
    fun startQrLinkUsesExtendedTimeoutForPrimaryAndFallbackRoutes() = runTest {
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

        val fallbackProbe = FakeSignalProbe().apply { useFallbackLinkStartRoute = true }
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
    fun filePickerPreservesSupportedAudioWithoutRelabelingMp4OrWebmAsAac() {
        val generic = "application/octet-stream"
        assertEquals("audio/ogg", signalUploadMime("audio/ogg; codecs=opus", null, generic))
        assertEquals("audio/ogg", signalUploadMime(generic, "clip.OPUS", generic))
        assertEquals("audio/aac", signalUploadMime(null, "clip.aac", generic))
        assertNull(signalUploadMime("audio/mp4", "clip.aac", generic))
        assertNull(signalUploadMime("audio/webm", "clip.ogg", generic))
        assertNull(signalUploadMime(generic, "clip.m4a", generic))
        assertNull(signalUploadMime(null, "clip.m4a", "image/jpeg"))
        assertEquals("image/jpeg", signalUploadMime(null, null, "image/jpeg"))
    }

    @Test
    fun voiceMetadataRoundTripsHistoryUploadReceiptAndAttachmentDownload() = runTest {
        val metadata = """{"id":"voice1","mime":"audio/ogg","voiceNote":true}"""
        val received = SignalApiClient.parseMessage(
            JsonParser.parseObjectOrNull("""{"id":32,"chat":"aci:maya","attachments":[$metadata]}""")!!,
        )!!
        assertEquals("[Voice message]", received.previewLabel)
        val note = received.attachments.single()
        assertTrue(note.isVoiceMessage)
        assertEquals("voice-note.ogg", note.displayName)
        assertFalse(note.copy(voiceNote = false).isVoiceMessage)
        assertFalse(note.copy(contentType = "image/jpeg").isVoiceMessage)

        val markers = mutableListOf<Boolean?>()
        val fake = FakeSignalProbe()
        fake.intercept = { frame ->
            val json = when (frame.path) {
                "/api/signal/account/attachments" -> {
                    markers.add(JsonParser.parseObjectOrNull(frame.bodyJson)?.boolOrNull("voiceNote"))
                    metadata
                }
                "/api/signal/account/send" ->
                    """{"outcome":"delivered","message":{"id":33,"chat":"aci:maya","out":true,"attachments":[$metadata]}}"""
                "/api/signal/account/attachments/voice1" -> """{"attachment":$metadata,"dataBase64":"YWJj"}"""
                "/api/signal/account/attachments/voice2" ->
                    """{"id":"voice2","mime":"audio/aac","voiceNote":true,"base64":"YWJj"}"""
                else -> null
            }
            json?.let { BrokerResponseFrame(frame.callId, 200, it) }
        }
        val client = BinderResidentAgentClient(fake, "signal-voice")
        client.connect()
        val api = SignalApiClient(client)
        val pending = PendingSignalAttachment("local", "audio/ogg", "note.ogg", "abc".toByteArray(), voiceNote = true)
        val rejected = api.sendMediaMessage("aci:maya", "Caption", listOf(pending.copy(contentType = "text/plain")))
        assertTrue(rejected is SignalApiResult.Error)
        assertTrue(markers.isEmpty())
        val sent = api.sendMediaMessage("aci:maya", "Caption", listOf(pending))
        check(sent is SignalApiResult.Ok)
        assertTrue(sent.value.attachments.single().isVoiceMessage)
        api.sendMediaMessage("aci:maya", "Caption", listOf(pending.copy(voiceNote = false)))
        assertEquals(listOf(true, null), markers)
        for (id in listOf("voice1", "voice2")) {
            val loaded = api.getAttachment(id)
            check(loaded is SignalApiResult.Ok)
            assertTrue(loaded.value.attachment.isVoiceMessage)
            assertTrue("abc".toByteArray().contentEquals(loaded.value.bytes))
        }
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
        val mixed = otpAttachmentMsg.copy(attachments = emptyList(), text = "Sign-in code A1B2C3")
        assertTrue(SignalStore.isSensitiveThread("aci:maya", listOf(mixed)))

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
        val fullProbe = object : VerifiedProbe {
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
                    path == "/api/signal/account/safety-number/aci:hidden" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"chat":"aci:hidden","digits60":"$digits60","fingerprint":"$scannable","state":"${if (safetyVerified) "Verified" else "Unverified"}"}""",
                    )
                    path == "/api/signal/account/safety-number/aci:hidden/verify" -> {
                        safetyVerified = true
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"chat":"aci:hidden","digits60":"$digits60","fingerprint":"$scannable","state":"Verified"}""",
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

    @Test
    fun parseProposalAllowsEmptyChatOnlyForDeviceAndPolicyOps() {
        val linkProposal = SignalApiClient.parseProposal(
            JsonParser.parseObjectOrNull("""{"id":31,"opKind":"LinkCompanion","chat":"","title":"","targetMsg":0,"text":"sgnl://linkdevice","revision":1}""")!!,
        )
        assertNotNull(linkProposal)
        assertEquals("", linkProposal!!.chatId)
        assertEquals("Signal devices", linkProposal.chatTitle)

        val unlinkProposal = SignalApiClient.parseProposal(
            JsonParser.parseObjectOrNull("""{"id":32,"opKind":"UnlinkDevice","chat":"","title":"","targetMsg":3,"text":"unlink","revision":1}""")!!,
        )
        assertNotNull(unlinkProposal)
        assertEquals("", unlinkProposal!!.chatId)
        assertEquals("Signal devices", unlinkProposal.chatTitle)

        val policyProposal = SignalApiClient.parseProposal(
            JsonParser.parseObjectOrNull("""{"id":33,"opKind":"ChangePolicy","chat":"","title":"","targetMsg":0,"text":"","revision":1}""")!!,
        )
        assertNotNull(policyProposal)
        assertEquals("", policyProposal!!.chatId)
        assertEquals("Signal settings", policyProposal.chatTitle)

        assertNull(
            SignalApiClient.parseProposal(
                JsonParser.parseObjectOrNull("""{"id":34,"opKind":"SendText","chat":"","title":"","targetMsg":0,"text":"hello","revision":1}""")!!,
            ),
        )
        assertNull(
            SignalApiClient.parseProposal(
                JsonParser.parseObjectOrNull("""{"id":35,"opKind":"DeleteMsg","chat":"","title":"","targetMsg":10,"text":"me","revision":1}""")!!,
            ),
        )
    }
}

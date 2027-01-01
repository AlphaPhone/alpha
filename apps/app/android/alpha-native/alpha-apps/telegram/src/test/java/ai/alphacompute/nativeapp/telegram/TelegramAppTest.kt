package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.chatkit.ReplyDraftResult
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramAppTest {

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

    private class FakeTelegramProbe : VerifiedProbe {
        var chatsGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var searchGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var historyGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var resolveGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var draftGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var searchReply: String? = null
        var sendGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var replyDraftGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var stage = "SignedOut"
        var userId = 7
        var signOutGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var readReceipt = """{"chat":"user:2","unread":0,"readUpTo":20}"""
        var sendReceipt: String? = null
        var statusOverride: String? = null
        var chatsPage: String? = null
        var historyPage: String? = null
        var trouble = "Fine"
        var passwordRequired = true
        var qrUrl: String? = null
        var replyDraft: String? = "Sounds great, see you at 7!"
        val sentPayloads = mutableListOf<String>()
        val readCalls = mutableListOf<String>()
        val frontCalls = mutableListOf<String>()
        val requestTimeouts = mutableListOf<Pair<String, Long>>()
        var proposalPending = false
        var proposalGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var proposalReceipt = "Delivered"
        var proposalApproved = false
        var proposalDeclined = false
        var onHistory: () -> Unit = {}

        override val isConnected: Boolean = true

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() {}

        private fun statusBody(): String {
            statusOverride?.let { return it }
            val userPart = if (stage == "Authenticated") {
                ""","user":{"id":$userId,"firstName":"Nubs","username":"nubs"}"""
            } else {
                ""
            }
            val codePart = if (stage == "CodePending") {
                ""","code":{"delivery":"app","length":5,"phone":"+14155550199"}"""
            } else {
                ""
            }
            val hintPart = if (stage == "TwoFactorRequired") ""","passwordHint":"pet"""" else ""
            val qrPart = if (qrUrl != null) ""","qrUrl":"$qrUrl"""" else ""
            return """{"configured":true,"auth":{"stage":"$stage","work":"Idle","trouble":"$trouble"}$userPart$codePart$hintPart$qrPart}"""
        }

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            val path = frame.path.substringBefore('?')
            if (path.endsWith("/chats")) chatsGate?.await()
            if (path.endsWith("/search")) searchGate?.await()
            if (path.endsWith("/resolve")) resolveGate?.await()
            if (path.endsWith("/reply-draft")) draftGate?.await()
            if (path.endsWith("/history")) historyGate?.await()
            if (path.endsWith("/search")) searchReply?.let { return BrokerResponseFrame(frame.callId, 200, it) }
            if (path == "/api/messages/reply-draft") replyDraftGate?.await()
            requestTimeouts.add(path to timeoutMs)
            val body = JsonParser.parseObjectOrNull(frame.bodyJson)
            return when (path) {
                "/api/telegram/account/status" -> BrokerResponseFrame(frame.callId, 200, statusBody())
                "/api/telegram/account/sign-in/phone" -> {
                    stage = "CodePending"
                    trouble = "Fine"
                    BrokerResponseFrame(frame.callId, 200, statusBody())
                }
                "/api/telegram/account/sign-in/code" -> {
                    val code = body?.stringOrNull("code")
                    if (code != "12345") {
                        trouble = "WrongCode"
                    } else {
                        trouble = "Fine"
                        stage = if (passwordRequired) "TwoFactorRequired" else "Authenticated"
                    }
                    BrokerResponseFrame(frame.callId, 200, statusBody())
                }
                "/api/telegram/account/sign-in/resend" -> BrokerResponseFrame(frame.callId, 200, statusBody())
                "/api/telegram/account/sign-in/password" -> {
                    if (body?.stringOrNull("password") == "hunter2") {
                        trouble = "Fine"
                        stage = "Authenticated"
                    } else {
                        trouble = "WrongPassword"
                    }
                    BrokerResponseFrame(frame.callId, 200, statusBody())
                }
                "/api/telegram/account/sign-in/qr" -> {
                    stage = "QrPending"
                    qrUrl = "tg://login?token=AQIDBAUGBwg"
                    BrokerResponseFrame(frame.callId, 200, statusBody())
                }
                "/api/telegram/account/sign-in/back" -> {
                    stage = "PhoneEntry"
                    qrUrl = null
                    BrokerResponseFrame(frame.callId, 200, statusBody())
                }
                "/api/telegram/account/sign-out" -> {
                    stage = "SignedOut"
                    qrUrl = null
                    val response = statusBody()
                    signOutGate?.await()
                    BrokerResponseFrame(frame.callId, 200, response)
                }
                "/api/telegram/account/chats" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    chatsPage ?: """
                    {
                      "chats": [
                        {
                          "chat": "user:2",
                          "title": "Alex Rivera",
                          "kind": "DirectMessage",
                          "username": "alex_dev",
                          "unread": 2,
                          "mentions": 0,
                          "pinned": true,
                          "archived": false,
                          "muteUntil": 0,
                          "canPost": true,
                          "lastMessage": {"id": 20, "chat": "user:2", "date": 1700000200, "text": "Dinner at 7?", "out": false}
                        },
                        {
                          "chat": "channel:9",
                          "title": "Alpha News",
                          "kind": "BroadcastChannel",
                          "unread": 0,
                          "mentions": 0,
                          "pinned": false,
                          "archived": false,
                          "muteUntil": 0,
                          "canPost": false
                        },
                        {
                          "chat": "user:777000",
                          "title": "Telegram",
                          "kind": "DirectMessage",
                          "unread": 1,
                          "mentions": 0,
                          "pinned": false,
                          "archived": false,
                          "muteUntil": 0,
                          "canPost": false,
                          "lastMessage": {"id": 99, "chat": "user:777000", "date": 1700000300, "text": "Login code: 55119", "out": false}
                        }
                      ],
                      "unread": 3,
                      "mentions": 0
                    }
                    """.trimIndent(),
                )
                "/api/telegram/account/history" -> {
                    onHistory()
                    val chat = frame.path.substringAfter("chat=").substringBefore('&')
                    val json = historyPage ?: if (chat == "user%3A777000" || chat == "user:777000") {
                        """{"messages":[{"id":99,"chat":"user:777000","date":1700000300,"text":"Login code: 55119","out":false}]}"""
                    } else {
                        """{"messages":[{"id":20,"chat":"user:2","date":1700000200,"text":"Dinner at 7?","out":false,"fromName":"Alex Rivera"},{"id":19,"chat":"user:2","date":1700000100,"text":"Hey!","out":true}]}"""
                    }
                    BrokerResponseFrame(frame.callId, 200, json)
                }
                "/api/telegram/account/send" -> {
                    sendGate?.await()
                    val chat = body?.stringOrNull("chat").orEmpty()
                    val text = body?.stringOrNull("text").orEmpty()
                    sendReceipt?.let { return BrokerResponseFrame(frame.callId, 200, it) }
                    sentPayloads.add("$chat:$text")
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"outcome":"delivered","message":{"id":21,"chat":"$chat","date":1700000250,"text":"$text","out":true}}""",
                    )
                }
                "/api/telegram/account/read" -> {
                    readCalls.add("${body?.stringOrNull("chat")}@${body?.longOrNull("upTo")}")
                    BrokerResponseFrame(frame.callId, 200, readReceipt)
                }
                "/api/telegram/account/front" -> {
                    frontCalls.add(body?.stringOrNull("chat").orEmpty())
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                "/api/telegram/account/search" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    if (frame.path.substringAfter("query=").substringBefore('&') == "code") {
                        """{"chats":[],"messages":[{"id":7,"chat":"user:2","date":1700000100,"text":"Login code 123456","out":false}]}"""
                    } else {
                        """{"chats":[],"messages":[{"id":20,"chat":"user:2","date":1700000200,"text":"Dinner at 7?","out":false,"fromName":"Alex Rivera"}]}"""
                    },
                )
                "/api/telegram/account/resolve" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"id":55,"firstName":"Sam","username":"sam_alpha"}""",
                )
                "/api/telegram/account/proposals" -> {
                    val json = if (proposalPending) {
                        """{"pending":{"id":1,"chat":"user:2","title":"Alex Rivera","text":"Running five minutes late","revision":1}}"""
                    } else {
                        """{}"""
                    }
                    BrokerResponseFrame(frame.callId, 200, json)
                }
                "/api/telegram/account/proposals/approve" -> {
                    proposalPending = false
                    proposalApproved = true
                    proposalGate?.await()
                    BrokerResponseFrame(frame.callId, 200, """{"id":1,"told":"$proposalReceipt"}""")
                }
                "/api/telegram/account/proposals/decline" -> {
                    proposalPending = false
                    proposalDeclined = true
                    BrokerResponseFrame(frame.callId, 200, """{"id":1,"told":"NotDelivered"}""")
                }
                "/api/messages/reply-draft" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    if (replyDraft != null) """{"draft":"$replyDraft"}""" else """{"draft":null}""",
                )
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Unknown"}}""")
            }
        }
    }

    @Test
    fun malformedConfigurationAndMissingPostingPermissionNeverGrantAccess() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "configuration")))
        store.refreshStatusAndData()
        store.openChat("user:2")
        assertTrue(store.uiState.value.isSignedIn)
        probe.statusOverride = """{"auth":{"stage":"Authenticated"},"user":{"id":7}}"""
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertFalse(store.uiState.value.isSignedIn)
        assertTrue(store.uiState.value.chats.isEmpty())
        assertTrue(store.uiState.value.messages.isEmpty())
        assertFalse(store.startQrSignIn())
        assertFalse(probe.requestTimeouts.any { it.first.endsWith("/sign-in/qr") })
        val malformed = requireNotNull(JsonParser.parseObjectOrNull(
            """{"configured":"true","auth":{"stage":"Authenticated"},"user":{"id":7}}""",
        ))
        assertFalse(TelegramApiClient.parseStatus(malformed).configured)
        assertFalse(TelegramApiClient.parseStatus(malformed).isSignedIn)

        val missing = requireNotNull(JsonParser.parseObjectOrNull("""{"chat":"user:2"}"""))
        val wrongType = requireNotNull(JsonParser.parseObjectOrNull("""{"chat":"user:2","canPost":"true"}"""))
        val granted = requireNotNull(JsonParser.parseObjectOrNull("""{"chat":"user:2","canPost":true}"""))
        assertFalse(requireNotNull(TelegramApiClient.parseChat(missing)).canPost)
        assertFalse(requireNotNull(TelegramApiClient.parseChat(wrongType)).canPost)
        assertTrue(requireNotNull(TelegramApiClient.parseChat(granted)).canPost)

        probe.statusOverride = null
        store.refreshStatusAndData()
        probe.statusOverride = """{"configured":true,"auth":{"stage":"Authenticated","work":"Idle"},"user":{"id":7}}"""
        assertFalse(store.signOut())
        assertTrue(store.uiState.value.isSignedIn)
    }

    private suspend fun assertLateDraftWithheld(
        store: TelegramStore,
        probe: FakeTelegramProbe,
        whileDrafting: suspend () -> Unit,
    ) = kotlinx.coroutines.coroutineScope {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.draftGate = gate
        val late = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.generateAiDraftReply() }
        assertTrue(store.uiState.value.draftingReply)
        whileDrafting()
        gate.complete(Unit)
        assertFalse(late.await())
        assertFalse(store.uiState.value.draftingReply)
        assertEquals("", store.uiState.value.composerText)
    }

    @Test
    fun leavingTelegramReleasesNoticesAndLateHistoryCannotMarkRead() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "visibility")))
        store.refreshStatusAndData()
        val history = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.historyGate = history
        val open = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.openChat("user:2") }
        assertEquals(listOf("user:2"), probe.frontCalls)
        store.setResumed(false)
        history.complete(Unit)
        open.await()
        assertTrue(probe.readCalls.isEmpty())
        assertEquals(listOf("user:2", ""), probe.frontCalls)
        store.setResumed(true)
        assertTrue(store.uiState.value.checkingIdentity)
        assertTrue(TelegramContextBuilder.fromState(store.uiState.value).sensitive)
        assertNull(TelegramScreenFrameCache().frame(store.uiState.value))
        assertEquals("", probe.frontCalls.last())
        store.refreshStatusAndData()
        assertFalse(store.uiState.value.checkingIdentity)
        assertEquals("user:2", probe.frontCalls.last())
        assertLateDraftWithheld(store, probe) {
            store.setResumed(false)
            store.setResumed(true)
            store.refreshStatusAndData()
        }
        store.setResumed(false)
        val beforeSwitch = probe.frontCalls.size
        probe.userId = 8
        store.setResumed(true)
        store.refreshStatusAndData()
        assertFalse(store.uiState.value.checkingIdentity)
        assertTrue(probe.frontCalls.drop(beforeSwitch).none { it == "user:2" })
        assertEquals("", probe.frontCalls.last())
        assertNull(store.uiState.value.activeChatId)
    }

    @Test
    fun onlyMatchingReceiptsCanUpdateUnreadCountsOrClearTheComposer() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "receipt")))
        store.refreshStatusAndData()
        probe.readReceipt = """{"chat":"user:3","unread":0,"readUpTo":20}"""
        store.openChat("user:2")
        assertEquals(2, store.uiState.value.activeChat?.unread)
        probe.readReceipt = """{"chat":"user:2","unread":1,"readUpTo":20}"""
        store.openChat("user:2")
        assertEquals(1, store.uiState.value.activeChat?.unread)
        store.updateComposer("preserve")
        for (receipt in listOf(
            """{"outcome":"delivered","message":{"id":21,"chat":"user:3","text":"wrong recipient"}}""",
            """{"outcome":"unknown","message":{"id":21,"chat":"user:2","text":"unconfirmed"}}""",
        )) {
            probe.sendReceipt = receipt
            assertFalse(store.sendMessage())
            assertEquals("preserve", store.uiState.value.composerText)
        }
    }

    @Test
    fun lateSignOutCannotReplaceANewerAccountOrRetainAnUnidentifiedUser() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "auth")))
        store.refreshStatusAndData()
        store.openChat("user:2")
        val revision = store.accountRevision
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.signOutGate = gate
        val old = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.signOut(revision) }
        assertFalse(store.signOut(revision))
        probe.userId = 8
        probe.stage = "Authenticated"
        store.refreshStatusAndData()
        gate.complete(Unit)
        assertFalse(old.await())
        assertFalse(store.signOut(revision))
        assertEquals(8L, store.uiState.value.status?.user?.id)
        assertNull(store.uiState.value.activeChat)
        assertFalse(store.uiState.value.authBusy)
        probe.userId = 0
        store.refreshStatusAndData()
        assertFalse(store.uiState.value.isSignedIn)
        assertTrue(store.uiState.value.chats.isEmpty())
    }

    @Test
    fun proposalRequiresTheDisplayedOpeningAndConfirmedDecision() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated"; proposalPending = true }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "proposal")))
        store.refreshStatusAndData()
        val displayed = requireNotNull(store.uiState.value.pendingProposal)
        assertFalse(store.approvePendingProposal(displayed.copy()))
        assertFalse(probe.proposalApproved)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.proposalGate = gate
        probe.proposalReceipt = "Unsure"
        val approval = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            store.approvePendingProposal(displayed)
        }
        assertTrue(store.uiState.value.proposalBusy)
        assertFalse(store.declinePendingProposal(displayed))
        assertFalse(probe.proposalDeclined)
        gate.complete(Unit)
        assertFalse(approval.await())
        assertNull(store.uiState.value.pendingProposal)
        assertFalse(store.uiState.value.proposalBusy)
        assertNotNull(store.uiState.value.errorBanner)
    }

    @Test
    fun delayedSendCannotCrossVisitsOrClearNewerEdits() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val client = BinderResidentAgentClient(probe, "send-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()
        store.openChat("user:2")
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
        checkSend { store.openChat("user:3") }
        assertFalse(store.uiState.value.messages.any { it.text == "old message" })
        store.openChat("user:2")
        checkSend {
            store.closeChat()
            store.openChat("user:2")
        }
        assertFalse(store.uiState.value.messages.any { it.text == "old message" })
        checkSend {}
    }

    @Test
    fun phoneNormalizerAndDeepLinkParserHandleStandardInputs() {
        assertEquals("+14155550199", TelegramPhoneNormalizer.normalize("+1", "(415) 555-0199"))
        assertEquals("+447911123456", TelegramPhoneNormalizer.normalize("+44", "07911 123456"))
        assertEquals("+390212345678", TelegramPhoneNormalizer.normalize("+39", "02 12345678"))
        assertEquals("DE", TelegramPhoneNormalizer.matchCountry("+49 30 123456")?.code)
        assertNull(TelegramPhoneNormalizer.normalize("+1", "---"))

        val resolveIntent = requireNotNull(
            TelegramIntentParser.parse("android.intent.action.VIEW", "tg://resolve?domain=alex_dev&text=Hello+there"),
        )
        assertEquals("alex_dev", resolveIntent.username)
        assertEquals("Hello there", resolveIntent.draftText)

        val userIntent = requireNotNull(
            TelegramIntentParser.parse("android.intent.action.VIEW", "tg://openmessage?user_id=42&text=Hi"),
        )
        assertEquals("user:42", userIntent.chatId)
        assertEquals("Hi", userIntent.draftText)
    }

    @Test
    fun fullAuthFlowChatsSendDraftAndSignOutWorkEndToEnd() = runTest {
        val probe = FakeTelegramProbe()
        val client = BinderResidentAgentClient(probe, "tg-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))

        store.refreshStatusAndData()
        assertFalse(store.uiState.value.isSignedIn)
        assertTrue(TelegramContextBuilder.fromState(store.uiState.value).sensitive)

        store.updatePhoneInput("(415) 555-0199")
        assertTrue(store.submitPhone())
        assertEquals(TelegramAuthStage.CODE_PENDING, store.uiState.value.status?.stage)

        store.updateCodeInput("00000")
        store.submitCode()
        assertNotNull(store.uiState.value.errorBanner)
        assertEquals(TelegramAuthStage.CODE_PENDING, store.uiState.value.status?.stage)

        store.updateCodeInput("12345")
        store.submitCode()
        assertEquals(TelegramAuthStage.TWO_FACTOR_REQUIRED, store.uiState.value.status?.stage)

        store.updatePasswordInput("hunter2")
        assertTrue(store.submitPassword())
        assertTrue(store.uiState.value.isSignedIn)
        assertEquals(3, store.uiState.value.chats.size)

        store.openChat("user:2")
        assertEquals(2, store.uiState.value.messages.size)
        assertEquals(19L, store.uiState.value.messages.first().id)
        assertEquals(20L, store.uiState.value.messages.last().id)
        assertTrue(probe.readCalls.contains("user:2@20"))

        assertTrue(store.generateAiDraftReply())
        assertEquals("Sounds great, see you at 7!", store.uiState.value.composerText)

        assertFalse(store.sendMessage(userInitiatedTap = false))
        assertTrue(probe.sentPayloads.isEmpty())

        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals(listOf("user:2:Sounds great, see you at 7!"), probe.sentPayloads)
        assertEquals("", store.uiState.value.composerText)
        assertEquals(3, store.uiState.value.messages.size)

        store.openChat("channel:9")
        store.updateComposer("Should fail")
        assertFalse(store.sendMessage(userInitiatedTap = true))

        assertTrue(store.signOut())
        assertFalse(store.uiState.value.isSignedIn)
        assertTrue(store.uiState.value.chats.isEmpty())
    }

    private suspend fun notice(store: TelegramStore, chat: String? = null, current: () -> Boolean = { true }): Boolean {
        val replies = mutableListOf<Boolean>()
        val verified = VerifiedAgentOpen(
            uri = "alpha://telegram/notice" + (chat?.let { "/$it" } ?: ""),
            claimId = "notice", ticket = 1, nonce = "notice", payload = null,
            replySink = AgentOpenReplySink { _, opened, _, _ -> replies += opened },
        )
        val opened = TelegramAgentOpenHandler.apply(store, verified, current)
        assertEquals(opened, replies.single())
        return opened
    }

    // spec/app/telegram/index.md, "Story: Open Telegram from its notice"
    @Test
    fun telegramNoticeOnlyReadsAListedChatAndProposalOpensTheListWithoutApproving() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "notice")))
        assertTrue(notice(store, "user:2"))
        assertEquals("user:2", store.uiState.value.loadedChatId)
        assertEquals(listOf("user:2@20"), probe.readCalls)
        probe.proposalPending = true
        store.refreshStatusAndData(refreshOpenChat = false)
        assertTrue(notice(store))
        assertNull(store.uiState.value.activeChatId)
        assertNotNull(store.uiState.value.pendingProposal)
        assertFalse(probe.proposalApproved || probe.proposalDeclined)
        assertTrue(notice(store, "user:42"))
        assertNull(store.uiState.value.activeChatId)
        assertFalse("user:42" in probe.frontCalls)
        assertEquals(1, probe.requestTimeouts.count { it.first.endsWith("/history") })
        assertEquals(listOf("user:2@20"), probe.readCalls)
    }

    // spec/app/telegram/index.md, "Story: Open Telegram from its notice"
    @Test
    fun telegramNoticeRechecksTheListAndRejectsStaleHistoryAndUnsentDraftReplacement() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "missing")))
        assertTrue(notice(store, "user:2"))
        store.updateComposer("leave unsent")
        assertFalse(notice(store))
        assertEquals("leave unsent", store.uiState.value.composerText)
        store.updateComposer("")
        probe.chatsPage = """{"chats":[]}"""
        assertTrue(notice(store, "user:2"))
        assertNull(store.uiState.value.activeChatId)
        probe.chatsPage = """{"chats":[{"chat":"user:2"},{"chat":"user:2"}]}"""
        assertFalse(notice(store, "user:2"))
        assertNull(store.uiState.value.activeChatId)
        probe.chatsPage = null
        probe.historyPage = """{"messages":[{"id":33,"chat":"user:3","date":30,"text":"unrelated","out":false}]}"""
        assertFalse(notice(store, "user:2"))
        assertNull(store.uiState.value.activeChatId)
        assertTrue(store.uiState.value.messages.isEmpty())
        assertEquals(listOf("user:2@20"), probe.readCalls)
        assertTrue(probe.sentPayloads.isEmpty())
    }

    // spec/app/telegram/index.md, "Story: Open Telegram from its notice"
    @Test
    fun suspendedTelegramNoticeCannotFollowAnAccountSwitchOrClosedVisit() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "switch")))
        store.refreshStatusAndData()
        val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.chatsGate = pending
        val first = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { notice(store, "user:2") }
        probe.chatsGate = null
        probe.userId++
        store.refreshStatusAndData()
        pending.complete(Unit)
        assertFalse(first.await())
        assertNull(store.uiState.value.activeChatId)
        val history = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.historyGate = history
        val second = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { notice(store, "user:2") }
        assertEquals("user:2", store.uiState.value.activeChatId)
        store.closeChat()
        history.complete(Unit)
        assertFalse(second.await())
        assertNull(store.uiState.value.activeChatId)
        for (duringHistory in listOf(false, true)) {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            if (duringHistory) probe.historyGate = gate else probe.chatsGate = gate
            var current = true
            val stale = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                notice(store, "user:2") { current }
            }
            assertFalse(stale.isCompleted)
            current = false
            gate.complete(Unit)
            assertFalse(stale.await())
        }
        store.refreshStatusAndData()
        assertTrue(probe.readCalls.isEmpty())
        assertTrue(notice(store, "user:2"))
        assertEquals(listOf("user:2@20"), probe.readCalls)
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun telegramRowsAndSearchMaskCredentialsWithoutChangingSearchOrFilters() {
        val message = TelegramMessage(7, "user:2", 10, "Dinner at 1900", out = false)
        val login = message.copy(text = "Login code 123456")
        val thread = TelegramChat(message.chat, "Alex", unread = 1, lastMessage = login)
        val results = TelegramSearchResults("login", emptyList(), listOf(login))
        val state = TelegramUiState(
            status = TelegramAccountStatus(true, TelegramAuthStage.AUTHENTICATED),
            chats = listOf(thread), searchQuery = results.query, searchResults = results, filter = TelegramChatFilter.UNREAD,
        )
        val row = state.displayedChats.single()
        val last = requireNotNull(row.lastMessage)
        assertEquals("Private message", last.telegramListPreview(row.chat))
        assertEquals("Private message", requireNotNull(state.searchResults).messages.single().telegramListPreview())
        assertEquals("Private message", message.copy(chat = "user:777000", text = "12345").telegramListPreview())
        assertEquals("Private message", message.copy(text = "Verification code\nA1B2C3").telegramListPreview())
        val promo = "Your promo code is A1B2C3"
        assertEquals(promo, message.copy(text = promo).telegramListPreview())
        assertEquals("Private message", message.copy(out = true, text = "tg://login?token=synthetic").telegramListPreview())
        val file = TelegramMessageMedia("file", "media", "text/plain", name = login.text)
        assertEquals("Private message", message.copy(text = "", media = file).telegramListPreview())
        assertEquals("Private message", message.telegramListPreview("user:3"))
        assertEquals("Private", login.text.telegramListLabel())
        assertEquals("Alex", row.title.telegramListLabel())
        assertEquals(message.text, message.telegramListPreview())
        assertEquals("Login code 123456", last.text)
        assertEquals(TelegramChatFilter.UNREAD, state.filter)
        assertTrue(state.canOfferScreen())
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun delayedReplyCannotCrossAProtectedSearchOrAnInterruptedTelegramVisit() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "draft-visit")))
        store.refreshStatusAndData()
        store.openChat("user:2")
        store.updateComposer("My own draft")
        store.setInChatSearchOpen(true)
        store.updateInChatSearchQuery("code")
        val search = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.searchGate = search
        val searching = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.runInChatSearch() }
        val draft = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.replyDraftGate = draft
        val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.generateAiDraftReply() }
        assertTrue(store.uiState.value.draftingReply)
        search.complete(Unit)
        assertTrue(searching.await())
        assertTrue(store.uiState.value.needsSecureWindow())
        draft.complete(Unit)
        assertFalse(pending.await())
        assertFalse(store.uiState.value.draftingReply)
        assertEquals("My own draft", store.uiState.value.composerText)
        store.setInChatSearchOpen(false)

        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.replyDraftGate = first
        val interrupted = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.generateAiDraftReply() }
        assertTrue(store.uiState.value.draftingReply)
        store.setResumed(false)
        assertFalse(store.uiState.value.draftingReply)
        store.setResumed(true)
        assertFalse(store.generateAiDraftReply())
        store.refreshStatusAndData()
        val second = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.replyDraftGate = second
        val current = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.generateAiDraftReply() }
        assertTrue(store.uiState.value.draftingReply)
        first.complete(Unit)
        assertFalse(interrupted.await())
        assertTrue(store.uiState.value.draftingReply)
        assertEquals("My own draft", store.uiState.value.composerText)
        second.complete(Unit)
        assertTrue(current.await())
        assertFalse(store.uiState.value.draftingReply)
        assertEquals(probe.replyDraft, store.uiState.value.composerText)
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun privateTelegramVisitsRetireControlsAndWithholdCredentialsAtTheDraftBoundary() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val client = BinderResidentAgentClient(probe, "tg-test")
        client.connect()
        val api = TelegramApiClient(client)
        val store = TelegramStore(api)
        store.refreshStatusAndData()
        store.openChat("user:2")
        val ordinary = store.uiState.value
        val frames = TelegramScreenFrameCache()
        val first = requireNotNull(frames.frame(ordinary))
        assertFalse(ordinary.needsSecureWindow())
        assertTrue(TelegramUiState().needsSecureWindow())
        assertTrue(ordinary.copy(checkingIdentity = true).needsSecureWindow())
        assertTrue(ordinary.copy(signOutConfirmOpen = true).needsSecureWindow())
        assertTrue(ordinary.copy(composerText = "Login code 123456").needsSecureWindow())
        val chat = requireNotNull(ordinary.activeChat)
        val sent = ordinary.messages.first { it.out }
        val before = probe.requestTimeouts.size
        val credential = "Login code 123456"
        val search = ordinary.copy(inChatSearchOpen = true, inChatSearchQuery = "older")
        assertFalse(search.copy(inChatSearchHits = listOf(sent)).needsSecureWindow())
        for (hit in listOf(sent.copy(text = credential), sent.copy(chat = "user:3"))) {
            val shown = search.copy(inChatSearchHits = listOf(hit))
            assertTrue(shown.needsSecureWindow())
            assertNull(frames.frame(shown))
            val snapshot = TelegramContextBuilder.fromState(shown)
            assertTrue(snapshot.sensitive)
            assertNull(snapshot.focusedEntityId)
            assertFalse(snapshot.toBoundedSnapshotJson().contains(credential))
            assertFalse(shown.copy(inChatSearchOpen = false).needsSecureWindow())
        }
        for ((thread, message) in listOf(
            chat.copy(title = credential) to sent,
            chat.copy(lastMessage = sent.copy(text = credential)) to sent,
            chat to sent.copy(text = "tg://login?token=synthetic"),
            chat to sent.copy(text = "", media = TelegramMessageMedia("file", "media", "text/plain", name = credential)),
            chat to sent.copy(out = false, fromName = credential),
            chat to sent.copy(text = "See attached", media = TelegramMessageMedia("file", "media", "image/png", name = credential)),
            chat to sent.copy(chat = "user:3"),
        )) {
            val protectedState = ordinary.copy(chats = listOf(thread), messages = listOf(message))
            assertTrue(protectedState.needsSecureWindow())
            val context = TelegramContextBuilder.fromState(protectedState)
            assertTrue(context.sensitive)
            assertNull(context.focusedEntityId)
            assertFalse(context.toBoundedSnapshotJson().contains(credential))
            assertNull(frames.frame(protectedState))
            assertTrue(api.requestReplyDraft(thread, protectedState.messages) is ReplyDraftResult.Failed)
        }
        assertEquals(before, probe.requestTimeouts.size)
        val restored = requireNotNull(frames.frame(ordinary))
        assertFalse(restored.visit === first.visit)
        assertLateDraftWithheld(store, probe) {
            store.setInChatSearchOpen(true)
            store.updateInChatSearchQuery("code")
            assertTrue(store.runInChatSearch())
        }
        val searching = store.uiState.value
        assertEquals(credential, searching.inChatSearchHits.single().text)
        assertEquals(ordinary.messages, searching.messages)
        assertTrue(searching.needsSecureWindow())
        assertNull(frames.frame(searching))
        val withheld = TelegramContextBuilder.fromState(searching)
        assertTrue(withheld.sensitive)
        assertNull(withheld.focusedEntityId)
        assertFalse(withheld.toBoundedSnapshotJson().contains(credential))
        assertFalse(store.generateAiDraftReply())
        store.updateInChatSearchQuery("")
        assertFalse(store.uiState.value.needsSecureWindow())
        assertFalse(requireNotNull(frames.frame(store.uiState.value)).visit === restored.visit)
        probe.replyDraft = credential
        assertFalse(store.generateAiDraftReply())
        assertEquals("", store.uiState.value.composerText)
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun screenActionsContextRedactionProposalsAndAgentOpenRespectSafety() = runTest {
        val probe = FakeTelegramProbe().apply {
            stage = "Authenticated"
            proposalPending = true
        }
        val client = BinderResidentAgentClient(probe, "tg-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()

        assertNotNull(store.uiState.value.pendingProposal)
        assertTrue(store.approvePendingProposal(store.uiState.value.pendingProposal))
        assertTrue(probe.proposalApproved)
        assertNull(store.uiState.value.pendingProposal)

        val listContext = TelegramContextBuilder.fromState(store.uiState.value)
        assertEquals("Telegram chats", listContext.summary)
        assertTrue(listContext.metadata.isEmpty())
        val frameCache = TelegramScreenFrameCache()
        var clearVisible = true
        fun drawing(text: String) = SearchPillDrawing(text, clearVisible && text.isNotEmpty(), text.isEmpty())
        val list = MountedSearchPill { drawing(store.uiState.value.searchQuery) }
        val chat = MountedSearchPill { drawing(store.uiState.value.inChatSearchQuery) }
        var messageVisit: Long? = null
        var visibleFilters = emptySet<String>()
        var visibleOpener = emptySet<String>()
        var visibleSheet = emptySet<String>()
        var redraw: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        fun current() = frameCache.frame(
            store.uiState.value,
            messageVisit = messageVisit,
            visibleFilters = visibleFilters,
            visibleNewChat = if (store.uiState.value.newChatDialogOpen) visibleSheet else visibleOpener,
        )
        val actions = ScreenActions<Any, TelegramScreenFrame> { frame ->
            store.telegramScreenSurface(frame) { matches ->
                redraw?.await()
                current()?.let(matches)
            }
        }
        val assistant = Any()
        fun offered() = requireNotNull(actions.offer(assistant, current())).targets
        assertFalse(offered().any { it.label == TELEGRAM_SEARCH_LABEL })
        frameCache.list.placed(list, true)
        val listFrame = requireNotNull(frameCache.frame(store.uiState.value))
        val listOffer = requireNotNull(actions.offer(assistant, listFrame))
        assertEquals("telegram-chats", listOffer.layer)
        val searchId = listOffer.targets.single { it.label == TELEGRAM_SEARCH_LABEL }.id
        assertTrue(actions.perform(assistant, frameCache.frame(store.uiState.value), searchId, ScreenInput.Fill("Dinner")) == true)
        assertEquals("Dinner", store.uiState.value.searchQuery)
        suspend fun act(label: String, input: ScreenInput = ScreenInput.Press) {
            val frame = current()
            val target = requireNotNull(actions.offer(assistant, frame)).targets.single { it.label == label }
            assertEquals(true, actions.perform(assistant, frame, target.id, input))
        }
        suspend fun clearWithLateResult(inChat: Boolean) {
            val before = store.uiState.value
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            probe.searchGate = gate
            val late = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                if (inChat) store.runInChatSearch() else store.runSearch()
            }
            assertFalse(late.isCompleted)
            val stale = offered().single { it.label == CLEAR_SEARCH_LABEL }
            clearVisible = false
            assertEquals(false, actions.perform(assistant, current(), stale.id, ScreenInput.Press))
            assertFalse(offered().any { it.label == CLEAR_SEARCH_LABEL })
            clearVisible = true
            val requests = probe.requestTimeouts.size
            act(CLEAR_SEARCH_LABEL)
            val cleared = store.uiState.value
            assertFalse(offered().any { it.label == CLEAR_SEARCH_LABEL })
            assertEquals(before.filter, cleared.filter)
            assertEquals(before.activeChatId, cleared.activeChatId)
            assertEquals(before.composerText, cleared.composerText)
            if (inChat) {
                assertEquals(requests, probe.requestTimeouts.size)
                assertTrue(cleared.inChatSearchOpen)
                assertEquals("", cleared.inChatSearchQuery)
                assertTrue(cleared.inChatSearchHits.isEmpty())
                store.updateInChatSearchQuery("Dinner")
            } else {
                assertEquals("", cleared.searchQuery)
                assertNull(cleared.searchResults)
                assertEquals(before.chats, cleared.displayedChats)
                store.updateSearchQuery("Dinner")
            }
            probe.searchGate = null
            gate.complete(Unit)
            assertFalse(late.await())
            assertTrue(store.uiState.value.inChatSearchHits.isEmpty())
            assertNull(store.uiState.value.searchResults)
        }
        clearWithLateResult(inChat = false)
        val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.searchGate = pending
        val search = offered().single { it.label == TELEGRAM_SEARCH_LABEL }
        val interrupted = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, current(), search.id, ScreenInput.Fill("Lunch"))
        }
        assertFalse(interrupted.isCompleted)
        store.setChatsMenuOpen(true)
        assertFalse(offered().any { it.label == TELEGRAM_SEARCH_LABEL })
        store.setChatsMenuOpen(false)
        assertTrue(offered().any { it.label == TELEGRAM_SEARCH_LABEL })
        probe.searchGate = null
        pending.complete(Unit)
        assertNull(interrupted.await())
        val refresh = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.chatsGate = refresh
        val clear = offered().single { it.label == CLEAR_SEARCH_LABEL }
        val clearing = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, current(), clear.id, ScreenInput.Press)
        }
        assertFalse(clearing.isCompleted)
        store.updateSearchQuery("Later")
        probe.chatsGate = null
        refresh.complete(Unit)
        assertNull(clearing.await())
        assertEquals("Later", store.uiState.value.searchQuery)
        act(CLEAR_SEARCH_LABEL)
        visibleFilters = setOf("All", "Unread")
        val selected = offered().single { it.role == "selected" }
        assertEquals("All", selected.label)
        assertFalse(offered().any { it.label == "Archived" })
        assertEquals(false, actions.perform(assistant, current(), selected.id, ScreenInput.Press))
        val unread = offered().single { it.label == "Unread" }
        visibleFilters -= "Unread"
        assertEquals(false, actions.perform(assistant, current(), unread.id, ScreenInput.Press))
        assertEquals(TelegramChatFilter.ALL, store.uiState.value.filter)
        visibleFilters += "Unread"
        act("Unread")
        assertEquals(TelegramChatFilter.UNREAD, store.uiState.value.filter)
        assertEquals("Unread", offered().single { it.role == "selected" }.label)
        val all = offered().single { it.label == "All" }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.chatsGate = gate
        val switchBack = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, current(), all.id, ScreenInput.Press)
        }
        assertFalse(switchBack.isCompleted)
        visibleFilters -= "All"
        probe.chatsGate = null
        gate.complete(Unit)
        assertNull(switchBack.await())
        assertEquals(TelegramChatFilter.ALL, store.uiState.value.filter)
        assertFalse(offered().any { it.role == "selected" })
        visibleFilters += "All"
        assertFalse(offered().any { it.label == TELEGRAM_NEW_CHAT_LABEL })
        visibleOpener = setOf(TELEGRAM_NEW_CHAT_LABEL)
        val pendingOpener = offered().single { it.label == TELEGRAM_NEW_CHAT_LABEL }
        assertNull(actions.perform(assistant, current(), pendingOpener.id, ScreenInput.Press))
        assertTrue(store.uiState.value.newChatDialogOpen)
        assertNull(actions.offer(assistant, current()))
        store.setNewChatDialogOpen(false)
        visibleSheet = setOf(TELEGRAM_USERNAME_LABEL, TELEGRAM_NEW_CHAT_CANCEL_LABEL)
        act(TELEGRAM_NEW_CHAT_LABEL)
        assertFalse(offered().any { it.label in visibleFilters })
        assertFalse(store.uiState.value.needsSecureWindow())
        val hiddenField = offered().single { it.label == TELEGRAM_USERNAME_LABEL }
        visibleSheet -= TELEGRAM_USERNAME_LABEL
        assertEquals(false, actions.perform(assistant, current(), hiddenField.id, ScreenInput.Fill("@hidden")))
        assertEquals("", store.uiState.value.newChatUsername)
        val hiddenCancel = offered().single()
        visibleSheet = setOf(TELEGRAM_USERNAME_LABEL)
        assertEquals(false, actions.perform(assistant, current(), hiddenCancel.id, ScreenInput.Press))
        assertTrue(store.uiState.value.newChatDialogOpen)
        val username = offered().single()
        assertEquals(false, actions.perform(assistant, current(), username.id, ScreenInput.Fill("Login code 123456")))
        assertEquals("", store.uiState.value.newChatUsername)
        val delayed = offered().single()
        val drawingSheet = kotlinx.coroutines.CompletableDeferred<Unit>()
        redraw = drawingSheet
        val filling = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, current(), delayed.id, ScreenInput.Fill("@same"))
        }
        assertEquals("@same", store.uiState.value.newChatUsername)
        store.setNewChatDialogOpen(false)
        store.setNewChatDialogOpen(true)
        store.updateNewChatUsername("@same")
        redraw = null
        drawingSheet.complete(Unit)
        assertNull(filling.await())
        visibleSheet += TELEGRAM_NEW_CHAT_CANCEL_LABEL
        act(TELEGRAM_USERNAME_LABEL, ScreenInput.Fill("@synthetic"))
        assertEquals("@synthetic", store.uiState.value.newChatUsername)
        assertNull(store.uiState.value.activeChatId)
        act("Cancel")
        assertFalse(store.uiState.value.newChatDialogOpen)
        visibleOpener = emptySet()

        store.openChat("user:777000")
        assertNull(actions.offer(assistant, frameCache.frame(store.uiState.value)))
        val otpSnapshot = TelegramContextBuilder.fromState(store.uiState.value)
        assertTrue(otpSnapshot.sensitive)
        assertNull(otpSnapshot.focusedEntityId)
        assertFalse(otpSnapshot.toBoundedSnapshotJson().contains("55119"))
        assertFalse(store.generateAiDraftReply())

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val verified = VerifiedAgentOpen(
            uri = "alpha://telegram/chats/user:2?draft=On+my+way",
            claimId = "tg-open-1",
            ticket = 1,
            nonce = "n1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        var withheldDuringLoad = false
        probe.onHistory = {
            val context = TelegramContextBuilder.fromState(store.uiState.value)
            withheldDuringLoad = context.sensitive && context.focusedEntityId == null &&
                !context.toBoundedSnapshotJson().contains("Alex Rivera")
        }
        assertTrue(TelegramAgentOpenHandler.apply(store, verified))
        assertTrue(withheldDuringLoad)
        val visible = TelegramContextBuilder.fromState(store.uiState.value)
        assertFalse(visible.sensitive)
        assertEquals("Telegram conversation", visible.summary)
        assertEquals("/telegram/chat", visible.route)
        assertNull(visible.focusedEntityId)
        assertTrue(visible.metadata.isEmpty())
        val wire = visible.toBoundedSnapshotJson()
        assertFalse(wire.contains("Alex Rivera"))
        assertFalse(wire.contains("user:2"))
        assertEquals("user:2", store.uiState.value.activeChatId)
        assertEquals("On my way", store.uiState.value.composerText)
        assertFalse(offered().any { it.label == TELEGRAM_MESSAGE_FIELD_LABEL })
        messageVisit = store.chatVisit
        val hidden = offered().single { it.label == TELEGRAM_MESSAGE_FIELD_LABEL }
        messageVisit = null
        assertEquals(false, actions.perform(assistant, current(), hidden.id, ScreenInput.Fill("Hidden")))
        assertEquals("On my way", store.uiState.value.composerText)
        messageVisit = store.chatVisit
        val composer = offered().single { it.label == TELEGRAM_MESSAGE_FIELD_LABEL }
        assertEquals(false, actions.perform(assistant, current(), composer.id, ScreenInput.Fill("Login code 123456")))
        assertEquals("On my way", store.uiState.value.composerText)
        val toggle = offered().single { it.label == TELEGRAM_CHAT_SEARCH_LABEL }
        assertNull(actions.perform(assistant, current(), toggle.id, ScreenInput.Press))
        assertFalse(offered().any { it.label == TELEGRAM_CHAT_QUERY_LABEL })
        act(TELEGRAM_CHAT_SEARCH_LABEL)
        frameCache.chat.placed(chat, true)
        act(TELEGRAM_CHAT_SEARCH_LABEL)
        act(TELEGRAM_CHAT_QUERY_LABEL, ScreenInput.Fill("Dinner"))
        assertEquals(1, store.uiState.value.inChatSearchHits.size)
        clearWithLateResult(inChat = true)
        act(CLEAR_SEARCH_LABEL)
        val outgoing = store.uiState.value.messages.first { it.out }
        val staleDraft = offered()
            .single { it.label == TELEGRAM_MESSAGE_FIELD_LABEL }
        fun assertPrivate() {
            assertNull(actions.offer(assistant, frameCache.frame(store.uiState.value)))
            assertTrue(TelegramContextBuilder.fromState(store.uiState.value).sensitive)
        }
        store.setActionTarget(outgoing)
        assertEquals(false, actions.perform(assistant, frameCache.frame(store.uiState.value), staleDraft.id, ScreenInput.Fill("Stale")))
        assertPrivate()
        store.setActionTarget(null)
        store.setPhotoViewerOpen(true)
        assertPrivate()
        store.setPhotoViewerOpen(false)
        store.openForwardSheet(outgoing)
        assertPrivate()
        store.closeForwardSheet()
        store.requestDeleteMessage(outgoing)
        assertPrivate()
        store.dismissDeleteMessage()
        store.startReply(outgoing)
        assertPrivate()
        store.cancelReply()
        store.startEdit(outgoing)
        assertNull(store.uiState.value.editingMessage)
        assertEquals("On my way", store.uiState.value.composerText)
        store.updateComposer("")
        store.startEdit(outgoing)
        assertPrivate()
        assertEquals(outgoing.text, store.uiState.value.composerText)
        store.cancelEdit()
        act(TELEGRAM_MESSAGE_FIELD_LABEL, ScreenInput.Fill("Keep it unsent"))
        assertEquals("Keep it unsent", store.uiState.value.composerText)
        act(TELEGRAM_BACK_LABEL)
        assertNull(store.uiState.value.activeChatId)
        assertTrue(probe.sentPayloads.isEmpty())
        assertEquals(true to null, replies.single())
    }

    @Test
    fun qrSignInAndBackToPhoneTransitionStagesCleanly() = runTest {
        val probe = FakeTelegramProbe()
        val client = BinderResidentAgentClient(probe, "tg-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))

        store.refreshStatusAndData()
        assertTrue(store.startQrSignIn())
        assertEquals(TelegramAuthStage.QR_PENDING, store.uiState.value.status?.stage)
        assertEquals("tg://login?token=AQIDBAUGBwg", store.uiState.value.status?.qrUrl)

        assertTrue(store.backToPhoneEntry())
        assertEquals(TelegramAuthStage.PHONE_ENTRY, store.uiState.value.status?.stage)
        assertNull(store.uiState.value.status?.qrUrl)
    }

    private fun publicLink(uri: String) =
        requireNotNull(TelegramIntentParser.parse("android.intent.action.VIEW", uri))

    @Test
    fun publicLinksPreserveExistingWorkAndDoNotAcknowledgeChatHistory() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "tg-public")))
        store.refreshStatusAndData()
        val link = publicLink("tg://user?id=2&text=Replacement")
        assertFalse(store.handleDeepLink(link) { false })
        assertNull(store.uiState.value.activeChatId)
        assertTrue(store.handleDeepLink(link) { true })
        assertEquals("user:2", store.uiState.value.loadedChatId)
        assertEquals("Replacement", store.uiState.value.composerText)
        store.updateComposer("Owner edit")
        assertFalse(store.handleDeepLink(link) { true })
        assertEquals("Owner edit", store.uiState.value.composerText)
        store.updateComposer("")
        val media = TelegramPendingMedia(TelegramMediaKind.FILE, "text/plain", "sample.txt", byteArrayOf(1))
        assertTrue(store.stageMedia(media))
        assertFalse(store.handleDeepLink(link) { true })
        assertFalse(store.handleDeepLink(publicLink("tg://resolve?domain=sam_alpha")) { true })
        assertEquals(media, store.uiState.value.pendingMedia)
        assertEquals("user:2", store.uiState.value.activeChatId)
        store.clearPendingMedia()
        store.refreshStatusAndData()
        assertTrue(probe.readCalls.isEmpty())
        assertTrue(probe.sentPayloads.isEmpty())
        store.openChat("user:2")
        assertEquals(listOf("user:2@20"), probe.readCalls)
    }

    @Test
    fun delayedPublicLookupCannotReplaceOwnerEditsOrFollowAStaleVisit() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "tg-link-resolve")))
        store.refreshStatusAndData()
        store.openChat("user:2", markAsRead = false)
        var current = true
        suspend fun resolve(uri: String, during: suspend () -> Unit) {
            val lookup = kotlinx.coroutines.CompletableDeferred<Unit>()
            probe.resolveGate = lookup
            val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                store.handleDeepLink(publicLink(uri)) { current }
            }
            assertFalse(pending.isCompleted)
            during()
            lookup.complete(Unit)
            assertFalse(pending.await())
            assertEquals("user:2", store.uiState.value.activeChatId)
        }
        val named = "tg://resolve?domain=sam_alpha&text=For+Sam"
        resolve(named) { store.updateComposer("Mine") }
        assertEquals("Mine", store.uiState.value.composerText)
        store.updateComposer("")
        resolve(named) {
            store.updateComposer("Changed my mind")
            store.updateComposer("")
        }
        resolve("tg://resolve?phone=123456789&text=For+Sam") { current = false }
        current = true
        resolve(named) {
            store.setResumed(false)
            store.setResumed(true)
            store.refreshStatusAndData()
        }
        probe.historyPage = """{"messages":[{"id":42,"chat":"user:55","text":"Fixture"}]}"""
        assertTrue(store.handleDeepLink(publicLink(named)) { true })
        assertEquals("user:55", store.uiState.value.loadedChatId)
        assertEquals("For Sam", store.uiState.value.composerText)
        assertTrue(probe.readCalls.isEmpty())
        assertTrue(probe.sentPayloads.isEmpty())
    }

    @Test
    fun publicDraftWaitsForLiveHistoryAndNeverReplacesAnEditDuringLoad() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "tg-link-history")))
        store.refreshStatusAndData()
        val link = publicLink("tg://openmessage?user_id=2&text=Incoming")
        for (edit in listOf(false, true)) {
            var current = true
            val history = kotlinx.coroutines.CompletableDeferred<Unit>()
            probe.historyGate = history
            val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                store.handleDeepLink(link) { current }
            }
            assertTrue(store.uiState.value.loadingMessages)
            assertEquals("", store.uiState.value.composerText)
            if (edit) store.updateComposer("Keep") else current = false
            history.complete(Unit)
            assertFalse(pending.await())
            assertEquals(if (edit) "Keep" else "", store.uiState.value.composerText)
        }
        assertTrue(probe.readCalls.isEmpty())
        assertTrue(probe.sentPayloads.isEmpty())
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun agentNavigationPreservesDraftsAndChecksHistoryWithoutReadingOrSending() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val client = BinderResidentAgentClient(probe, "tg-agent-draft")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()
        suspend fun open(path: String, current: () -> Boolean = { true }): Boolean {
            val receipts = mutableListOf<Boolean>()
            val handoff = VerifiedAgentOpen(
                uri = "alpha://telegram/$path",
                claimId = "agent",
                ticket = 1,
                nonce = "fixture",
                payload = null,
                replySink = AgentOpenReplySink { _, ok, _, _ -> receipts.add(ok) },
            )
            val result = TelegramAgentOpenHandler.apply(store, handoff, current)
            assertEquals(result, receipts.single())
            return result
        }

        val named = "?username=sam_alpha"
        assertFalse(open("chats/user:2") { false })
        assertNull(store.uiState.value.activeChatId)
        var foreground = true
        val lookup = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.resolveGate = lookup
        val replaced = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { open(named) { foreground } }
        foreground = false
        lookup.complete(Unit)
        assertFalse(replaced.await())
        assertNull(store.uiState.value.activeChatId)
        probe.resolveGate = null
        assertTrue(open("chats/user:2"))
        val resolving = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.resolveGate = resolving
        val late = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { open(named) }
        store.updateComposer("Keep this draft")
        resolving.complete(Unit)
        assertFalse(late.await())
        for (path in listOf(named, "?search=fixture", "list", "inbox", "chats/user:55")) {
            assertFalse(open(path))
            assertEquals("Keep this draft", store.uiState.value.composerText)
            assertEquals("user:2", store.uiState.value.activeChatId)
        }
        store.updateComposer("")
        val withDraft = "$named&draft=For+Sam"
        assertFalse(open(withDraft))
        assertEquals("", store.uiState.value.composerText)
        assertFalse(open(named))
        assertNull(store.uiState.value.loadedChatId)
        probe.historyPage = """{"messages":[{"id":0,"chat":"user:55"}]}"""
        assertFalse(open(named))
        assertNull(store.uiState.value.loadedChatId)
        probe.historyPage = """{"messages":[{"id":42,"chat":"user:55"},{"id":42,"chat":"user:55"}]}"""
        assertFalse(open(named))
        assertNull(store.uiState.value.loadedChatId)
        probe.historyPage = """{"messages":[{"id":42,"chat":"user:55","text":"Fixture"}]}"""
        assertTrue(open(named))
        assertEquals("user:55", store.uiState.value.loadedChatId)
        suspend fun delayedOpen(path: String, duringHistory: () -> Unit) {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            probe.historyGate = gate
            foreground = true
            val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { open(path) { foreground } }
            assertTrue(store.uiState.value.loadingMessages)
            assertEquals("", store.uiState.value.composerText)
            duringHistory()
            gate.complete(Unit)
            assertFalse(pending.await())
        }
        delayedOpen(withDraft) { foreground = false }
        assertEquals("", store.uiState.value.composerText)
        delayedOpen("chats/user:55?draft=For+Sam") { store.updateComposer("Mine") }
        assertEquals("Mine", store.uiState.value.composerText)
        store.updateComposer("")
        delayedOpen(withDraft) {
            store.updateComposer("Changed my mind")
            store.updateComposer("")
        }
        assertEquals("", store.uiState.value.composerText)
        assertFalse(open("$named&draft=Login+code+123456"))
        assertEquals("", store.uiState.value.composerText)
        assertTrue(open(withDraft))
        assertEquals("For Sam", store.uiState.value.composerText)
        store.updateComposer("")
        probe.historyPage = """{"messages":[]}"""
        assertFalse(open("chats/channel:9?draft=Read+only"))
        assertEquals("", store.uiState.value.composerText)
        assertTrue(open("chats/channel:9"))
        store.refreshStatusAndData()
        assertTrue(probe.readCalls.isEmpty())
        probe.searchReply = "{}"
        assertFalse(open("?search=fixture"))
        probe.searchReply = """{"messages":[],"chats":[]}"""
        assertTrue(open("?search=fixture"))
        assertTrue(open("list"))
        assertEquals("", store.uiState.value.searchQuery)
        assertTrue(probe.readCalls.isEmpty())
        assertTrue(probe.sentPayloads.isEmpty())
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun newChatOpensOnlyForTheSameDialogAndUsernameEdit() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "Authenticated" }
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "tg-new-chat")))
        store.refreshStatusAndData()
        store.setNewChatDialogOpen(true)
        store.updateNewChatUsername("@sam_alpha")
        for (cancel in listOf(true, false)) {
            val displayed = store.uiState.value
            val lookup = kotlinx.coroutines.CompletableDeferred<Unit>()
            probe.resolveGate = lookup
            val opening = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                store.resolveNewChat(displayed) { true }
            }
            assertFalse(opening.isCompleted)
            if (cancel) {
                store.setNewChatDialogOpen(false)
                store.setNewChatDialogOpen(true)
            } else {
                store.updateNewChatUsername("@another")
            }
            store.updateNewChatUsername("@sam_alpha")
            lookup.complete(Unit)
            assertFalse(opening.await())
            assertFalse(store.resolveNewChat(displayed) { true })
            assertNull(store.uiState.value.activeChatId)
            assertTrue(store.uiState.value.newChatDialogOpen)
            assertEquals("@sam_alpha", store.uiState.value.newChatUsername)
        }
        assertTrue(store.resolveNewChat(store.uiState.value) { true })
        assertEquals("user:55", store.uiState.value.activeChatId)
        assertFalse(store.uiState.value.newChatDialogOpen)
        assertEquals("", store.uiState.value.newChatUsername)
    }

    @Test
    fun searchResolveUsernameAndDeclineProposalWorkCorrectly() = runTest {
        val probe = FakeTelegramProbe().apply {
            stage = "Authenticated"
            proposalPending = true
        }
        val client = BinderResidentAgentClient(probe, "tg-test")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()

        assertTrue(store.declinePendingProposal(store.uiState.value.pendingProposal))
        assertTrue(probe.proposalDeclined)
        assertNull(store.uiState.value.pendingProposal)

        store.updateSearchQuery("Dinner")
        store.runSearch()
        assertEquals(1, store.uiState.value.searchResults?.messages?.size)

        assertTrue(store.resolveAndOpenUsername("@sam_alpha", prefillDraft = "Hey Sam"))
        assertEquals("user:55", store.uiState.value.activeChatId)
        assertEquals("Hey Sam", store.uiState.value.composerText)
        assertTrue(probe.sentPayloads.isEmpty())
    }

    @Test
    fun unreachableBrokerSetsUnreachableStateWithoutFakeChats() = runTest {
        val disconnectedProbe = object : VerifiedProbe {
            override val isConnected: Boolean = false
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() {}
        }
        val client = BinderResidentAgentClient(disconnectedProbe, "tg-offline")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))

        store.refreshStatusAndData()
        assertTrue(store.uiState.value.unreachable)
        assertTrue(store.uiState.value.chats.isEmpty())
        assertFalse(store.uiState.value.isSignedIn)
    }

    @Test
    fun receiptResolverReplyLookupAndUnreadCountsWorkCorrectly() {
        val incoming = TelegramMessage(id = 20L, chat = "user:2", dateSec = 1700000200L, text = "Dinner at 7?", out = false)
        val outgoingOlder = TelegramMessage(id = 19L, chat = "user:2", dateSec = 1700000100L, text = "Hey!", out = true)
        val outgoingLatest = TelegramMessage(id = 21L, chat = "user:2", dateSec = 1700000250L, text = "On my way", out = true, replyTo = 20L)
        val explicitRead = TelegramMessage(id = 22L, chat = "user:2", dateSec = 1700000300L, text = "Arrived", out = true, read = true)
        val messages = listOf(outgoingOlder, incoming, outgoingLatest, explicitRead)

        assertEquals(TelegramReceiptState.NONE, TelegramReceiptResolver.resolveForMessage(incoming, null, messages))
        assertEquals(TelegramReceiptState.READ, TelegramReceiptResolver.resolveForMessage(outgoingOlder, null, messages))
        assertEquals(TelegramReceiptState.SENT, TelegramReceiptResolver.resolveForMessage(outgoingLatest, null, messages))
        assertEquals(TelegramReceiptState.READ, TelegramReceiptResolver.resolveForMessage(explicitRead, null, messages))

        val readWatermarkChat = TelegramChat(
            chat = "user:2",
            title = "Alex Rivera",
            unread = 2,
            pinned = true,
            lastMessage = outgoingLatest,
            readOutboxMaxId = 21L,
        )
        assertEquals(TelegramReceiptState.READ, TelegramReceiptResolver.resolveForMessage(outgoingLatest, readWatermarkChat, messages))
        assertEquals(TelegramReceiptState.READ, TelegramReceiptResolver.resolveForChatList(readWatermarkChat))

        val unreadWatermarkChat = readWatermarkChat.copy(readOutboxMaxId = 18L)
        assertEquals(TelegramReceiptState.SENT, TelegramReceiptResolver.resolveForChatList(unreadWatermarkChat))

        val replyTarget = TelegramReceiptResolver.findReplyTarget(messages, outgoingLatest.replyTo)
        assertEquals(20L, replyTarget?.id)
        assertNull(TelegramReceiptResolver.findReplyTarget(messages, 999L))

        val chats = listOf(
            readWatermarkChat,
            TelegramChat(chat = "channel:9", title = "Alpha News", kind = "BroadcastChannel", unread = 0),
            TelegramChat(chat = "group:4", title = "Design", kind = "Supergroup", unread = 5),
        )
        assertEquals(2, TelegramReceiptResolver.unreadChatCount(chats))
        assertTrue(chats[2].isGroupChat)
        assertFalse(chats[0].isGroupChat)

        val parsedChatJson = requireNotNull(
            JsonParser.parseObjectOrNull(
                """{"chat":"user:2","title":"Alex","readOutboxMaxId":25,"lastMessage":{"id":25,"chat":"user:2","date":1700000250,"text":"Hi","out":true,"read":true}}""",
            ),
        )
        val parsedChat = requireNotNull(TelegramApiClient.parseChat(parsedChatJson))
        assertEquals(25L, parsedChat.readOutboxMaxId)
        assertEquals(true, parsedChat.lastMessage?.read)
    }

    @Test
    fun bareAgentOpenSucceedsWhenSignedOutWhileChatUsernameAndSearchRequireAuth() = runTest {
        val probe = FakeTelegramProbe().apply { stage = "NeedsPhone" }
        val client = BinderResidentAgentClient(probe, "tg-signed-out")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()
        assertFalse(store.uiState.value.isSignedIn)

        val bareReplies = mutableListOf<Pair<Boolean, String?>>()
        val bareOpen = VerifiedAgentOpen(
            uri = "alpha://telegram/",
            claimId = "tg-bare",
            ticket = 1,
            nonce = "n-bare",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> bareReplies.add(switched to err) },
        )
        assertTrue(TelegramAgentOpenHandler.apply(store, bareOpen))
        assertEquals(true to null, bareReplies.single())

        val chatReplies = mutableListOf<Pair<Boolean, String?>>()
        val chatOpen = VerifiedAgentOpen(
            uri = "alpha://telegram/chats/user:2",
            claimId = "tg-chat",
            ticket = 2,
            nonce = "n-chat",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> chatReplies.add(switched to err) },
        )
        assertFalse(TelegramAgentOpenHandler.apply(store, chatOpen))
        assertEquals(false to ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY, chatReplies.single())

        val userReplies = mutableListOf<Pair<Boolean, String?>>()
        val userOpen = VerifiedAgentOpen(
            uri = "alpha://telegram/?username=sam_alpha",
            claimId = "tg-user",
            ticket = 3,
            nonce = "n-user",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> userReplies.add(switched to err) },
        )
        assertFalse(TelegramAgentOpenHandler.apply(store, userOpen))
        assertEquals(false to ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY, userReplies.single())
    }

    @Test
    fun signInEndpointsUseExtendedTimeoutWhileStatusAndBackKeepDefaultTimeout() = runTest {
        val probe = FakeTelegramProbe()
        val client = BinderResidentAgentClient(probe, "tg-timeout")
        client.connect()
        val api = TelegramApiClient(client)

        api.getStatus()
        api.submitPhone("+14155550199")
        api.resendCode()
        api.submitCode("12345")
        api.submitPassword("hunter2")
        api.startQrSignIn()
        api.backToPhone()
        api.signOut()

        val byPath = probe.requestTimeouts.toMap()
        assertEquals(AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS, byPath["/api/telegram/account/status"])
        assertEquals(TelegramApiClient.SIGN_IN_TIMEOUT_MS, byPath["/api/telegram/account/sign-in/phone"])
        assertEquals(TelegramApiClient.SIGN_IN_TIMEOUT_MS, byPath["/api/telegram/account/sign-in/resend"])
        assertEquals(TelegramApiClient.SIGN_IN_TIMEOUT_MS, byPath["/api/telegram/account/sign-in/code"])
        assertEquals(TelegramApiClient.SIGN_IN_TIMEOUT_MS, byPath["/api/telegram/account/sign-in/password"])
        assertEquals(TelegramApiClient.SIGN_IN_TIMEOUT_MS, byPath["/api/telegram/account/sign-in/qr"])
        assertEquals(AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS, byPath["/api/telegram/account/sign-in/back"])
        assertEquals(AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS, byPath["/api/telegram/account/sign-out"])
    }

    @Test
    fun countrySwitchStripsPrefixAndUnconfiguredAndExpiredQrAndTroubleMessagesWork() = runTest {
        val statusJson = requireNotNull(
            JsonParser.parseObjectOrNull(
                """{"configured":false,"now":1764750200000,"auth":{"stage":"QrPending","work":"Idle","trouble":"SessionRevoked","qrExpiresAt":1764750100000,"floodUntil":1764750215000},"qrUrl":"tg://login?token=abc"}""",
            ),
        )
        val parsed = TelegramApiClient.parseStatus(statusJson)
        assertFalse(parsed.configured)
        assertEquals(TelegramAuthStage.QR_PENDING, parsed.stage)
        assertTrue(parsed.isQrExpired)
        assertEquals(15L, parsed.floodWaitSeconds)
        assertEquals("Telegram ended this sign-in session. Sign in again.", parsed.troubleMessage())
        assertEquals(TelegramAuthStage.SESSION_EXPIRED, TelegramAuthStage.fromWire("SessionExpired"))
        assertEquals(
            "Could not reach Telegram. Check your connection and try again.",
            parsed.copy(trouble = "Unreachable").troubleMessage(),
        )
        assertEquals(
            "Bot accounts cannot sign in here.",
            parsed.copy(trouble = "BotRefused").troubleMessage(),
        )

        val unconfiguredProbe = object : VerifiedProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame =
                BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"configured":false,"now":1764750200000,"auth":{"stage":"SignedOut","work":"Idle","trouble":"Fine"}}""",
                )
        }
        val unconfiguredClient = BinderResidentAgentClient(unconfiguredProbe, "tg-unconfigured")
        unconfiguredClient.connect()
        val unconfiguredStore = TelegramStore(TelegramApiClient(unconfiguredClient))
        unconfiguredStore.refreshStatusAndData()

        unconfiguredStore.updatePhoneInput("+1 415 555 0199")
        assertEquals("US", unconfiguredStore.uiState.value.selectedCountry.code)
        val uk = TelegramPhoneNormalizer.countries.first { it.code == "GB" }
        unconfiguredStore.selectCountry(uk)
        assertEquals("GB", unconfiguredStore.uiState.value.selectedCountry.code)
        assertEquals("415 555 0199", unconfiguredStore.uiState.value.phoneInput)
        assertEquals("+444155550199", TelegramPhoneNormalizer.normalize(uk.dial, unconfiguredStore.uiState.value.phoneInput))

        assertFalse(unconfiguredStore.submitPhone())
        assertEquals("Telegram sign-in is not set up on this phone.", unconfiguredStore.uiState.value.errorBanner)
        assertFalse(unconfiguredStore.startQrSignIn())
        assertEquals("Telegram sign-in is not set up on this phone.", unconfiguredStore.uiState.value.errorBanner)

        unconfiguredStore.refreshStatusAndData(isBackgroundPoll = true)
        assertEquals("Telegram sign-in is not set up on this phone.", unconfiguredStore.uiState.value.errorBanner)
    }

    @Test
    fun savedMessagesAgentOpenResolvesOwnerSelfPeerWithoutMarkingReadAndRespectsAuthAndDrafts() = runTest {
        val probe = FakeTelegramProbe().apply {
            stage = "Authenticated"
            userId = 7
            historyPage = """{"messages":[{"id":50,"chat":"user:7","date":1700000400,"text":"Saved reminder","out":true}]}"""
        }
        val client = BinderResidentAgentClient(probe, "tg-saved-open")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()

        val replies = mutableListOf<Triple<Boolean, String?, String?>>()
        val savedOpen = VerifiedAgentOpen(
            uri = "alpha://telegram/saved",
            claimId = "tg-saved-1",
            ticket = 1,
            nonce = "n-saved-1",
            payload = """{"view":"Telegram","target":"saved-messages"}""",
            replySink = AgentOpenReplySink { _, switched, resultJson, err ->
                replies.add(Triple(switched, resultJson, err))
            },
        )
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.historyGate = gate
        var current = true
        val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            store.openSavedMessagesForAgent { current }
        }
        assertTrue(store.uiState.value.loadingMessages)
        assertFalse(requireNotNull(store.uiState.value.activeChat).canPost)
        current = false
        gate.complete(Unit)
        assertFalse(pending.await())
        assertFalse(requireNotNull(store.uiState.value.activeChat).canPost)
        assertTrue(TelegramAgentOpenHandler.apply(store, savedOpen))
        assertEquals(Triple(true, """{"view":"telegram","target":"saved-messages"}""", null), replies.single())
        assertEquals("user:7", store.uiState.value.activeChatId)
        assertEquals("user:7", store.uiState.value.loadedChatId)
        val active = requireNotNull(store.uiState.value.activeChat)
        assertTrue(store.uiState.value.isSavedMessages(active))
        assertEquals(TELEGRAM_SAVED_LABEL, active.title)
        assertTrue(active.canPost)
        assertTrue(probe.readCalls.isEmpty())

        store.openChat("user:7", markAsRead = false)
        assertFalse(requireNotNull(store.uiState.value.activeChat).canPost)
        assertTrue(probe.sentPayloads.isEmpty())
        store.updateComposer("Unsent personal note")
        val draftReplies = mutableListOf<Pair<Boolean, String?>>()
        val blockedOpen = VerifiedAgentOpen(
            uri = "alpha://telegram/saved-messages",
            claimId = "tg-saved-2",
            ticket = 2,
            nonce = "n-saved-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> draftReplies.add(switched to err) },
        )
        assertFalse(TelegramAgentOpenHandler.apply(store, blockedOpen))
        assertEquals(false to ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY, draftReplies.single())
        assertEquals("Unsent personal note", store.uiState.value.composerText)

        val signedOutProbe = FakeTelegramProbe().apply { stage = "NeedsPhone" }
        val signedOutClient = BinderResidentAgentClient(signedOutProbe, "tg-saved-out")
        signedOutClient.connect()
        val signedOutStore = TelegramStore(TelegramApiClient(signedOutClient))
        signedOutStore.refreshStatusAndData()
        val signedOutReplies = mutableListOf<Pair<Boolean, String?>>()
        val signedOutOpen = VerifiedAgentOpen(
            uri = "alpha://telegram/saved",
            claimId = "tg-saved-3",
            ticket = 3,
            nonce = "n-saved-3",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> signedOutReplies.add(switched to err) },
        )
        assertFalse(TelegramAgentOpenHandler.apply(signedOutStore, signedOutOpen))
        assertEquals(false to ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY, signedOutReplies.single())
    }
}

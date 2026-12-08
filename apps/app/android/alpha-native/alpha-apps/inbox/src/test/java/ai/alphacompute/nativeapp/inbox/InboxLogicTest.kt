package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxLogicTest {

    private class FakeCloudProbe(
        override val isConnected: Boolean = true,
        private val responder: (CloudRequestFrame) -> CloudResponseFrame?,
    ) : InboxCloudProbe {
        val requests = mutableListOf<CloudRequestFrame>()

        override fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit): Boolean = isConnected
        override fun disconnect() = Unit

        override suspend fun cloudRequest(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame? {
            requests += frame
            return responder(frame)
        }
    }

    @Test
    fun mailtoIntentParserDecodesRecipientsSubjectCcAndBody() {
        val draft = MailtoIntentParser.parse(
            "mailto:jordan@example.com,maya@example.com?subject=Term%20Sheet&cc=sam@example.com&body=See%20attached",
        )
        assertNotNull(draft)
        assertEquals("jordan@example.com,maya@example.com", draft!!.toText)
        assertEquals("sam@example.com", draft.ccText)
        assertEquals("Term Sheet", draft.subject)
        assertEquals("See attached", draft.bodyText)
        assertNull(MailtoIntentParser.parse("https://example.com"))
    }

    @Test
    fun mailTextUtilsParsesAddressesQueriesAndStripsHtmlSafely() {
        assertEquals("Jordan Park", MailTextUtils.senderDisplayName("Jordan Park <jordan@northpoint.example>"))
        assertEquals("jordan@northpoint.example", MailTextUtils.extractEmailAddress("Jordan Park <jordan@northpoint.example>"))
        assertEquals(
            listOf("a@example.com", "b@example.com"),
            MailTextUtils.parseAddressList("Alice <a@example.com>, b@example.com; invalid"),
        )
        assertEquals(
            "in:inbox is:unread invoice",
            MailTextUtils.buildSearchQuery(MailFolder.INBOX, "invoice", unreadOnly = true),
        )
        val stripped = MailTextUtils.stripHtmlToPlainText(
            "<html><head><style>body{color:red}</style></head><body><p>Hello &amp; welcome</p><br/><script>alert(1)</script><p>Line 2</p></body></html>",
        )
        assertEquals("Hello & welcome\n\nLine 2", stripped)
    }

    @Test
    fun unlinkedAccountShowsConnectPromptWithoutFakeMail() = runTest {
        val probe = FakeCloudProbe { frame ->
            when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> CloudResponseFrame(frame.callId, 200, "[]")
                AlphaCloudBrokerContract.PATH_GOOGLE_CONNECT -> CloudResponseFrame(
                    frame.callId,
                    200,
                    """{"authUrl":"https://accounts.google.com/o/oauth2/v2/auth?state=abc"}""",
                )
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertTrue(store.refreshAll())
        assertEquals(InboxConnectionStatus.UNLINKED, store.uiState.value.connectionStatus)
        assertTrue(store.uiState.value.messages.isEmpty())

        val authUrl = store.startGoogleConnect()
        assertEquals("https://accounts.google.com/o/oauth2/v2/auth?state=abc", authUrl)
        assertEquals(authUrl, store.uiState.value.pendingAuthUrl)
    }

    @Test
    fun connectedAccountLoadsSearchThreadRelabelsAndSendsTwoPhase() = runTest {
        val probe = FakeCloudProbe { frame ->
            when {
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> CloudResponseFrame(
                    frame.callId,
                    200,
                    """
                        [
                          {
                            "connected": true,
                            "connectionId": "grant-1",
                            "identity": {"email": "you@gmail.example"},
                            "grantedCapabilities": ["google.gmail.triage","google.gmail.manage","google.gmail.send"],
                            "linkedAt": "2026-12-01T00:00:00Z"
                          }
                        ]
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> CloudResponseFrame(
                    frame.callId,
                    200,
                    """
                        {
                          "messages": [
                            {
                              "id": "g1",
                              "threadId": "t1",
                              "subject": "Revised term sheet",
                              "from": "Jordan Park <jordan@northpoint.example>",
                              "to": ["you@gmail.example"],
                              "cc": ["counsel@northpoint.example"],
                              "snippet": "Attached is the revised term sheet.",
                              "receivedAt": "2026-12-08T13:12:00Z",
                              "labels": ["INBOX","UNREAD"],
                              "isUnread": true,
                              "hasAttachments": true,
                              "metadata": {"historyId": "101"}
                            }
                          ],
                          "nextPageToken": "p25",
                          "mailboxHistoryId": "500"
                        }
                    """.trimIndent(),
                )
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_THREAD -> CloudResponseFrame(
                    frame.callId,
                    200,
                    """
                        {
                          "version": 1,
                          "threadId": "t1",
                          "historyId": "500",
                          "messages": [
                            {
                              "message": {
                                "id": "g1",
                                "threadId": "t1",
                                "subject": "Revised term sheet",
                                "from": "Jordan Park <jordan@northpoint.example>",
                                "to": ["you@gmail.example"],
                                "cc": ["counsel@northpoint.example"],
                                "snippet": "Attached is the revised term sheet.",
                                "receivedAt": "2026-12-08T13:12:00Z",
                                "labels": ["INBOX","UNREAD"],
                                "isUnread": true,
                                "metadata": {"historyId": "101"}
                              },
                              "bodyText": "Hi,\n\nAttached is the revised term sheet.",
                              "bodyHtml": null,
                              "attachments": [
                                {"partId":"1","name":"Term sheet v3.pdf","mimeType":"application/pdf","size":212000}
                              ]
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                frame.method == "POST" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS -> {
                    val reqId = Regex(""""requestId":"([^"]+)"""").find(frame.bodyJson.orEmpty())!!.groupValues[1]
                    val kind = Regex(""""kind":"([^"]+)"""").find(frame.bodyJson.orEmpty())!!.groupValues[1]
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """{"version":1,"receipt":{"requestId":"$reqId","kind":"$kind","reviewDigest":"abc123","state":"prepared"}}""",
                    )
                }
                frame.method == "POST" && frame.path.startsWith(AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS) && frame.path.endsWith("/dispatch") -> {
                    val reqId = Regex(""""requestId":"([^"]+)"""").find(frame.bodyJson.orEmpty())!!.groupValues[1]
                    val kind = Regex(""""kind":"([^"]+)"""").find(frame.bodyJson.orEmpty())!!.groupValues[1]
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """{"version":1,"receipt":{"requestId":"$reqId","kind":"$kind","reviewDigest":"abc123","state":"succeeded"}}""",
                    )
                }
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val cache = InMemoryInboxCachePersistence()
        val store = InboxStore(InboxCloudClient(probe), cache)

        assertTrue(store.refreshAll())
        assertEquals(InboxConnectionStatus.CONNECTED, store.uiState.value.connectionStatus)
        assertEquals(1, store.uiState.value.messages.size)
        assertEquals(1, store.uiState.value.unreadCount)
        assertEquals("p25", store.uiState.value.nextPageToken)

        assertTrue(store.openMessage("g1"))
        assertEquals(1, store.uiState.value.threadMessages.size)
        assertEquals("Term sheet v3.pdf", store.uiState.value.threadMessages.single().attachments.single().name)
        assertFalse(store.uiState.value.messages.single().isUnread)

        assertTrue(store.toggleStar("g1"))
        assertTrue(store.uiState.value.messages.single().isStarred)

        store.openReply(store.uiState.value.messages.single(), replyAll = true)
        assertEquals(ComposeMode.REPLY_ALL, store.uiState.value.composeDraft?.mode)
        assertEquals("Re: Revised term sheet", store.uiState.value.composeDraft?.subject)
        assertEquals("counsel@northpoint.example", store.uiState.value.composeDraft?.ccText)
        store.updateComposeDraft { it.copy(bodyText = "Looks good to send.") }
        assertTrue(store.sendCurrentDraft())
        assertNull(store.uiState.value.composeDraft)

        assertTrue(store.archiveMessage("g1"))
        assertTrue(store.uiState.value.messages.isEmpty())
        assertTrue(probe.requests.any { it.path.endsWith("/dispatch") && it.bodyJson!!.contains("\"kind\":\"send\"") })
        assertTrue(probe.requests.any { it.path.endsWith("/dispatch") && it.bodyJson!!.contains("\"kind\":\"archive\"") })
    }

    @Test
    fun offlineCacheLoadsPreviouslyFetchedMailAndBodiesWhenBrokerAbsent() = runTest {
        val cache = InMemoryInboxCachePersistence()
        val account = GoogleMailAccount("grant-1", "you@gmail.example", true, listOf("google.gmail.triage"))
        val summary = MailSummary(
            id = "g7",
            threadId = "t7",
            subject = "Trip to Portland",
            from = "Alaska Airlines <trips@alaskaair.example>",
            to = listOf("you@gmail.example"),
            snippet = "SFO to PDX, Seat 7A.",
            receivedAt = "2026-12-07T18:30:00Z",
            labels = listOf("INBOX"),
            isUnread = false,
            isStarred = false,
            historyId = "107",
        )
        cache.saveAccounts(listOf(account))
        cache.saveFolderMessages("grant-1", MailFolder.INBOX, listOf(summary))
        cache.saveMessageBody("grant-1", "g7", "Full boarding details: SFO to PDX, Seat 7A.", emptyList())

        val offlineProbe = FakeCloudProbe(isConnected = false) { null }
        val store = InboxStore(InboxCloudClient(offlineProbe), cache)
        assertEquals(InboxConnectionStatus.OFFLINE_CACHE, store.uiState.value.connectionStatus)
        assertEquals(1, store.uiState.value.messages.size)

        assertFalse(store.openMessage("g7"))
        assertEquals("Full boarding details: SFO to PDX, Seat 7A.", store.uiState.value.threadMessages.single().bodyText)
    }

    @Test
    fun screenActionsContextAndAgentOpenSupportComposeAndSearch() = runTest {
        val probe = FakeCloudProbe(isConnected = false) { null }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        val assistant = Any()
        val actions = ScreenActions<Any, InboxScreenFrame>(store::inboxScreenSurface)
        val frames = InboxScreenFrames()
        fun frame() = frames.capture(store.uiState.value)

        val offer = requireNotNull(actions.offer(assistant, frame()))
        val searchField = offer.targets.single { it.label == INBOX_SEARCH_LABEL }
        assertTrue(actions.perform(assistant, frame(), searchField.id, ScreenInput.Fill("invoice")) == true)
        assertEquals("invoice", store.uiState.value.searchQuery)

        val nextOffer = requireNotNull(actions.offer(assistant, frame()))
        val composeBtn = nextOffer.targets.single { it.label == "Compose" }
        assertTrue(actions.perform(assistant, frame(), composeBtn.id, ScreenInput.Press) == true)
        assertNotNull(store.uiState.value.composeDraft)

        val ctx = InboxContextBuilder.fromState(store.uiState.value)
        assertEquals("inbox", ctx.view)
        assertEquals("inbox-compose", ctx.screen)

        var openedMsg: String? = null
        var replied = false
        val verified = VerifiedAgentOpen(
            uri = "alpha://inbox/message/g99",
            claimId = "c-2",
            ticket = 2,
            nonce = "n-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, _ -> replied = switched },
        )
        assertTrue(InboxAgentOpenHandler.apply(store, verified) { openedMsg = it })
        assertTrue(replied)
        assertEquals("g99", openedMsg)
    }
}

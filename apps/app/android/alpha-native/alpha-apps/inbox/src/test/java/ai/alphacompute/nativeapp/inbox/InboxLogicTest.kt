package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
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

    @Test
    fun remoteImageParserExtractsSafeHttpsAndBlocksUnsafeOrTrackingImages() {
        val html = """
            <div>
              <img src="https://cdn.example.com/banner.jpg?w=800&amp;q=80" alt="Trip &amp; Hotel" width="600" height="300" />
              <img src='https://cdn.example.com/banner.jpg?w=800&amp;q=80' alt="Duplicate" />
              <img src="https://media.example.org/photo.webp" alt="Boardwalk" />
              <img src="https://tracker.example.com/open.gif" width="1" height="1" />
              <img src="https://tracker.example.com/pixel.png" style="display:none;width:20px" />
              <img src="https://tracker.example.com/tiny.png" style="height: 1px" />
              <img src="http://cdn.example.com/insecure.jpg" />
              <img src="data:image/png;base64,AAAA" />
              <img src="javascript:alert(1)" />
              <img src="cid:inline-part-1" />
              <img src="https://user:pass@cdn.example.com/secret.png" />
              <img src="https://cdn.example.com:8443/custom-port.png" />
              <img src="https://localhost/a.png" />
              <img src="https://127.0.0.1/a.png" />
              <img src="https://10.0.0.5/a.png" />
              <img src="https://172.16.0.1/a.png" />
              <img src="https://192.168.1.10/a.png" />
              <img src="https://169.254.169.254/latest/meta-data" />
              <img src="https://100.64.0.1/a.png" />
              <img src="https://[::1]/a.png" />
              <img src="https://[fe80::1]/a.png" />
              <img src="https://[fc00::1]/a.png" />
              <img src="https://printer.local/a.png" />
              <img src="https://metadata.google.internal/a.png" />
            </div>
        """.trimIndent()

        val images = MailRemoteImageParser.extractRemoteImages(html)
        assertEquals(2, images.size)
        assertEquals("https://cdn.example.com/banner.jpg?w=800&q=80", images[0].url)
        assertEquals("Trip & Hotel", images[0].altText)
        assertEquals("https://media.example.org/photo.webp", images[1].url)
        assertEquals("Boardwalk", images[1].altText)

        val manyHtml = (1..12).joinToString("") { idx ->
            """<img src="https://cdn.example.com/img-$idx.png" width="400" />"""
        }
        assertEquals(MailRemoteImageParser.MAX_IMAGES_PER_MESSAGE, MailRemoteImageParser.extractRemoteImages(manyHtml).size)
        assertTrue(MailRemoteImageParser.extractRemoteImages(null).isEmpty())
    }

    // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
    @Test
    fun showImagesIsPerMessageUnsavedAndNeverOfferedForASavedCopy() = runTest {
        assertTrue(InboxRemoteImageFetcher.isAllowedRasterMime("image/png"))
        assertTrue(InboxRemoteImageFetcher.isAllowedRasterMime("image/webp"))
        assertFalse(InboxRemoteImageFetcher.isAllowedRasterMime("image/svg+xml"))
        assertFalse(InboxRemoteImageFetcher.isAllowedRasterMime("text/html"))

        assertTrue(AlphaShareChoices.imagesAllowed("""{"askFirst":false,"images":true,"shares":[]}"""))
        assertFalse(AlphaShareChoices.imagesAllowed("""{"askFirst":true,"images":false,"shares":[]}"""))
        assertFalse(AlphaShareChoices.imagesAllowed("not json"))
        assertTrue(AlphaShareChoices.imagesAllowed(null))

        val html = """<p>Weekly digest</p><img src="https://cdn.alpha.example/hero.png" alt="Hero" />"""
        val cache = InMemoryInboxCachePersistence()
        val summary = MailSummary(
            id = "g8",
            threadId = "t8",
            subject = "Newsletter",
            from = "Alpha Weekly <news@alpha.example>",
            to = listOf("you@gmail.example"),
            snippet = "Weekly digest",
            receivedAt = "2026-12-09T12:00:00Z",
            labels = listOf("INBOX"),
            isUnread = false,
            isStarred = false,
        )
        cache.saveAccounts(listOf(GoogleMailAccount("grant-1", "you@gmail.example", true, listOf("google.gmail.triage"))))
        cache.saveFolderMessages("grant-1", MailFolder.INBOX, listOf(summary))
        val gmail = FakeCloudProbe { frame ->
            if (frame.path != AlphaCloudBrokerContract.PATH_GMAIL_THREAD) return@FakeCloudProbe CloudResponseFrame(frame.callId, 404, "{}")
            CloudResponseFrame(
                frame.callId,
                200,
                """
                    {"version":1,"threadId":"t8","historyId":"1","messages":[{"message":{"id":"g8","threadId":"t8",
                     "subject":"Newsletter","from":"Alpha Weekly <news@alpha.example>","to":["you@gmail.example"],
                     "snippet":"Weekly digest","receivedAt":"2026-12-09T12:00:00Z","labels":["INBOX"],"isUnread":false,
                     "metadata":{"historyId":"1"}},"bodyText":"Weekly digest",
                     "bodyHtml":"<p>Weekly digest</p><img src=\"https://cdn.alpha.example/hero.png\" alt=\"Hero\" />",
                     "attachments":[]}]}
                """.trimIndent(),
            )
        }
        val store = InboxStore(InboxCloudClient(gmail), cache)
        assertFalse(store.uiState.value.loadRemoteImages)

        assertTrue(store.openMessage("g8"))
        assertEquals(html, store.uiState.value.threadMessages.single().bodyHtml)
        assertTrue(store.uiState.value.shownImageMessageIds.isEmpty())

        store.showImages("g8")
        assertEquals(setOf("g8"), store.uiState.value.shownImageMessageIds)
        assertFalse(store.uiState.value.loadRemoteImages)

        store.closeMessage()
        assertTrue(store.uiState.value.shownImageMessageIds.isEmpty())

        val offline = InboxStore(InboxCloudClient(FakeCloudProbe(isConnected = false) { null }), cache)
        offline.readSettingsImages(true)
        assertFalse(offline.openMessage("g8"))
        val savedCopy = offline.uiState.value.threadMessages.single()
        assertEquals("Weekly digest", savedCopy.bodyText)
        assertNull(savedCopy.bodyHtml)
        assertTrue(MailRemoteImageParser.extractRemoteImages(savedCopy.bodyHtml).isEmpty())
        offline.showImages("g8")
        assertTrue(offline.uiState.value.shownImageMessageIds.isEmpty())
    }

    @Test
    fun googleConnectInitiateRequestsAllGmailAndCalendarCapabilitiesWithReturnRedirect() {
        val body = InboxJsonCodec.encodeConnectInitiateBody("state-42")
        for (capability in listOf(
            "google.basic_identity",
            "google.calendar.read",
            "google.calendar.write",
            "google.gmail.triage",
            "google.gmail.mailbox",
            "google.gmail.manage",
            "google.gmail.drafts",
            "google.gmail.send",
        )) {
            assertTrue(body.contains("\"$capability\""))
        }
        assertTrue(body.contains("\"redirectUrl\":\"https://cloud.alphaphone.dev/alphaphone/connect/return?state=state-42\""))
        assertEquals("ai.alphacompute.os.settings", InboxActivity.OS_SETTINGS_PACKAGE)
        assertEquals("ai.alphacompute.os.settings.OPEN", InboxActivity.ACTION_OS_SETTINGS_OPEN)
        assertEquals("account", InboxActivity.OS_SETTINGS_ROUTE_ACCOUNT)
    }

    @Test
    fun decodeHtmlEntitiesDecodesNamedDecimalAndHexGmailEntities() {
        assertEquals(
            "Google Cloud Platform & APIs",
            MailTextUtils.decodeHtmlEntities("Google Cloud Platform &amp; APIs"),
        )
        assertEquals(
            "Don't miss \"Alpha\" <v2> today",
            MailTextUtils.decodeHtmlEntities("Don&#39;t miss &quot;Alpha&quot; &lt;v2&gt;&nbsp;today"),
        )
        assertEquals(
            "It's live",
            MailTextUtils.decodeHtmlEntities("It&#x27;s live"),
        )
        assertEquals(
            "Literal &lt;tag&gt;",
            MailTextUtils.decodeHtmlEntities("Literal &amp;lt;tag&amp;gt;"),
        )
    }

    @Test
    fun secondComposePreservesUnsavedDraftUntilConfirmed() {
        val store = InboxStore(InboxCloudClient(FakeCloudProbe { CloudResponseFrame(it.callId, 200, "{}") }), InMemoryInboxCachePersistence())

        var firstReply: String? = null
        val firstOpen = VerifiedAgentOpen(
            uri = "alpha://inbox/compose?to=alice%40example.com&subject=Dinner&body=At+7pm",
            claimId = "c-10",
            ticket = 10,
            nonce = "n-10",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, body, _ ->
                assertTrue(switched)
                firstReply = body
            },
        )
        assertTrue(InboxAgentOpenHandler.apply(store, firstOpen) {})
        assertEquals("""{"screen":"inbox-compose"}""", firstReply)
        store.updateComposeDraft { it.copy(bodyText = "At 7pm sharp at the cafe") }

        var secondReply: String? = null
        val secondOpen = VerifiedAgentOpen(
            uri = "alpha://inbox/compose?to=bob%40example.com&subject=Standup&body=Tomorrow",
            claimId = "c-11",
            ticket = 11,
            nonce = "n-11",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, body, _ ->
                assertTrue(switched)
                secondReply = body
            },
        )
        assertTrue(InboxAgentOpenHandler.apply(store, secondOpen) {})
        assertEquals("""{"screen":"inbox-compose","preservedDraft":true}""", secondReply)

        val preserved = requireNotNull(store.uiState.value.composeDraft)
        assertEquals("alice@example.com", preserved.toText)
        assertEquals("Dinner", preserved.subject)
        assertEquals("At 7pm sharp at the cafe", preserved.bodyText)

        val pending = requireNotNull(store.uiState.value.pendingComposeDraft)
        assertEquals("bob@example.com", pending.toText)
        assertEquals("Standup", pending.subject)
        assertEquals("Tomorrow", pending.bodyText)
        assertNotNull(store.uiState.value.statusNotice)

        store.dismissPendingComposeDraft()
        assertNull(store.uiState.value.pendingComposeDraft)
        assertEquals("alice@example.com", store.uiState.value.composeDraft?.toText)

        assertFalse(store.openCompose())
        assertEquals("alice@example.com", store.uiState.value.composeDraft?.toText)
        assertNull(store.uiState.value.pendingComposeDraft)

        assertFalse(store.openCompose(pending))
        assertEquals(pending, store.uiState.value.pendingComposeDraft)
        assertTrue(store.confirmReplaceComposeDraft())
        assertEquals("bob@example.com", store.uiState.value.composeDraft?.toText)
        assertEquals("Standup", store.uiState.value.composeDraft?.subject)
        assertNull(store.uiState.value.pendingComposeDraft)

        store.closeCompose()
        assertTrue(store.openCompose())
        assertTrue(
            store.openCompose(
                ComposeDraft(
                    mode = ComposeMode.COMPOSE,
                    toText = "carol@example.com",
                    subject = "Notes",
                    bodyText = "Attached",
                ),
            ),
        )
        assertEquals("carol@example.com", store.uiState.value.composeDraft?.toText)
        assertNull(store.uiState.value.pendingComposeDraft)
    }
}

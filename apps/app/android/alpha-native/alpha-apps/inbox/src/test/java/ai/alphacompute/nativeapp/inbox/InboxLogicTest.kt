package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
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

class InboxLogicTest {

    private class FakeCloudProbe(
        override val isConnected: Boolean = true,
        private val responder: suspend (CloudRequestFrame) -> CloudResponseFrame?,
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
    fun notificationSelectsItsExactGrantAndMessageEvenOutsideTheLoadedList() = runTest {
        val key = "1478b1e8-10d9-4ab2-aa42-0d6bef545961"
        val reply = org.json.JSONObject().put("token", key).put("question", true)
            .put("grantId", "grant-1").put("threadId", "t1").put("messageId", "g1")
        val tap = requireNotNull(InboxNotice.parse(reply))
        assertNull(InboxNotice.parse(reply.put("question", "true")))
        assertNull(InboxNotice.parse(reply.put("question", true).put("messageId", "invalid/path")))
        assertFalse(InboxNotice.validReceipt("not-a-ticket"))
        val probe = FakeCloudProbe { frame ->
            val data = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> """[
                    {"connected":true,"connectionId":"grant-1","identity":{"email":"reader@example.org"},
                     "grantedCapabilities":["google.gmail.triage"]}
                ]"""
                AlphaCloudBrokerContract.PATH_GMAIL_THREAD -> """{"threadId":"t1","messages":[
                    {"message":{"id":"g1","threadId":"t1","subject":"Trip","from":"Sender","to":["owner@example.org"],
                    "metadata":{"historyId":"19"}},"bodyText":"Read me"}
                ]}"""
                else -> return@FakeCloudProbe null
            }
            CloudResponseFrame(frame.callId, 200, data)
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertNull(store.openNotice(tap.copy(accountId = "another")) { true })
        assertNull(store.openNotice(tap.copy(messageId = "another")) { true })
        assertNull(store.openNotice(tap.copy(threadId = "another")) { true })
        var reads = 0
        assertNull(store.openNotice(tap) { ++reads < 3 })
        assertNull(store.uiState.value.selectedMessageId)
        val opened = requireNotNull(store.openNotice(tap) { true })
        assertEquals("g1", store.uiState.value.selectedMessageId)
        val review = requireNotNull(store.reviewMessage(opened))
        assertTrue(tap.matches(review))
        assertFalse(tap.copy(question = false).matches(review))
        assertFalse(tap.copy(accountId = "another").matches(review))
        assertTrue(store.recheckMessage(review))
        store.openCompose(ComposeDraft(subject = "Unsent"))
        assertNull(store.openNotice(tap) { true })
        assertEquals("Unsent", store.uiState.value.composeDraft?.subject)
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

    // spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"
    @Test
    fun changingAccountsRetiresOldListsThreadsDraftsAndUndispatchedMail() = runTest {
        val cache = InMemoryInboxCachePersistence()
        val list = CompletableDeferred<Unit>()
        val thread = CompletableDeferred<Unit>()
        val prepare = CompletableDeferred<Unit>()
        var slow = false
        var revoke = false
        val probe = FakeCloudProbe { frame ->
            val grant = frame.queryParams["grantId"]
            val body = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> {
                    if (revoke) return@FakeCloudProbe CloudResponseFrame(frame.callId, 401, "{}")
                    """[{"connected":true,"connectionId":"a","grantedCapabilities":["google.gmail.triage","google.gmail.send"]},
                        {"connected":true,"connectionId":"b","grantedCapabilities":["google.gmail.triage"]},
                        {"connected":true,"connectionId":"no-read","grantedCapabilities":["google.gmail.send"]}]"""
                }
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> {
                    if (slow && grant == "a") list.await()
                    """{"messages":[{"id":"$grant","subject":"$grant"}]}"""
                }
                AlphaCloudBrokerContract.PATH_GMAIL_THREAD -> {
                    thread.await()
                    """{"messages":[{"message":{"id":"a"},"bodyText":"Private mail"}]}"""
                }
                AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS -> {
                    prepare.await()
                    val id = Regex(""""requestId":"([^"]+)"""").find(frame.bodyJson.orEmpty())!!.groupValues[1]
                    """{"receipt":{"requestId":"$id","kind":"send","reviewDigest":"digest","state":"prepared"}}"""
                }
                else -> error("Unexpected dispatch: ${frame.path}")
            }
            CloudResponseFrame(frame.callId, 200, body)
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        assertTrue(store.refreshAll())
        assertEquals(listOf("a", "b"), store.uiState.value.accounts.map { it.connectionId })
        slow = true
        val reading = async(start = CoroutineStart.UNDISPATCHED) { store.openMessage("a") }
        val searching = async(start = CoroutineStart.UNDISPATCHED) { store.refreshFolderList() }
        store.openCompose(ComposeDraft(toText = "a@example.org", bodyText = "From A"))
        val sending = async(start = CoroutineStart.UNDISPATCHED) { store.sendCurrentDraft() }
        assertFalse(store.sendCurrentDraft())
        store.selectAccount("b")
        assertNull(store.uiState.value.composeDraft)
        val newDraft = ComposeDraft(toText = "b@example.org", bodyText = "From B")
        store.openCompose(newDraft)
        assertFalse(store.sendCurrentDraft())
        assertFalse(store.archiveMessage("b"))
        list.complete(Unit)
        thread.complete(Unit)
        prepare.complete(Unit)
        assertFalse(reading.await())
        assertFalse(searching.await())
        assertFalse(sending.await())
        assertEquals("b", store.uiState.value.messages.single().id)
        assertEquals(newDraft, store.uiState.value.composeDraft)
        assertTrue(store.uiState.value.threadMessages.isEmpty())
        assertNull(cache.loadMessageBody("a", "a"))
        assertEquals(1, probe.requests.count { it.method == "POST" })
        revoke = true
        assertFalse(store.refreshAll())
        assertTrue(store.uiState.value.messages.isEmpty())
        assertNull(store.uiState.value.composeDraft)
        assertNull(store.uiState.value.activeAccount)
        assertTrue(cache.loadAccounts().isEmpty())
        assertTrue(cache.loadFolderMessages("b", MailFolder.INBOX).isEmpty())
    }

    // spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"
    @Test
    fun changingGrantsRetiresDraftDownloadsAndOptimisticRemovals() = runTest {
        val wait = CompletableDeferred<Unit>()
        val sink = object : InboxAttachmentSink {
            override suspend fun saveToDownloads(fileName: String, mimeType: String, bytes: ByteArray): AttachmentSaveResult =
                error("A stale download must not be written")
        }
        val probe = FakeCloudProbe { frame ->
            val grant = frame.queryParams["grantId"]
            val body = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    """[{"connected":true,"connectionId":"a","grantedCapabilities":["google.gmail.manage","google.gmail.drafts"]},
                        {"connected":true,"connectionId":"b","grantedCapabilities":["google.gmail.manage","google.gmail.drafts"]}]"""
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> """{"messages":[{"id":"$grant","subject":"$grant"}]}"""
                AlphaCloudBrokerContract.PATH_GMAIL_DRAFTS -> """{"drafts":[{"draftId":"d-$grant","messageId":"m-$grant"}]}"""
                AlphaCloudBrokerContract.PATH_GMAIL_DRAFT -> {
                    wait.await()
                    """{"id":"d-a","providerDigest":"a","content":{"bodyText":"private"}}"""
                }
                AlphaCloudBrokerContract.PATH_GMAIL_ATTACHMENT -> {
                    wait.await()
                    """{"partId":"p","size":4,"dataBase64":"dGVzdA=="}"""
                }
                AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS -> {
                    wait.await()
                    val id = Regex(""""requestId":"([^"]+)"""").find(frame.bodyJson.orEmpty())!!.groupValues[1]
                    """{"receipt":{"requestId":"$id","kind":"archive","reviewDigest":"digest","state":"prepared"}}"""
                }
                else -> error("Unexpected dispatch: ${frame.path}")
            }
            CloudResponseFrame(frame.callId, 200, body)
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence(), attachmentSink = sink)
        assertTrue(store.refreshAll())
        val download = async(start = CoroutineStart.UNDISPATCHED) {
            store.downloadAttachment("a", MailAttachment("p", "a.txt", "text/plain", 4))
        }
        val archive = async(start = CoroutineStart.UNDISPATCHED) { store.archiveMessage("a") }
        assertTrue(store.uiState.value.messages.isEmpty())
        store.selectAccount("b")
        store.selectAccount("a")
        store.selectFolder(MailFolder.DRAFTS)
        val draft = async(start = CoroutineStart.UNDISPATCHED) { store.openMessage("m-a") }
        assertTrue(store.uiState.value.isOperating)
        store.selectAccount("b")
        wait.complete(Unit)
        assertFalse(download.await())
        assertFalse(archive.await())
        assertFalse(draft.await())
        assertFalse(store.uiState.value.isOperating)
        assertNull(store.uiState.value.pendingUndo)
        assertNull(store.uiState.value.composeDraft)
        assertNull(store.uiState.value.downloadingAttachmentKey)
        assertEquals("m-b", store.uiState.value.messages.single().id)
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
    fun refreshedMailboxKeepsUnsentTextAndExternalNavigationCannotOverwriteIt() = runTest {
        var grant = "a"
        val probe = FakeCloudProbe { frame ->
            val body = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    """[{"connected":true,"connectionId":"$grant","grantedCapabilities":["google.gmail.triage","google.gmail.send"]}]"""
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> """{"messages":[]}"""
                else -> error("No send or mutation expected")
            }
            CloudResponseFrame(frame.callId, 200, body)
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        store.refreshAll()
        val draft = ComposeDraft(toText = "friend@example.org", bodyText = "Not ready")
        store.openCompose(draft)
        store.refreshAll()
        assertTrue(store.uiState.value.composeDraft === draft)
        assertFalse(store.acceptsExternalNavigation())
        for (route in listOf("message/other", "compose?body=Replace", "search?q=other")) {
            var refused = false
            val request = VerifiedAgentOpen("alpha://inbox/$route", "c", 1, "n", null) { _, switched, _, _ ->
                refused = !switched
            }
            assertFalse(InboxAgentOpenHandler.apply(store, request) { error("No navigation expected") })
            assertTrue(refused)
            assertTrue(store.uiState.value.composeDraft === draft)
        }
        grant = "b"
        store.refreshAll()
        assertNull(store.uiState.value.composeDraft)
        assertTrue(store.acceptsExternalNavigation())
        assertTrue(probe.requests.none { it.method == "POST" })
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

        val message = store.uiState.value.threadMessages.single()
        assertFalse(store.uiState.value.canLoadMessageImages(message))
        store.showImages("g8")
        assertEquals(setOf("g8"), store.uiState.value.shownImageMessageIds)
        assertTrue(store.uiState.value.canLoadMessageImages(message))
        assertFalse(store.uiState.value.loadRemoteImages)
        store.readSettingsImages(true)
        store.showImages("g8")
        assertTrue(store.uiState.value.shownImageMessageIds.isEmpty())
        store.readSettingsImages(false)
        assertFalse(store.uiState.value.canLoadMessageImages(message))

        store.closeMessage()
        assertTrue(store.uiState.value.shownImageMessageIds.isEmpty())

        val offline = InboxStore(InboxCloudClient(FakeCloudProbe(isConnected = false) { null }), cache)
        offline.readSettingsImages(true)
        assertFalse(offline.openMessage("g8"))
        val savedCopy = offline.uiState.value.threadMessages.single()
        assertEquals("Weekly digest", savedCopy.bodyText)
        assertNull(savedCopy.bodyHtml)
        assertTrue(MailRemoteImageParser.extractRemoteImages(savedCopy.bodyHtml).isEmpty())
        assertFalse(offline.uiState.value.canLoadMessageImages(savedCopy))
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
}

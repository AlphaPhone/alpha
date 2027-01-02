package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal val mailReviewDigest = "a".repeat(64)

internal fun mailReceipt(id: String, kind: String, state: String, digest: String = mailReviewDigest, review: String = ""): String {
    val provider = if (state == "succeeded") "{}" else "null"
    return """{"version":1,"providerExactlyOnce":false,"receipt":{"requestId":"$id","kind":"$kind",
        "reviewDigest":"$digest","state":"$state","providerResult":$provider,"rejectionCode":null}$review}"""
}

internal fun CloudRequestFrame.mailOperationId(): String {
    val json = org.json.JSONObject(requireNotNull(bodyJson))
    val preparing = path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS
    val keys = setOf("grantId", "proposal", if (preparing) "requestId" else "reviewDigest")
    assertEquals(keys, json.keys().asSequence().toSet())
    val id = if (preparing) json.getString("requestId") else path.removeSuffix("/dispatch").substringAfterLast('/')
    assertEquals(java.util.UUID.fromString(id).toString(), id)
    if (!preparing) assertEquals(AlphaCloudBrokerContract.dispatchOperationPath(id), path)
    return id
}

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

    private fun readWithLabelRefusal(
        refusal: CloudResponseFrame,
        onDispatch: Boolean = false,
    ): FakeCloudProbe = FakeCloudProbe { frame ->
        val card = """{"id":"m1","threadId":"t1","subject":"google_reauth_required",
            "labels":["INBOX","UNREAD"],"metadata":{"historyId":"123"}}"""
        val body = when {
            frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                """[{"connected":true,"connectionId":"fixture","grantedCapabilities":["google.gmail.triage","google.gmail.manage"]}]"""
            frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> """{"messages":[$card]}"""
            frame.path == AlphaCloudBrokerContract.PATH_GMAIL_THREAD ->
                """{"messages":[{"message":$card,"bodyText":"A sample with google_reauth_required"}]}"""
            onDispatch && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS ->
                mailReceipt(frame.mailOperationId(), "mark-read", "prepared")
            else -> return@FakeCloudProbe refusal.copy(callId = frame.callId)
        }
        CloudResponseFrame(frame.callId, 200, body)
    }

    // spec/app/inbox/access.md, "Story: Do only what the grant allows"
    @Test
    fun onlyAnOwnerGoogleLinkCanReachMailEvenWithAReadCapability() = runTest {
        val minimal = """{"connected":true,"connectionId":"mail","grantedCapabilities":["google.gmail.triage"]}"""
        val owner = org.json.JSONObject(minimal).put("configured", true).put("side", "owner").put("provider", "google")
        var roster = "[$minimal]"
        val search = mutableListOf<String?>()
        val probe = FakeCloudProbe { frame ->
            val body = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> roster
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> {
                    search += frame.queryParams["grantId"]
                    """{"messages":[{"id":"m1","subject":"Fixture"}]}"""
                }
                else -> error("Unexpected request")
            }
            CloudResponseFrame(frame.callId, 200, body)
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertTrue(store.refreshAll())
        assertEquals(listOf("mail"), search)
        val nonRead = listOf("google.gmail.manage", "google.gmail.mailbox", "google.gmail.drafts", "google.gmail.send")
        val denied = nonRead.map { "grantedCapabilities" to org.json.JSONArray().put(it) }
        for ((field, value) in listOf("configured" to false, "provider" to "other", "side" to "agent") + denied) {
            val refused = org.json.JSONObject(owner.toString()).put(field, value)
            roster = "[$refused]"
            search.clear()
            assertTrue(store.refreshAll())
            assertTrue(search.isEmpty())
            assertNull(store.uiState.value.activeAccount)
            assertTrue(store.uiState.value.messages.isEmpty())
            assertNull(InboxJsonCodec.parseAccounts("[$refused,$minimal]"))
            roster = """[${refused.put("connectionId", "other")},$owner]"""
            assertTrue(store.refreshAll())
            assertEquals(listOf("mail"), search)
        }
    }

    // spec/app/inbox/index.md, "Story: See my last list when offline"
    @Test
    fun onlyCompleteReadbacksRetireMailAndOnlyForTheRemovedUnreadableOrReplacedGrant() = runTest {
        val cache = InMemoryInboxCachePersistence()
        val first = """{"connected":true,"connectionId":"a","linkedAt":"old","grantedCapabilities":["google.gmail.triage"]}"""
        val second = first.replace("\"a\"", "\"b\"")
        var list = "[$first,$second]"
        var responseStatus = 200
        val probe = FakeCloudProbe { frame ->
            when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> CloudResponseFrame(frame.callId, responseStatus, list)
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH ->
                    CloudResponseFrame(frame.callId, 200, """{"messages":[{"id":"m","subject":"Private"}]}""")
                else -> error("Unexpected request to ${frame.path}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        assertTrue(store.refreshAll())
        store.selectAccount("b")
        for (id in listOf("a", "b")) cache.saveMessageBody(id, "m", id, emptyList())
        val invalidId = second.replace("\"b\"", "\"bad/id\"")
        val missingCapabilities = second.replace("[\"google.gmail.triage\"]", "null")
        assertEquals("bad/id", org.json.JSONObject(invalidId).getString("connectionId"))
        assertTrue(org.json.JSONObject(missingCapabilities).isNull("grantedCapabilities"))
        for (broken in listOf("{}", "[null]", "[$first,$first]", "[$first,null]",
            """{"ok":false,"accounts":[]}""", "[$first,$invalidId]", "[$first,$missingCapabilities]",
        )) {
            list = broken
            assertFalse(store.refreshAll())
            assertEquals("b", store.uiState.value.activeAccountId)
            assertEquals(InboxConnectionStatus.OFFLINE_CACHE, store.uiState.value.connectionStatus)
            assertEquals(2, cache.loadAccounts().size)
            assertEquals("a", cache.loadMessageBody("a", "m")?.first)
            assertEquals("b", cache.loadMessageBody("b", "m")?.first)
        }
        responseStatus = 404
        assertFalse(store.refreshAll())
        assertEquals(2, cache.loadAccounts().size)
        responseStatus = 200
        list = """{"data":{"accounts":[$first,${second.replace("google.gmail.triage", "google.gmail.send")}]}}"""
        assertTrue(store.refreshAll())
        assertEquals("a", store.uiState.value.activeAccountId)
        assertNull(cache.loadMessageBody("b", "m"))
        assertTrue(cache.loadFolderMessages("b", MailFolder.INBOX).isEmpty())
        assertEquals("a", cache.loadMessageBody("a", "m")?.first)
        list = "[${first.replace("old", "new")}]"
        assertTrue(store.refreshAll())
        assertNull(cache.loadMessageBody("a", "m"))
        cache.saveMessageBody("a", "m", "new body", emptyList())
        list = "[]"
        assertTrue(store.refreshAll())
        assertTrue(cache.loadAccounts().isEmpty())
        assertNull(cache.loadMessageBody("a", "m"))
        assertTrue(cache.loadFolderMessages("a", MailFolder.INBOX).isEmpty())
    }

    // spec/app/inbox/access.md, "Story: Do only what the grant allows"
    @Test
    fun readingDoesNotDependOnALabelWriteSessionAndMailCannotImpersonateAnAuthError() = runTest {
        for (refusal in listOf(
            CloudResponseFrame("fixture", 0, "", "reauth-required"),
            CloudResponseFrame("fixture", 403, """{"error":"access_denied","reason":"capability_missing"}"""),
        )) for (dispatch in listOf(false, true)) {
            val probe = readWithLabelRefusal(refusal, dispatch)
            val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
            assertTrue(store.refreshAll())
            assertTrue(store.openMessage("m1"))
            val shown = store.uiState.value
            assertEquals("fixture", shown.activeAccountId)
            assertEquals("m1", shown.selectedMessageId)
            assertEquals("A sample with google_reauth_required", shown.threadMessages.single().bodyText)
            assertTrue(shown.messages.single().isUnread)
            assertEquals(InboxConnectionStatus.CONNECTED, shown.connectionStatus)
            val writes = probe.requests.filter { it.method == "POST" }
            assertEquals(if (dispatch) 2 else 1, writes.size)
            assertEquals(AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS, writes.first().path)
            if (dispatch) {
                assertEquals(AlphaCloudBrokerContract.dispatchOperationPath(writes.first().mailOperationId()), writes.last().path)
            }
        }
    }

    // spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"
    @Test
    fun actualRevocationOrChangedOwnerStillRetiresTheReadWithoutRetryOrCacheFallback() = runTest {
        for (refusal in listOf(
            CloudResponseFrame("fixture", 409, """{"error":"google_reauth_required"}"""),
            CloudResponseFrame("fixture", 403, """{"error":"access_denied","reason":"google_account_changed"}"""),
            CloudResponseFrame("fixture", 403, "{}"),
            CloudResponseFrame("fixture", 401, "{}"),
            CloudResponseFrame("fixture", 0, "", "sign-in-required"),
            CloudResponseFrame("fixture", 0, "", "mail-lease-upgrade-required"),
        )) {
            val cache = InMemoryInboxCachePersistence()
            val probe = readWithLabelRefusal(refusal)
            val store = InboxStore(InboxCloudClient(probe), cache)
            assertTrue(store.refreshAll())
            assertFalse(store.openMessage("m1"))
            assertEquals(InboxConnectionStatus.REAUTH_REQUIRED, store.uiState.value.connectionStatus)
            assertTrue(store.uiState.value.threadMessages.isEmpty())
            assertTrue(cache.loadAccounts().isEmpty())
            assertNull(cache.loadMessageBody("fixture", "m1"))
            assertEquals(1, probe.requests.count { it.method == "POST" })
            val get = FakeCloudProbe { refusal.copy(callId = it.callId) }
            assertEquals(CloudCallResult.ReauthRequired, InboxCloudClient(get).readThreadOrMessage("fixture", "m1", "t1"))
            assertEquals(listOf(AlphaCloudBrokerContract.PATH_GMAIL_THREAD), get.requests.map { it.path })
        }
    }

    // spec/app/inbox/drafts.md, "Story: Write a message"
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

    // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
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

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    @Test
    fun unlinkedAccountShowsConnectPromptWithoutFakeMail() = runTest {
        val connect = CompletableDeferred<Unit>()
        var accounts = CloudResponseFrame("fixture", 0, "", "sign-in-required")
        val probe = FakeCloudProbe { frame ->
            when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> accounts.copy(callId = frame.callId)
                AlphaCloudBrokerContract.PATH_GOOGLE_CONNECT -> {
                    connect.await()
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """{"authUrl":"https://accounts.google.com/o/oauth2/v2/auth?state=abc"}""",
                    )
                }
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertFalse(store.refreshAll())
        assertEquals(InboxConnectionStatus.UNLINKED, store.uiState.value.connectionStatus)
        assertNull(store.uiState.value.statusNotice)
        assertTrue(store.uiState.value.messages.isEmpty())

        val assistant = Any()
        val actions = ScreenActions<Any, InboxScreenFrame> { frame ->
            store.inboxScreenSurface(frame, this) { _, _ -> null }
        }
        val toolbar = setOf(INBOX_SEARCH_LABEL, INBOX_NEW)
        fun landing() = InboxScreenFrame(store.uiState.value, toolbar + INBOX_SIGNED_OUT_TITLE)
        assertNull(actions.offer(assistant, InboxScreenFrame(store.uiState.value, toolbar)))
        val frame = landing()
        val offer = requireNotNull(actions.offer(assistant, frame))
        assertEquals("inbox-signed-out", offer.layer)
        assertFalse(InboxContextBuilder.fromState(frame.state).sensitive)
        val covered = InboxContextBuilder.fromState(frame.state, covered = true)
        assertTrue(covered.sensitive)
        assertTrue(covered.metadata.isEmpty())
        val target = offer.targets.single()
        assertEquals("heading", target.role)
        assertEquals(false, actions.perform(assistant, frame, target.id, ScreenInput.Press))
        assertEquals(false, actions.perform(assistant, frame, target.id, ScreenInput.Fill("hidden")))
        accounts = CloudResponseFrame("fixture", 200, "[]")
        assertTrue(store.refreshAll())
        assertEquals(InboxConnectionStatus.UNLINKED, store.uiState.value.connectionStatus)
        assertTrue(store.uiState.value.messages.isEmpty())
        assertEquals("inbox-signed-out", actions.offer(assistant, landing())?.layer)
        store.setSearchOpen(true)
        assertNull(actions.offer(assistant, landing()))
        store.setSearchOpen(false)
        store.setMenuOpen(true)
        assertNull(actions.offer(assistant, landing()))
        store.setMenuOpen(false)
        store.openCompose()
        assertNull(actions.offer(assistant, landing()))
        store.closeCompose()

        val cancelled = async { store.startGoogleConnect() }
        store.uiState.first { it.pendingConnects > 0 }
        assertTrue(InboxContextBuilder.fromState(store.uiState.value).sensitive)
        assertNull(actions.offer(assistant, landing()))
        cancelled.cancelAndJoin()
        assertNotNull(actions.offer(assistant, landing()))
        connect.complete(Unit)
        val authUrl = store.startGoogleConnect()
        assertEquals("https://accounts.google.com/o/oauth2/v2/auth?state=abc", authUrl)
        assertEquals(authUrl, store.uiState.value.pendingAuthUrl)
        assertTrue(InboxContextBuilder.fromState(store.uiState.value).sensitive)
        assertNull(actions.offer(assistant, landing()))
        store.consumePendingAuthUrl()
        accounts = CloudResponseFrame("fixture", 401, "[]")
        assertFalse(store.refreshAll())
        assertEquals(InboxConnectionStatus.REAUTH_REQUIRED, store.uiState.value.connectionStatus)
        assertNull(actions.offer(assistant, landing()))
        accounts = CloudResponseFrame("fixture", 0, "", "sign-in-required")
        assertFalse(store.refreshAll())
        assertEquals(InboxConnectionStatus.REAUTH_REQUIRED, store.uiState.value.connectionStatus)
        assertNull(actions.offer(assistant, landing()))
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
    @Test
    fun noticeExpiryIncludesBindingTimeAndCannotReopenOnALateConnection() = runTest {
        val ended = mutableListOf<Boolean>()
        val waiting = InboxNoticeOpening(this, "first", 1L) { _, unavailable -> ended.add(unavailable) }
        delay(29_999L)
        assertTrue(ended.isEmpty())
        delay(2L)
        assertEquals(listOf(true), ended)
        waiting.start { error("Expired tap opened") }
        waiting.cancelOpening()
        val blocked = InboxNoticeOpening(this, "second", 2L) { _, unavailable -> ended.add(unavailable) }
        delay(20_000L)
        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        blocked.start {
            try {
                gate.await()
                error("Stalled tap resumed")
            } finally {
                cancelled = true
            }
        }
        delay(10_001L)
        assertTrue(cancelled)
        gate.complete(Unit)
        assertEquals(listOf(true, true), ended)
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
    @Test
    fun noticeCancellationReplacementAndBindFailureFinishOnlyTheirOwnOpening() = runTest {
        val ended = mutableListOf<Pair<String, Boolean>>()
        fun opening(receipt: String) = InboxNoticeOpening(this, receipt, 1L) { tap, unavailable ->
            ended.add(tap.receipt to unavailable)
        }
        val previous = opening("previous")
        previous.cancelOpening()
        previous.start { error("Previous session opened") }
        opening("refused").cancelOpening(unavailable = true)
        val current = opening("current")
        var opens = 0
        current.start { opens++ }
        current.start { opens++ }
        delay(30_001L)
        assertEquals(1, opens)
        assertEquals(listOf("previous" to false, "refused" to true, "current" to false), ended)
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
    @Test
    fun rejectedTapLoadsTheColdMailboxOnceWithoutOpeningAMessage() = runTest {
        val accounts = CompletableDeferred<Unit>()
        val probe = FakeCloudProbe { frame ->
            accounts.await()
            CloudResponseFrame(frame.callId, 200, "[]")
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        var failures = 0
        val tap = InboxNoticeOpening(this, "receipt", store.noticeVisit) { _, unavailable ->
            if (unavailable) failures++
        }
        tap.start { tap.reject() }
        delay(1L)
        assertEquals(1, failures)
        val recovery = async(start = CoroutineStart.UNDISPATCHED) { store.noticeUnavailable() }
        store.noticeUnavailable()
        accounts.complete(Unit)
        recovery.await()
        assertEquals(listOf(AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS), probe.requests.map { it.path })
        assertEquals(InboxConnectionStatus.UNLINKED, store.uiState.value.connectionStatus)
        assertFalse(store.uiState.value.isLoadingList)
        assertNotNull(store.uiState.value.statusNotice)
        assertNull(store.uiState.value.selectedMessageId)
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
    @Test
    fun aMessageQuotingAGoogleErrorIsNotARevokedGrant() {
        val message = CloudResponseFrame("read", 200, """{"bodyText":"google_reauth_required"}""")
        assertFalse(message.isReauthError)
        assertFalse(message.copy(bodyJson = """{"messages":[{"error":"google_reauth_required"}]}""").isReauthError)
        assertFalse(message.copy(status = 503).isReauthError)
        val denied = message.copy(bodyJson = """{"error":"google_reauth_required"}""")
        assertTrue(denied.isReauthError)
        assertEquals(CloudCallResult.ReauthRequired, denied.labelFailure())
        assertTrue(message.copy(status = 403).isReauthError)
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
    @Test
    fun noticeReauthClearsOnlyTheCurrentMailboxAndKeepsTheReconnectMessage() = runTest {
        val tap = InboxNotice("token", "a", "same", "t", question = false)
        val cache = InMemoryInboxCachePersistence()
        val account = GoogleMailAccount("a", "", true, listOf("google.gmail.triage"))
        cache.saveAccounts(listOf(account))
        var denyAccounts = false
        val probe = FakeCloudProbe { frame ->
            if (frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS && !denyAccounts) {
                CloudResponseFrame(frame.callId, 200,
                    """[{"connected":true,"connectionId":"a","grantedCapabilities":["google.gmail.triage"]}]""")
            } else CloudResponseFrame(frame.callId, 401, "{}")
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        var checks = 0
        assertNull(store.openNotice(tap) { ++checks < 3 })
        assertEquals(listOf(account), cache.loadAccounts())
        assertNull(store.openNotice(tap) { true })
        assertTrue(cache.loadAccounts().isEmpty())
        assertEquals(InboxConnectionStatus.REAUTH_REQUIRED, store.uiState.value.connectionStatus)
        store.noticeUnavailable()
        assertTrue(store.uiState.value.statusNotice.orEmpty().contains("Reconnect"))
        denyAccounts = true
        val cold = InboxStore(InboxCloudClient(probe), cache)
        assertNull(cold.openNotice(tap) { true })
        assertEquals(InboxConnectionStatus.REAUTH_REQUIRED, cold.uiState.value.connectionStatus)
        assertEquals(5, probe.requests.size)
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
    @Test
    fun noticeClaimCannotOverrideAMailboxChangeEvenAfterSwitchingBack() = runTest {
        val store = MarkingMailbox().session()
        assertTrue(store.refreshAll())
        val opening = store.noticeVisit
        val tap = InboxNotice("token", "a", "same", "t", question = true)
        store.selectAccount("b")
        assertNull(store.openNotice(tap, opening) { true })
        assertEquals("b", store.uiState.value.activeAccountId)
        assertNull(store.uiState.value.selectedMessageId)
        store.selectAccount("a")
        assertNull(store.openNotice(tap, opening) { true })
        assertNull(store.uiState.value.selectedMessageId)
        assertNotNull(store.openNotice(tap, store.noticeVisit) { true })
        assertEquals("same", store.uiState.value.selectedMessageId)
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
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

    // spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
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
                    val reqId = frame.mailOperationId()
                    val kind = Regex(""""kind":"([^"]+)"""").find(frame.bodyJson.orEmpty())!!.groupValues[1]
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        mailReceipt(reqId, kind, "prepared"),
                    )
                }
                frame.method == "POST" && frame.path.startsWith(AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS) && frame.path.endsWith("/dispatch") -> {
                    val reqId = frame.mailOperationId()
                    val kind = Regex(""""kind":"([^"]+)"""").find(frame.bodyJson.orEmpty())!!.groupValues[1]
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        mailReceipt(reqId, kind, "succeeded"),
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

        store.openReply(requireNotNull(store.uiState.value.activeSummary), replyAll = true)
        assertEquals(ComposeMode.REPLY_ALL, store.uiState.value.composeDraft?.mode)
        assertEquals("Re: Revised term sheet", store.uiState.value.composeDraft?.subject)
        assertEquals("counsel@northpoint.example", store.uiState.value.composeDraft?.ccText)
        store.updateComposeDraft { it.copy(bodyText = "Looks good to send.") }
        val nextEditable = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            store.uiState.drop(1).first { !it.isSending }
        }
        assertTrue(store.sendCurrentDraft())
        assertNull(nextEditable.await().composeDraft)
        assertNull(store.uiState.value.composeDraft)

        assertTrue(store.archiveMessage("g1"))
        assertTrue(store.uiState.value.messages.isEmpty())
        assertTrue(probe.requests.any { it.path.endsWith("/dispatch") && it.bodyJson!!.contains("\"kind\":\"send\"") })
        assertTrue(probe.requests.any { it.path.endsWith("/dispatch") && it.bodyJson!!.contains("\"kind\":\"archive\"") })
    }

    // spec/app/inbox/message.md, "Opening a row reads the exact message chosen while its account may be read"
    @Test
    fun onlyAFreshReviewedPositionCanOpenItsOwnFullMessage() = runTest {
        val cache = InMemoryInboxCachePersistence()
        val row = """{"id":"m","threadId":"t","subject":"Train","historyId":"7"}"""
        val draft = """{"id":"d","labels":["DRAFT"]}"""
        val rows = """$draft,$row,{"id":"d2","draftId":"other"}"""
        val full = """{"message":$row,"bodyText":"Platform 3"}"""
        var page = rows
        var listed = true
        var body: String? = full
        var waiting: CompletableDeferred<Unit>? = null
        val probe = FakeCloudProbe { frame ->
            val reply = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    """[{"connected":true,"connectionId":"a","grantedCapabilities":["google.gmail.triage"]}]"""
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> {
                    if (!listed) return@FakeCloudProbe CloudResponseFrame(frame.callId, 503, "{}")
                    """{"messages":[$page]}"""
                }
                AlphaCloudBrokerContract.PATH_GMAIL_THREAD -> {
                    assertEquals("a", frame.queryParams["grantId"])
                    assertEquals("t", frame.queryParams["threadId"])
                    waiting?.await()
                    val message = body ?: return@FakeCloudProbe null
                    """{"messages":[{"message":{"id":"sibling","threadId":"t"},"bodyText":"Earlier"},$message]}"""
                }
                AlphaCloudBrokerContract.PATH_GMAIL_READ -> return@FakeCloudProbe null
                else -> error("Unexpected request ${frame.path}")
            }
            CloudResponseFrame(frame.callId, 200, reply)
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        assertTrue(store.refreshAll())
        val folder = store.uiState.value
        for (position in listOf(0, 1, 3, 4, 5, 6)) assertEquals(false, store.openReviewedRow(folder, position) { true })
        assertEquals(false, store.openReviewedRow(folder, 2) { false })
        assertTrue(store.refreshFolderList())
        assertEquals(false, store.openReviewedRow(folder, 2) { true })
        page = "$rows,$row"
        assertFalse(store.refreshFolderList())
        assertEquals(folder.messages, store.uiState.value.messages)
        assertEquals(false, store.openReviewedRow(store.uiState.value, 2) { true })
        page = rows
        listed = false
        assertFalse(store.refreshFolderList())
        assertEquals(false, store.openReviewedRow(store.uiState.value, 2) { true })
        listed = true
        store.updateSearchQuery("Train")
        assertEquals(false, store.openReviewedRow(store.uiState.value, 1) { true })
        assertTrue(probe.requests.none { it.path == AlphaCloudBrokerContract.PATH_GMAIL_THREAD })
        store.submitSearch()
        store.updateSearchQuery("Trains")
        store.updateSearchQuery("Train")
        assertEquals(false, store.openReviewedRow(store.uiState.value, 1) { true })
        store.submitSearch()
        val gate = CompletableDeferred<Unit>()
        waiting = gate
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { store.openReviewedRow(store.uiState.value, 1) { true } }
        assertTrue(store.uiState.value.isLoadingThread)
        cancelled.cancelAndJoin()
        assertNull(store.uiState.value.selectedMessageId)
        var current = true
        val late = async(start = CoroutineStart.UNDISPATCHED) { store.openReviewedRow(store.uiState.value, 1) { current } }
        assertTrue(store.uiState.value.isLoadingThread)
        current = false
        gate.complete(Unit)
        assertNull(late.await())
        assertNull(store.uiState.value.selectedMessageId)
        val missing = CompletableDeferred<Unit>()
        waiting = missing
        body = null
        val abandoned = async(start = CoroutineStart.UNDISPATCHED) { store.openReviewedRow(store.uiState.value, 1) { true } }
        assertTrue(store.uiState.value.isLoadingThread)
        store.closeMessage()
        missing.complete(Unit)
        assertNull(abandoned.await())
        assertTrue(probe.requests.none { it.path == AlphaCloudBrokerContract.PATH_GMAIL_READ })
        body = full.replace("7", "8")
        assertNull(store.openReviewedRow(store.uiState.value, 1) { true })
        body = """{"message":$row,"bodyHtml":" ","attachments":[{"name":"missing part"}]}"""
        assertNull(store.openReviewedRow(store.uiState.value, 1) { true })
        assertNull(cache.loadMessageBody("a", "m"))
        for (content in listOf(
            """{"message":$row,"bodyText":""}""",
            """{"message":$row,"bodyHtml":"<b>Valid</b>"}""",
            """{"message":$row,"attachments":[{"partId":"attachment"}]}""",
        )) {
            body = content
            assertEquals(true, store.openReviewedRow(store.uiState.value, 1) { true })
            store.closeMessage()
        }
        body = full
        assertEquals(true, store.openReviewedRow(store.uiState.value, 1) { true })
        assertEquals("m", store.uiState.value.selectedMessageId)
        assertEquals("Platform 3", store.uiState.value.threadMessages.single { it.summary.id == "m" }.bodyText)
        store.closeMessage()
        body = null
        assertNull(store.openReviewedRow(store.uiState.value, 1) { true })
        assertEquals(1, probe.requests.count { it.path == AlphaCloudBrokerContract.PATH_GMAIL_READ })
        assertTrue(store.uiState.value.threadMessages.single().previewOnly)
        store.closeMessage()
        assertEquals(false, store.openReviewedRow(store.uiState.value, 1) { true })
    }

    private class MarkingMailbox {
        val prepared = mutableListOf<String>()
        val dispatched = mutableListOf<String>()
        var outcome: String? = "succeeded"
        var digest = mailReviewDigest
        var unread = true
        var listedUnread = true
        var metadataOnly = false
        var prepare: suspend () -> Unit = {}
        var list: suspend () -> Boolean = { true }
        var dispatch: suspend () -> Unit = {}

        private val probe = FakeCloudProbe { frame ->
            val body = when {
                frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    """[{"connected":true,"connectionId":"a","grantedCapabilities":["google.gmail.triage","google.gmail.manage"]},
                        {"connected":true,"connectionId":"b","grantedCapabilities":["google.gmail.triage","google.gmail.manage"]}]"""
                frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> {
                    if (!list()) return@FakeCloudProbe CloudResponseFrame(frame.callId, 503, "{}")
                    """{"messages":[{"id":"same","threadId":"t","isUnread":$listedUnread}],"nextPageToken":"more"}"""
                }
                frame.path == AlphaCloudBrokerContract.PATH_GMAIL_THREAD -> {
                    val message = """{"id":"same","threadId":"t","isUnread":$unread}"""
                    if (metadataOnly) """{"messages":[{"message":$message}]}"""
                    else """{"messages":[{"message":$message,"bodyText":"Mail"}]}"""
                }
                frame.method == "POST" -> {
                    val payload = org.json.JSONObject(requireNotNull(frame.bodyJson))
                    val id = frame.mailOperationId()
                    val proposal = payload.getJSONObject("proposal")
                    val kind = proposal.getString("kind")
                    val operation = "${payload.getString("grantId")}/$kind"
                    assertEquals("same", proposal.getString("messageId"))
                    val preparing = frame.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS
                    if (preparing) {
                        prepared.add(operation)
                        prepare()
                    } else {
                        assertEquals(AlphaCloudBrokerContract.dispatchOperationPath(id), frame.path)
                        dispatched.add(operation)
                        dispatch()
                        if (outcome == null) return@FakeCloudProbe null
                    }
                    val state = if (preparing) "prepared" else outcome
                    val review = if (preparing) mailReviewDigest else digest
                    mailReceipt(id, kind, requireNotNull(state), review)
                }
                else -> error("Unexpected request ${frame.path}")
            }
            CloudResponseFrame(frame.callId, 200, body)
        }

        fun session() = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
    }

    // spec/app/inbox/message.md, "Opening a row reads the exact message chosen while its account may be read"
    @Test
    fun aReviewedOpeningCannotMarkAfterLeavingTheVisitOrCarryAcrossGrants() = runTest {
        val mail = MarkingMailbox()
        val store = mail.session()
        assertTrue(store.refreshAll())
        mail.metadataOnly = true
        assertNull(store.openReviewedRow(store.uiState.value, 1) { true })
        assertNull(store.uiState.value.selectedMessageId)
        assertFalse(store.openMessage("same"))
        assertTrue(store.uiState.value.threadMessages.single().previewOnly)
        assertTrue(mail.prepared.isEmpty())
        store.closeMessage()
        mail.metadataOnly = false
        val first = store.uiState.value
        val gate = CompletableDeferred<Unit>()
        mail.prepare = { gate.await() }
        var current = true
        val opening = async(start = CoroutineStart.UNDISPATCHED) { store.openReviewedRow(first, 1) { current } }
        assertEquals(listOf("a/mark-read"), mail.prepared)
        current = false
        gate.complete(Unit)
        assertNull(opening.await())
        assertTrue(mail.dispatched.isEmpty())
        store.selectAccount("b")
        assertEquals(false, store.openReviewedRow(first, 1) { true })
        current = true
        mail.dispatch = { current = false }
        mail.outcome = null
        assertNull(store.openReviewedRow(store.uiState.value, 1) { current })
        store.closeMessage()
        assertEquals(true, store.openReviewedRow(store.uiState.value, 1) { true })
        assertEquals(listOf("b/mark-read"), mail.dispatched)
    }

    // spec/app/inbox/marking.md, "Story: Mark mail read or unread"
    @Test
    fun readerTogglesTheShownMessageAndRejectsAnOldClickEvenWhenAnotherGrantHasTheSameId() = runTest {
        val mail = MarkingMailbox().apply {
            listedUnread = false
            unread = false
        }
        val store = mail.session()
        assertTrue(store.refreshAll())
        assertTrue(store.openMessage("same"))
        val first = store.uiState.value
        assertTrue(store.toggleRead(first))
        val unread = store.uiState.value
        assertTrue(unread.messages.single().isUnread)
        assertTrue(requireNotNull(unread.readTarget).isUnread)
        assertFalse(store.toggleRead(first))
        assertTrue(store.toggleRead(unread))
        val read = store.uiState.value
        assertFalse(read.messages.single().isUnread)
        assertFalse(requireNotNull(read.readTarget).isUnread)
        store.selectAccount("b")
        assertTrue(store.openMessage("same"))
        assertFalse(store.toggleRead(read))
        assertTrue(store.toggleRead(store.uiState.value))
        assertEquals(listOf("a/mark-unread", "a/mark-read", "b/mark-unread"), mail.prepared)
        assertEquals(mail.prepared, mail.dispatched)
    }

    // spec/app/inbox/marking.md, "Story: Mark mail read or unread"
    @Test
    fun closingAndReopeningTheSameMessageDuringPrepareRetiresItsToggle() = runTest {
        val mail = MarkingMailbox().apply {
            listedUnread = false
            unread = false
        }
        val store = mail.session()
        assertTrue(store.refreshAll())
        assertTrue(store.openMessage("same"))
        val first = store.uiState.value
        val prepared = CompletableDeferred<Unit>()
        mail.prepare = { prepared.await() }
        val pending = async(start = CoroutineStart.UNDISPATCHED) { store.toggleRead(first) }
        assertEquals(listOf("a/mark-unread"), mail.prepared)
        assertFalse(store.toggleRead(store.uiState.value))
        store.closeMessage()
        assertTrue(store.openMessage("same"))
        prepared.complete(Unit)
        assertFalse(pending.await())
        assertFalse(store.toggleRead(first))
        assertTrue(mail.dispatched.isEmpty())
        assertNull(store.uiState.value.statusNotice)
        assertTrue(store.toggleRead(store.uiState.value))
        assertEquals(listOf("a/mark-unread"), mail.dispatched)
    }

    // spec/app/inbox/marking.md, "Opening an unread message marks it read once in a session, silently, and never again, even when it is not known to have worked"
    @Test
    fun markingAnInitiallyReadMessageUnreadPreventsASilentReadOnReopen() = runTest {
        val mail = MarkingMailbox().apply {
            listedUnread = false
            unread = false
        }
        val store = mail.session()
        assertTrue(store.refreshAll())
        assertTrue(store.openMessage("same"))
        assertFalse(store.uiState.value.messages.single().isUnread)
        assertTrue(mail.prepared.isEmpty())
        assertTrue(store.markReadState("same", unread = true))
        store.closeMessage()
        mail.listedUnread = true
        mail.unread = true
        assertTrue(store.refreshAll())
        assertTrue(store.openMessage("same"))
        assertTrue(store.uiState.value.messages.single().isUnread)
        assertTrue(store.uiState.value.threadMessages.single().summary.isUnread)
        assertEquals(listOf("a/mark-unread"), mail.prepared)
        assertEquals(mail.prepared, mail.dispatched)
    }

    // spec/app/inbox/marking.md, "Opening an unread message marks it read once in a session, silently, and never again, even when it is not known to have worked"
    @Test
    fun aLateUnreadConfirmationProtectsOnlyTheGrantThatAskedForIt() = runTest {
        val mail = MarkingMailbox().apply {
            listedUnread = false
            unread = false
        }
        val store = mail.session()
        assertTrue(store.refreshAll())
        assertTrue(store.openMessage("same"))
        val dispatch = CompletableDeferred<Unit>()
        mail.dispatch = { dispatch.await() }
        val pending = async(start = CoroutineStart.UNDISPATCHED) { store.markReadState("same", unread = true) }
        assertEquals(listOf("a/mark-unread"), mail.dispatched)
        mail.listedUnread = true
        mail.unread = true
        store.selectAccount("b")
        dispatch.complete(Unit)
        assertFalse(pending.await())
        assertTrue(store.openMessage("same"))
        assertFalse(store.uiState.value.messages.single().isUnread)
        store.selectAccount("a")
        assertTrue(store.openMessage("same"))
        assertTrue(store.uiState.value.messages.single().isUnread)
        assertEquals(listOf("a/mark-unread", "b/mark-read"), mail.prepared)
        assertEquals(mail.prepared, mail.dispatched)
    }

    // spec/app/inbox/marking.md, "Opening an unread message marks it read once in a session, silently, and never again, even when it is not known to have worked"
    @Test
    fun oneAutomaticReadPerGrantSurvivesAnExplicitUnreadRefreshAndMailboxRoundTrip() = runTest {
        val mail = MarkingMailbox()
        val store = mail.session()
        assertTrue(store.refreshAll())
        mail.unread = false
        assertTrue(store.openMessage("same"))
        assertTrue(mail.prepared.isEmpty())
        store.closeMessage()
        mail.unread = true
        assertTrue(store.openMessage("same"))
        assertFalse(store.uiState.value.messages.single().isUnread)
        assertTrue(store.markReadState("same", unread = true))
        store.closeMessage()
        assertTrue(store.openMessage("same"))
        assertTrue(store.uiState.value.messages.single().isUnread)
        store.closeMessage()
        assertTrue(store.refreshAll())
        assertTrue(store.openMessage("same"))
        store.selectAccount("b")
        assertTrue(store.openMessage("same"))
        assertFalse(store.uiState.value.messages.single().isUnread)
        store.selectAccount("a")
        assertTrue(store.openMessage("same"))
        assertTrue(store.uiState.value.messages.single().isUnread)
        assertEquals(listOf("a/mark-read", "a/mark-unread", "b/mark-read"), mail.prepared)
        val next = mail.session()
        assertTrue(next.refreshAll())
        assertTrue(next.openMessage("same"))
        assertEquals(4, mail.prepared.size)
        assertEquals(mail.prepared, mail.dispatched)
    }

    // spec/app/inbox/marking.md, "A list read afresh lets unconfirmed marks be tried again, and the owner can put the message away"
    @Test
    fun aLostDispatchNeedsAFreshListFromItsOwnGrantAndNeverRetriesOnOpen() = runTest {
        val mail = MarkingMailbox()
        val store = mail.session()
        assertTrue(store.refreshAll())
        mail.outcome = null
        assertTrue(store.openMessage("same"))
        assertNull(store.uiState.value.statusNotice)
        store.closeMessage()
        assertTrue(store.openMessage("same"))
        assertFalse(store.markReadState("same", unread = false))
        assertTrue(store.uiState.value.statusNotice.orEmpty().contains("Refresh"))
        assertTrue(store.refreshFolderList(loadMore = true))
        assertFalse(store.markReadState("same", unread = false))
        store.selectAccount("b")
        mail.list = { false }
        store.selectAccount("a")
        assertFalse(store.markReadState("same", unread = false))
        mail.list = { true }
        assertTrue(store.refreshAll())
        assertTrue(store.openMessage("same"))
        assertEquals(listOf("a/mark-read"), mail.prepared)
        mail.outcome = "succeeded"
        assertTrue(store.markReadState("same", unread = false))
        assertFalse(store.uiState.value.messages.single().isUnread)
        assertEquals(2, mail.dispatched.size)
    }

    // spec/app/inbox/marking.md, "The answer to the mark in flight ends it; a reply that does not match the mark asked, or none, leaves it unconfirmed, and the owner is told to refresh before trying again"
    @Test
    fun onlyAMatchingRejectionAllowsImmediateRetryAndAnOlderReadCannotSettleAnUnconfirmedMark() = runTest {
        val mail = MarkingMailbox()
        val store = mail.session()
        assertTrue(store.refreshAll())
        mail.outcome = "rejected"
        assertFalse(store.markReadState("same", unread = false))
        mail.digest = "b".repeat(64)
        val dispatch = CompletableDeferred<Unit>()
        mail.dispatch = { dispatch.await() }
        val marking = async(start = CoroutineStart.UNDISPATCHED) { store.markReadState("same", unread = false) }
        assertEquals(2, mail.dispatched.size)
        val response = CompletableDeferred<Boolean>()
        mail.list = { response.await() }
        val earlierRead = async(start = CoroutineStart.UNDISPATCHED) { store.refreshFolderList() }
        dispatch.complete(Unit)
        assertFalse(marking.await())
        response.complete(true)
        assertTrue(earlierRead.await())
        assertFalse(store.markReadState("same", unread = true))
        assertTrue(store.openMessage("same"))
        assertEquals(2, mail.prepared.size)
        assertTrue(store.refreshFolderList())
        mail.digest = mailReviewDigest
        mail.outcome = "succeeded"
        assertTrue(store.markReadState("same", unread = false))
        assertEquals(3, mail.dispatched.size)
    }

    // spec/app/inbox/marking.md, "A mark needs the consent to change the mailbox of the message's account, and goes out at once, recorded first, one at a time"
    @Test
    fun aPendingMarkDoesNotSpendAnotherGrantsOpeningAndCancellationLeavesTheOriginalUnconfirmed() = runTest {
        val mail = MarkingMailbox()
        val store = mail.session()
        assertTrue(store.refreshAll())
        val dispatch = CompletableDeferred<Unit>()
        mail.dispatch = { dispatch.await() }
        val first = async(start = CoroutineStart.UNDISPATCHED) { store.openMessage("same") }
        assertEquals(listOf("a/mark-read"), mail.dispatched)
        store.selectAccount("b")
        assertTrue(store.openMessage("same"))
        assertFalse(store.markReadState("same", unread = false))
        assertEquals(mail.dispatched, mail.prepared)
        first.cancelAndJoin()
        mail.dispatch = {}
        store.closeMessage()
        assertTrue(store.openMessage("same"))
        assertFalse(store.uiState.value.messages.single().isUnread)
        mail.list = { false }
        store.selectAccount("a")
        assertFalse(store.markReadState("same", unread = false))
        assertEquals(listOf("a/mark-read", "b/mark-read"), mail.prepared)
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
                    val id = frame.mailOperationId()
                    mailReceipt(id, "send", "prepared")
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
        assertFalse(store.openCompose(ComposeDraft(subject = "While sending")))
        assertNull(store.uiState.value.pendingComposeDraft)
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
                    """[{"connected":true,"connectionId":"a","grantedCapabilities":["google.gmail.triage","google.gmail.manage","google.gmail.drafts"]},
                        {"connected":true,"connectionId":"b","grantedCapabilities":["google.gmail.triage","google.gmail.manage","google.gmail.drafts"]}]"""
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
                    val id = frame.mailOperationId()
                    mailReceipt(id, "archive", "prepared")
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

    // spec/app/inbox/index.md, "Story: See my last list when offline"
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

    // spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"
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

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun screenActionsContextAndAgentOpenSupportComposeAndSearch() = runTest {
        val cache = InMemoryInboxCachePersistence()
        val accounts = listOf("first", "second").map { GoogleMailAccount(it, "$it@example.org", true, listOf("google.gmail.triage")) }
        cache.saveAccounts(accounts)
        var delayNext: CompletableDeferred<Unit>? = null
        fun delayNextSearch() = CompletableDeferred<Unit>().also { delayNext = it }
        val probe = FakeCloudProbe { request ->
            val account = request.queryParams.getValue("grantId")
            val delayed = delayNext
            delayNext = null
            delayed?.await()
            val id = if (delayed != null) "late-$account" else account
            CloudResponseFrame(request.callId, 200, """{"messages":[{"id":"$id","subject":"invoice"}],"nextPageToken":"$id"}""")
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        val assistant = Any()
        val list = setOf(INBOX_SEARCH_LABEL, INBOX_NEW, INBOX_OPTIONS)
        val search = list + INBOX_CLOSE_SEARCH + "Search"
        val compose = setOf("To", "Cc", "Subject", INBOX_BODY, INBOX_CLOSE_COMPOSE, "Send")
        fun frame(labels: Set<String>) = InboxScreenFrame(store.uiState.value, labels)
        var rendered = search
        val actions = ScreenActions<Any, InboxScreenFrame> { before ->
            store.inboxScreenSurface(before, this) { expected, matches ->
                true.takeIf { store.uiState.value === expected && matches(frame(rendered)) }
            }
        }
        suspend fun act(visible: Set<String>, label: String, input: ScreenInput = ScreenInput.Press): Boolean? {
            val current = frame(visible)
            val target = requireNotNull(actions.offer(assistant, current)).targets.single { it.label == label }
            return actions.perform(assistant, current, target.id, input)
        }
        assertNull(actions.offer(assistant, frame(emptySet())))
        assertEquals(false, act(list, INBOX_SEARCH_LABEL, ScreenInput.Fill("hidden")))
        assertEquals(true, act(list, INBOX_SEARCH_LABEL))
        assertEquals(true, act(search, INBOX_SEARCH_LABEL, ScreenInput.Fill("invoice")))
        assertEquals("invoice", store.uiState.value.searchQuery)

        val firstResponse = delayNextSearch()
        val firstSearch = async { act(search, "Search") }
        store.uiState.first { it.isLoadingList }
        store.selectAccount("second")
        firstResponse.complete(Unit)
        assertNull(firstSearch.await())
        assertEquals("second", store.uiState.value.visibleMessages.single().id)
        assertEquals("second", store.uiState.value.nextPageToken)
        assertEquals("", store.uiState.value.searchQuery)
        assertEquals(true, act(list, INBOX_SEARCH_LABEL))
        assertEquals(true, act(search, INBOX_SEARCH_LABEL, ScreenInput.Fill("invoice")))

        val staleResponse = delayNextSearch()
        val staleSearch = async { act(search, "Search") }
        store.uiState.first { it.isLoadingList }
        store.updateSearchQuery("other")
        assertNull(store.uiState.value.nextPageToken)
        store.updateSearchQuery("invoice")
        assertEquals(true, act(search, "Search"))
        staleResponse.complete(Unit)
        assertNull(staleSearch.await())
        assertEquals("second", store.uiState.value.visibleMessages.single().id)

        val hiddenResponse = delayNextSearch()
        val hiddenSearch = async { act(search, "Search") }
        store.uiState.first { it.isLoadingList }
        rendered = compose
        assertEquals(true, act(search, INBOX_NEW))
        hiddenResponse.complete(Unit)
        assertNull(hiddenSearch.await())
        assertNotNull(store.uiState.value.composeDraft)
        assertNull(actions.offer(assistant, frame(setOf("Send"))))
        val stale = frame(compose)
        val field = requireNotNull(actions.offer(assistant, stale)).targets.single { it.label == "Subject" }
        assertEquals(true, act(compose, "To", ScreenInput.Fill("owner@example.org")))
        assertEquals(false, actions.perform(assistant, frame(compose), field.id, ScreenInput.Fill("stale")))
        assertEquals(true, act(compose, "Cc", ScreenInput.Fill("team@example.org")))
        val addressed = requireNotNull(store.uiState.value.composeDraft)
        assertEquals(true, act(compose, "Subject", ScreenInput.Fill("test input")))
        assertEquals(addressed.copy(subject = "test input"), store.uiState.value.composeDraft)
        assertEquals(true, act(compose, "Message", ScreenInput.Fill("Hey this is a test email")))
        assertEquals(addressed.copy(subject = "test input", bodyText = "Hey this is a test email"), store.uiState.value.composeDraft)
        assertNull(store.uiState.value.pendingComposeDraft)
        assertEquals(true, act(compose, "Subject", ScreenInput.Fill("Invoice")))
        assertEquals(true, act(compose, INBOX_BODY, ScreenInput.Fill("Hello\nTeam")))
        assertEquals(
            ComposeDraft(
                toText = "owner@example.org",
                ccText = "team@example.org",
                subject = "Invoice",
                bodyText = "Hello\nTeam",
            ),
            store.uiState.value.composeDraft,
        )
        rendered = emptySet()
        assertNull(act(compose, "Subject", ScreenInput.Fill("Awaiting redraw")))

        val ctx = InboxContextBuilder.fromState(store.uiState.value)
        assertEquals("inbox", ctx.view)
        assertEquals("inbox-compose", ctx.screen)

        var openedMsg: String? = null
        var replied = false
        var failure: String? = null
        fun verified(ticket: Int) = VerifiedAgentOpen(
            uri = "alpha://inbox/message/g99",
            claimId = "c-$ticket",
            ticket = ticket,
            nonce = "n-$ticket",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, reason ->
                replied = switched
                failure = reason
            },
        )
        val before = store.uiState.value.composeDraft
        assertFalse(InboxAgentOpenHandler.apply(store, verified(1)) { openedMsg = it })
        assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, failure)
        assertFalse(replied)
        assertEquals(before, store.uiState.value.composeDraft)
        assertNull(openedMsg)
        assertEquals("Awaiting redraw", store.uiState.value.composeDraft?.subject)
        store.closeCompose()
        assertTrue(store.answerDiscard(store.uiState.value, discard = true))
        assertTrue(InboxAgentOpenHandler.apply(store, verified(2)) { openedMsg = it })
        assertTrue(replied)
        assertEquals("g99", openedMsg)
    }

    // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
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

    // spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"
    @Test
    fun googleConnectInitiateRequestsAllGmailAndCalendarCapabilitiesWithReturnRedirect() {
        val body = InboxJsonCodec.encodeConnectInitiateBody()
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
        val base = "https://cloud.alphaphone.dev/alphaphone/connect/return?state="
        val redirect = Regex(Regex.escape(base) + "[A-Za-z0-9_-]{43}" + '"')
        assertTrue(redirect.containsMatchIn(body))
        val next = InboxJsonCodec.encodeConnectInitiateBody()
        assertTrue(redirect.containsMatchIn(next))
        assertFalse(body == next)
        assertEquals("ai.alphacompute.os.settings", InboxActivity.OS_SETTINGS_PACKAGE)
        assertEquals("ai.alphacompute.os.settings.OPEN", InboxActivity.ACTION_OS_SETTINGS_OPEN)
        assertEquals("account", InboxActivity.OS_SETTINGS_ROUTE_ACCOUNT)
    }

    // spec/app/inbox/message.md, "Story: Read a message"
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

    // spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"
    @Test
    fun replaceReviewRetiresTheVisibleDraftEvenWhenItsFieldsRemainMounted() = runTest {
        val store = InboxStore(InboxCloudClient(FakeCloudProbe { null }), InMemoryInboxCachePersistence())
        val original = ComposeDraft(subject = "Original")
        val incoming = ComposeDraft(subject = "Second")
        val assistant = Any()
        val actions = ScreenActions<Any, InboxScreenFrame> { frame ->
            store.inboxScreenSurface(frame, this) { _, _ -> null }
        }
        fun mounted() = InboxScreenFrame(store.uiState.value, setOf("Subject", INBOX_BODY))
        assertTrue(store.openCompose(original))
        val first = requireNotNull(actions.offer(assistant, mounted())).targets.single { it.label == "Subject" }
        assertFalse(store.openCompose(incoming))
        assertNull(actions.offer(assistant, mounted()))
        val context = InboxContextBuilder.fromState(store.uiState.value)
        assertTrue(context.sensitive)
        assertEquals("private", context.screen)
        assertEquals(original, store.uiState.value.composeDraft)
        assertEquals(incoming, store.uiState.value.pendingComposeDraft)
        store.dismissPendingComposeDraft()
        val returned = mounted()
        assertNotNull(actions.offer(assistant, returned))
        assertFalse(InboxContextBuilder.fromState(store.uiState.value).sensitive)
        assertEquals(false, actions.perform(assistant, returned, first.id, ScreenInput.Fill("Stale")))
        assertEquals(original, store.uiState.value.composeDraft)
    }

    // spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"
    @Test
    fun agentSearchAndListDoNotDiscardAnOpenDraftOrPendingReplacement() {
        val probe = FakeCloudProbe { null }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        val original = ComposeDraft(subject = "Unsent", bodyText = "Keep this")
        val incoming = ComposeDraft(toText = "next@example.test")
        assertTrue(store.openCompose(original))
        assertFalse(store.openCompose(incoming))
        for (route in listOf("search?q=invoice", "")) {
            var refusal: String? = null
            val target = VerifiedAgentOpen(
                uri = "alpha://inbox/$route",
                claimId = "unsent-$route",
                ticket = 14,
                nonce = null,
                payload = null,
                replySink = AgentOpenReplySink { _, _, _, error -> refusal = error },
            )
            assertFalse(InboxAgentOpenHandler.apply(store, target) { error("unexpected message") })
            assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, refusal)
            assertEquals(original, store.uiState.value.composeDraft)
            assertEquals(incoming, store.uiState.value.pendingComposeDraft)
            assertTrue(store.uiState.value.searchQuery.isBlank())
        }
        assertTrue(probe.requests.isEmpty())
    }

    // spec/app/inbox/drafts.md, "Story: Write a message"
    @Test
    fun replyUsesTheDisplayedThreadAndRetiredMessageActionsCannotCrossMailboxes() = runTest {
        val cache = InMemoryInboxCachePersistence()
        cache.saveAccounts(listOf("a", "b").map { GoogleMailAccount(it, "$it@example.test", true, listOf("google.gmail.triage")) })
        val probe = FakeCloudProbe { frame ->
            val data = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> """{"messages":[{"id":"m","threadId":"t","subject":"Listed"}]}"""
                AlphaCloudBrokerContract.PATH_GMAIL_THREAD -> """{"messages":[{"message":{"id":"m","threadId":"t","subject":"Read",
                    "from":"author@example.test","replyTo":"reply@example.test"},"bodyText":"Private text"},
                    {"message":{"id":"later","threadId":"t","from":"later@example.test"},"bodyText":"Later text"}]}"""
                else -> error("Unexpected request")
            }
            CloudResponseFrame(frame.callId, 200, data)
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        assertTrue(store.refreshFolderList())
        assertTrue(store.openMessage("m"))
        val previous = requireNotNull(store.uiState.value.activeSummary)
        store.openReply(previous)
        assertEquals("m", store.uiState.value.composeDraft?.replyMessageId)
        assertEquals("reply@example.test", store.uiState.value.composeDraft?.toText)
        assertEquals("Re: Read", store.uiState.value.composeDraft?.subject)
        store.closeCompose()
        assertTrue(store.answerDiscard(store.uiState.value, discard = true))
        store.selectAccount("b")
        assertTrue(store.openMessage("m"))
        val now = requireNotNull(store.uiState.value.activeSummary)
        assertEquals(previous, now)
        store.openForward(previous)
        store.openReply(previous)
        assertNull(store.uiState.value.composeDraft)
        store.openForward(now)
        assertEquals("b", store.uiState.value.composeAccountId)
        assertEquals(ComposeMode.FORWARD, store.uiState.value.composeDraft?.mode)
        val body = requireNotNull(store.uiState.value.composeDraft).bodyText
        assertTrue(body.contains("Private text"))
        assertFalse(body.contains("Later text"))
    }

    // spec/app/inbox/notices.md, "Story: Open my message from a notice"
    @Test
    fun foreignThreadRowsAndMisdirectedFallbackReadsCannotOpenTheMessage() = runTest {
        val valid = """{"message":{"id":"m","threadId":"t"},"bodyText":"A"}"""
        val foreign = """{"message":{"id":"other","threadId":"other"},"bodyText":"B"}"""
        var thread = """{"messages":[$valid,$foreign]}"""
        val probe = FakeCloudProbe { frame ->
            val result = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GMAIL_THREAD -> thread
                AlphaCloudBrokerContract.PATH_GMAIL_READ -> foreign
                else -> error("Unexpected request")
            }
            CloudResponseFrame(frame.callId, 200, result)
        }
        val client = InboxCloudClient(probe)
        assertTrue(client.readThreadOrMessage("a", "m", "t") is CloudCallResult.Failed)
        thread = """{"messages":[$valid,$valid]}"""
        assertTrue(client.readThreadOrMessage("a", "m", "t") is CloudCallResult.Failed)
        thread = """{"messages":[]}"""
        assertTrue(client.readThreadOrMessage("a", "m", "t") is CloudCallResult.Failed)
        assertEquals(1, probe.requests.count { it.path == AlphaCloudBrokerContract.PATH_GMAIL_READ })
    }

    // spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
    @Test
    fun sendConfirmationRequiresTheOperationVersionDigestAndProviderResult() {
        val success = mailReceipt("receipt", "send", "succeeded")
        assertNotNull(InboxJsonCodec.parseOperationReceipt(success))
        assertNull(InboxJsonCodec.parseOperationReceipt(success.replace("\"version\":1", "\"version\":2")))
        assertNull(InboxJsonCodec.parseOperationReceipt(success.replace(mailReviewDigest, "bad")))
        assertNull(InboxJsonCodec.parseOperationReceipt(success.replace("\"providerResult\":{}", "\"providerResult\":null")))
    }

    // spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"
    @Test
    fun backAsksOnceAndOnlyTheCurrentOwnerDialogCanDiscard() = runTest {
        val probe = FakeCloudProbe { error("A local discard must not contact Gmail") }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertTrue(store.openCompose())
        val empty = store.uiState.value
        store.closeCompose(empty)
        assertNull(store.uiState.value.composeDraft)

        val draft = ComposeDraft(bodyText = "Keep this draft")
        assertTrue(store.openCompose(draft))
        store.closeCompose(empty)
        assertFalse(store.uiState.value.discarding)
        store.closeCompose()
        val first = store.uiState.value
        assertTrue(first.discarding)
        assertTrue(first.composeDraft === draft)
        assertTrue(InboxContextBuilder.fromState(first).sensitive)
        val frame = InboxScreenFrame(first, setOf("Discard", "Keep", INBOX_BODY, INBOX_CLOSE_COMPOSE))
        assertNull(store.inboxScreenSurface(frame, this) { _, _ -> null })
        store.closeCompose()
        assertFalse(store.acceptsExternalNavigation())
        assertFalse(store.openCompose(ComposeDraft(subject = "Another draft")))
        store.updateComposeDraft { it.copy(bodyText = "Changed") }
        assertTrue(store.uiState.value === first)
        assertTrue(store.answerDiscard(first, discard = false))
        assertTrue(store.uiState.value.composeDraft === draft)

        store.closeCompose()
        assertFalse(store.answerDiscard(first, discard = true))
        val second = store.uiState.value
        assertFalse(store.answerDiscard(second.copy(), discard = true))
        assertTrue(store.answerDiscard(second, discard = true))
        assertNull(store.uiState.value.composeDraft)
        assertTrue(store.openCompose(draft.copy()))
        assertFalse(store.answerDiscard(second, discard = true))
        assertEquals(draft, store.uiState.value.composeDraft)
        assertTrue(probe.requests.isEmpty())
    }

    // spec/app/inbox/drafts.md, "Story: Find out whether a send went"
    @Test
    fun unknownSendChecksItsOwnReceiptOnceAndRequiresAnExplicitNewReview() = runTest {
        val cache = InMemoryInboxCachePersistence()
        cache.saveAccounts(listOf(GoogleMailAccount("a", "a@example.test", true, listOf("google.gmail.triage", "google.gmail.send"))))
        val attempts = mutableListOf<String>()
        val reads = mutableListOf<String>()
        val held = CompletableDeferred<Unit>()
        val probe = FakeCloudProbe { frame ->
            if (frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH) return@FakeCloudProbe CloudResponseFrame(frame.callId, 200, """{"messages":[]}""")
            val preparing = frame.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS
            val reading = frame.method == "GET"
            val id = if (reading) {
                assertEquals(mapOf("grantId" to "a"), frame.queryParams)
                assertEquals(AlphaCloudBrokerContract.operationPath(attempts.last()), frame.path)
                attempts.last().also { reads.add(it) }
            } else frame.mailOperationId()
            if (preparing) attempts.add(id) else assertEquals(attempts.last(), id)
            if (!preparing && !reading) {
                if (attempts.size == 2) held.await()
                if (attempts.size == 3) return@FakeCloudProbe null
            }
            val state = if (preparing) "prepared" else "succeeded"
            val digest = if (preparing || attempts.size == 3) mailReviewDigest else "b".repeat(64)
            CloudResponseFrame(frame.callId, 200, mailReceipt(id, "send", state, digest))
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        assertTrue(store.refreshFolderList())
        val draft = ComposeDraft(toText = "recipient@example.test", bodyText = "Keep this text")
        assertTrue(store.openCompose(draft))
        assertFalse(store.sendCurrentDraft())
        val first = store.uiState.value
        assertEquals(UNCONFIRMED_SEND_NOTICE, first.statusNotice)
        assertEquals(attempts.single(), first.unconfirmedSend)
        assertEquals(attempts, reads)
        store.clearStatusNotice()
        assertFalse(store.sendCurrentDraft())
        assertFalse(store.sendCurrentDraft(first, first.unconfirmedSend))
        store.closeCompose()
        val question = store.uiState.value
        assertEquals(first.unconfirmedSend, question.unconfirmedSend)
        assertFalse(store.sendCurrentDraft(question, first.unconfirmedSend))
        assertTrue(store.answerDiscard(question, discard = false))
        assertEquals(first.unconfirmedSend, store.uiState.value.unconfirmedSend)
        assertEquals(1, attempts.size)
        val second = async(start = CoroutineStart.UNDISPATCHED) { store.sendCurrentDraft(againAfter = first.unconfirmedSend) }
        assertTrue(store.uiState.value.isSending)
        second.cancelAndJoin()
        held.complete(Unit)
        assertEquals(draft, store.uiState.value.composeDraft)
        assertFalse(store.uiState.value.isSending)
        assertEquals(attempts[1], store.uiState.value.unconfirmedSend)
        assertFalse(store.sendCurrentDraft(againAfter = first.unconfirmedSend))
        assertTrue(store.sendCurrentDraft(againAfter = attempts[1]))
        assertEquals(3, attempts.distinct().size)
        assertEquals(listOf(attempts[0], attempts[2]), reads)
        assertNull(store.uiState.value.composeDraft)
        assertNull(store.uiState.value.unconfirmedSend)
    }

    // spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
    @Test
    fun inFlightEmailCannotBeSentTwiceOrReplacedByASecondHandoff() = runTest {
        val cache = InMemoryInboxCachePersistence()
        cache.saveAccounts(listOf(GoogleMailAccount("fixture", "sender@example.test", true, listOf("google.gmail.triage", "google.gmail.send"))))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val probe = FakeCloudProbe { frame ->
            if (frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH) {
                CloudResponseFrame(frame.callId, 200, """{"messages":[]}""")
            } else {
                started.complete(Unit)
                release.await()
                CloudResponseFrame(frame.callId, 503, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        assertTrue(store.refreshFolderList())
        val original = ComposeDraft(toText = "recipient@example.test", subject = "One attempt")
        assertTrue(store.openCompose(original))
        val attempt = async(start = CoroutineStart.UNDISPATCHED) { store.sendCurrentDraft() }
        try {
            assertTrue(started.isCompleted)
            assertTrue(store.uiState.value.isSending)
            var refusal: String? = null
            val target = VerifiedAgentOpen(
                uri = "alpha://inbox/compose?subject=Second",
                claimId = "send-busy",
                ticket = 15,
                nonce = null,
                payload = null,
                replySink = AgentOpenReplySink { _, _, _, error -> refusal = error },
            )
            assertFalse(InboxAgentOpenHandler.apply(store, target) { error("unexpected message") })
            assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, refusal)
            assertFalse(store.openCompose(ComposeDraft(subject = "Second")))
            assertNull(store.uiState.value.pendingComposeDraft)
            store.closeCompose()
            assertEquals(original, store.uiState.value.composeDraft)
            assertFalse(store.sendCurrentDraft())
            assertEquals(1, probe.requests.count { it.method == "POST" })
        } finally {
            release.complete(Unit)
        }
        assertFalse(attempt.await())
        assertFalse(store.uiState.value.isSending)
        assertEquals(original, store.uiState.value.composeDraft)
    }

    // spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"
    // spec/app/inbox/index.md, "Story: See my last list when offline"
    @Test
    fun losingTheSenderDuringRefreshCannotMoveADraftToAnotherAccount() = runTest {
        val cache = InMemoryInboxCachePersistence()
        cache.saveAccounts(listOf(GoogleMailAccount("a", "a@example.test", true, listOf("google.gmail.triage", "google.gmail.send"))))
        val a = """{"connected":true,"connectionId":"a","identity":{"email":"a@example.test"},"grantedCapabilities":["google.gmail.send","google.gmail.triage"]}"""
        val b = """{"connected":true,"connectionId":"b","identity":{"email":"b@example.test"},"grantedCapabilities":["google.gmail.triage"]}"""
        var accounts = "[$a]"
        val probe = FakeCloudProbe { frame ->
            val response = when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> accounts
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> """{"messages":[]}"""
                else -> error("Unexpected operation")
            }
            CloudResponseFrame(frame.callId, 200, response)
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        val original = ComposeDraft(toText = "recipient@example.test", bodyText = "For the first account")
        val next = ComposeDraft(toText = "other@example.test")
        assertTrue(store.openCompose(original))
        assertFalse(store.openCompose(next))
        assertTrue(store.refreshAll())
        assertEquals(original, store.uiState.value.composeDraft)
        assertEquals(next, store.uiState.value.pendingComposeDraft)
        assertTrue(store.uiState.value.composeAccount?.canSend == true)
        accounts = "[$b]"
        assertTrue(store.refreshAll())
        assertEquals("b", store.uiState.value.activeAccountId)
        assertEquals("a", store.uiState.value.composeAccountId)
        assertNull(store.uiState.value.composeAccount)
        assertFalse(store.confirmReplaceComposeDraft())
        assertEquals(next, store.uiState.value.pendingComposeDraft)
        store.dismissPendingComposeDraft()
        assertFalse(store.sendCurrentDraft())
        assertEquals(original, store.uiState.value.composeDraft)
        accounts = "[$b,$a]"
        assertTrue(store.refreshAll())
        assertEquals("a", store.uiState.value.composeAccount?.connectionId)
        assertEquals(original, store.uiState.value.composeDraft)
        accounts = """[{"connected":true,"connectionId":"a","identity":{"email":"a@example.test"},"grantedCapabilities":["google.gmail.triage"]}]"""
        assertTrue(store.refreshAll())
        assertEquals(original, store.uiState.value.composeDraft)
        assertEquals(false, store.uiState.value.composeAccount?.canSend)
        assertFalse(store.sendCurrentDraft())
        store.closeCompose()
        val beforeSwitch = store.uiState.value
        assertTrue(beforeSwitch.discarding)
        accounts = "[$b]"
        assertTrue(store.refreshAll())
        assertFalse(store.uiState.value.discarding)
        assertFalse(store.answerDiscard(beforeSwitch, discard = true))
        assertEquals(original, store.uiState.value.composeDraft)
        assertTrue(probe.requests.none { it.method == "POST" })
        store.closeCompose()
        assertTrue(store.answerDiscard(store.uiState.value, discard = true))
        assertTrue(store.openCompose(next))
        assertEquals("b", store.uiState.value.composeAccount?.connectionId)
        accounts = """[{"connected":true,"connectionId":"b","identity":{"email":"b@example.test"},"linkedAt":"2026-12-01T00:00:00Z","grantedCapabilities":["google.gmail.triage","google.gmail.send"]}]"""
        assertTrue(store.refreshAll())
        assertNull(store.uiState.value.composeDraft)
        assertFalse(store.sendCurrentDraft())
        assertTrue(store.openCompose(next))
        accounts = """[{"connected":true,"connectionId":"b","identity":{"email":"other@example.test"},"linkedAt":"2026-12-01T00:00:00Z","grantedCapabilities":["google.gmail.triage","google.gmail.send"]}]"""
        assertTrue(store.refreshAll())
        assertNull(store.uiState.value.composeDraft)
        assertTrue(store.openCompose(next))
        val reviewed = store.uiState.value
        accounts = "[$a,$a]"
        assertFalse(store.refreshAll())
        assertEquals(InboxConnectionStatus.OFFLINE_CACHE, store.uiState.value.connectionStatus)
        assertEquals(reviewed.activeAccount, store.uiState.value.activeAccount)
        assertEquals(reviewed.composeSender, store.uiState.value.composeSender)
        assertEquals(next, store.uiState.value.composeDraft)
        assertEquals(reviewed.accounts, cache.loadAccounts())
        assertFalse(store.sendCurrentDraft(reviewed))
        assertFalse(store.sendCurrentDraft())
        assertTrue(probe.requests.none { it.method == "POST" })
        accounts = "[]"
        assertTrue(store.refreshAll())
        assertNull(store.uiState.value.activeAccount)
        assertNull(store.uiState.value.composeDraft)
        assertFalse(store.sendCurrentDraft())
        assertTrue(probe.requests.none { it.method == "POST" })
    }

    // spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
    @Test
    fun lateSuccessDoesNotRemoveADifferentAccountsDraftWithTheSameId() = runTest {
        val cache = InMemoryInboxCachePersistence()
        cache.saveAccounts(listOf("a", "b").map { GoogleMailAccount(it, "$it@example.test", true, listOf("google.gmail.triage", "google.gmail.send")) })
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val probe = FakeCloudProbe { frame ->
            val response = when {
                frame.path == AlphaCloudBrokerContract.PATH_GMAIL_DRAFTS ->
                    """{"drafts":[{"draftId":"same","messageId":"one","subject":"Separate draft"}]}"""
                frame.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS || frame.path.endsWith("/dispatch") -> {
                    val requestId = frame.mailOperationId()
                    val status = if (frame.path.endsWith("/dispatch")) {
                        started.complete(Unit)
                        release.await()
                        "succeeded"
                    } else "prepared"
                    mailReceipt(requestId, "send", status)
                }
                else -> error("Unexpected operation")
            }
            CloudResponseFrame(frame.callId, 200, response)
        }
        val store = InboxStore(InboxCloudClient(probe), cache)
        assertTrue(store.selectFolder(MailFolder.DRAFTS))
        assertTrue(store.openCompose(ComposeDraft(toText = "recipient@example.test", bodyText = "From A")))
        val other = ComposeDraft(toText = "recipient@example.test", draftId = "same", expectedDigest = "v1")
        val attempt = async(start = CoroutineStart.UNDISPATCHED) { store.sendCurrentDraft() }
        try {
            assertTrue(started.isCompleted)
            store.selectAccount("b")
            assertEquals("b", store.uiState.value.activeAccountId)
            assertTrue(store.openCompose(other))
        } finally {
            release.complete(Unit)
        }
        assertTrue(attempt.await())
        assertFalse(store.uiState.value.isSending)
        assertEquals(other, store.uiState.value.composeDraft)
        assertEquals("same", store.uiState.value.messages.single().draftId)
        assertEquals("same", cache.loadFolderMessages("b", MailFolder.DRAFTS).single().draftId)
    }

    // spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"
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
        assertFalse(store.openCompose(pending.copy(subject = "Do not replace the pending choice")))
        assertFalse(store.confirmReplaceComposeDraft(pending.copy()))
        store.updateComposeDraft { it.copy(bodyText = "Hidden mutation") }
        store.closeCompose()
        assertFalse(store.uiState.value.discarding)
        assertTrue(store.uiState.value.pendingComposeDraft === pending)
        assertTrue(store.uiState.value.composeDraft === preserved)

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
        assertTrue(store.answerDiscard(store.uiState.value, discard = true))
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

    // spec/app/inbox/drafts.md, "Story: Write a message"
    @Test
    fun coldStartComposeBindsOfflineSingleAccountAllowsMultiAccountChoiceAndClearsSendingOnFailure() = runTest {
        val offlineCache = InMemoryInboxCachePersistence()
        val offlineStore = InboxStore(
            InboxCloudClient(FakeCloudProbe(isConnected = false) { null }),
            offlineCache,
        )
        assertTrue(offlineStore.openCompose(ComposeDraft(toText = "a@example.test", bodyText = "Offline")))
        assertNull(offlineStore.uiState.value.composeAccountId)
        offlineCache.saveAccounts(listOf(GoogleMailAccount("solo", "solo@example.test", true, listOf("google.gmail.triage"))))
        assertFalse(offlineStore.refreshAll())
        assertEquals("solo", offlineStore.uiState.value.composeAccountId)
        assertEquals("solo", offlineStore.uiState.value.composeAccount?.connectionId)

        val multiCache = InMemoryInboxCachePersistence()
        val a = """{"connected":true,"connectionId":"a","identity":{"email":"a@example.test"},"grantedCapabilities":["google.gmail.triage","google.gmail.send"]}"""
        val b = """{"connected":true,"connectionId":"b","identity":{"email":"b@example.test"},"grantedCapabilities":["google.gmail.triage","google.gmail.send"]}"""
        var accounts = "[$a,$b]"
        val throwingProbe = FakeCloudProbe { frame ->
            when (frame.path) {
                AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS -> CloudResponseFrame(frame.callId, 200, accounts)
                AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> CloudResponseFrame(frame.callId, 200, """{"messages":[]}""")
                AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS -> throw IllegalStateException("transport boom")
                else -> error("Unexpected operation")
            }
        }
        val multiStore = InboxStore(InboxCloudClient(throwingProbe), multiCache)
        assertTrue(multiStore.openCompose(ComposeDraft(toText = "dest@example.test", bodyText = "Pick sender")))
        assertTrue(multiStore.refreshAll())
        assertNull(multiStore.uiState.value.composeAccountId)
        assertNull(multiStore.uiState.value.composeAccount)
        assertEquals(listOf("a", "b"), multiStore.uiState.value.senderChoices.map { it.connectionId })
        accounts = "[$a]"
        assertTrue(multiStore.refreshAll())
        assertNull(multiStore.uiState.value.composeAccount)
        assertFalse(multiStore.sendCurrentDraft())
        assertEquals("a", multiStore.uiState.value.senderChoices.single().connectionId)
        multiStore.selectAccount("a")
        assertTrue(multiStore.uiState.value.senderChoices.isEmpty())
        assertEquals("a", multiStore.uiState.value.composeAccountId)
        assertEquals("a", multiStore.uiState.value.composeAccount?.connectionId)
        val failure = runCatching { multiStore.sendCurrentDraft() }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertFalse(multiStore.uiState.value.isSending)
    }
}

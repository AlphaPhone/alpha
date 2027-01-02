package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxActionsAndDraftsTest {

    private class ScriptedCloudProbe(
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

    private class RecordingAttachmentSink(
        private val resultFactory: suspend (String, String, ByteArray) -> AttachmentSaveResult = { name, _, _ ->
            AttachmentSaveResult.Saved(name)
        },
    ) : InboxAttachmentSink {
        data class SavedEntry(val fileName: String, val mimeType: String, val bytes: ByteArray)

        val entries = mutableListOf<SavedEntry>()

        override suspend fun saveToDownloads(
            fileName: String,
            mimeType: String,
            bytes: ByteArray,
        ): AttachmentSaveResult {
            val result = resultFactory(fileName, mimeType, bytes)
            if (result is AttachmentSaveResult.Saved) {
                entries += SavedEntry(fileName, mimeType, bytes.copyOf())
            }
            return result
        }
    }

    private fun accountsJson(grantId: String = "grant-1", email: String = "you@gmail.example"): String = """
        [
          {
            "connected": true,
            "connectionId": "$grantId",
            "identity": {"email": "$email"},
            "grantedCapabilities": ["google.gmail.triage","google.gmail.manage","google.gmail.send","google.gmail.drafts"],
            "linkedAt": "2026-12-01T00:00:00Z"
          }
        ]
    """.trimIndent()

    private fun prepareOrDispatchResponse(frame: CloudRequestFrame, review: String = ""): CloudResponseFrame? {
        val body = frame.bodyJson.orEmpty()
        if (frame.method == "POST" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS) {
            val reqId = frame.mailOperationId()
            val kind = Regex(""""kind":"([^"]+)"""").find(body)!!.groupValues[1]
            return CloudResponseFrame(
                frame.callId,
                200,
                mailReceipt(reqId, kind, "prepared", review = review),
            )
        }
        if (frame.method == "POST" && frame.path.startsWith(AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS) && frame.path.endsWith("/dispatch")) {
            val reqId = frame.mailOperationId()
            val kind = Regex(""""kind":"([^"]+)"""").find(body)!!.groupValues[1]
            return CloudResponseFrame(
                frame.callId,
                200,
                mailReceipt(reqId, kind, "succeeded"),
            )
        }
        return null
    }

    @Test
    fun attachmentFilenameAndMimeSanitizationPreventsTraversalAndPreservesExtension() {
        assertEquals(
            "report.pdf",
            InboxAttachmentUtils.sanitizeAttachmentFileName("../../etc/evil/report.pdf", "application/pdf"),
        )
        assertEquals(
            "sheet.csv",
            InboxAttachmentUtils.sanitizeAttachmentFileName("C:\\Users\\bad\\..\\sheet.csv", "text/csv"),
        )
        assertEquals(
            "attachment.pdf",
            InboxAttachmentUtils.sanitizeAttachmentFileName("../../../..", "application/pdf"),
        )
        assertEquals(
            "attachment.bin",
            InboxAttachmentUtils.sanitizeAttachmentFileName("   \u0000\u0007..   ", "invalid mime"),
        )
        assertEquals(
            "hidden.txt",
            InboxAttachmentUtils.sanitizeAttachmentFileName("...hidden.txt", "text/plain"),
        )
        val longName = "${"a".repeat(140)}.pdf"
        val truncated = InboxAttachmentUtils.sanitizeAttachmentFileName(longName, "application/pdf")
        assertTrue(truncated.length <= 120)
        assertTrue(truncated.endsWith(".pdf"))

        assertEquals("application/pdf", InboxAttachmentUtils.sanitizeMimeType("Application/PDF; charset=utf-8"))
        assertEquals("application/octet-stream", InboxAttachmentUtils.sanitizeMimeType("bad/type/extra"))
    }

    @Test
    fun attachmentDecoderHandlesStandardUrlSafeAndEnforcesFiveMibCap() {
        val raw = "Alpha attachment payload 2026".toByteArray(StandardCharsets.UTF_8)
        val stdB64 = Base64.getEncoder().encodeToString(raw)
        val urlB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)

        assertArrayEquals(raw, InboxAttachmentUtils.decodeAttachmentBytes(stdB64))
        assertArrayEquals(raw, InboxAttachmentUtils.decodeAttachmentBytes(urlB64))
        assertNull(InboxAttachmentUtils.decodeAttachmentBytes("not!valid@base64"))
        assertNull(InboxAttachmentUtils.decodeAttachmentBytes(""))

        val oversized = ByteArray(MAX_ATTACHMENT_BYTES + 1) { 0x2A }
        val oversizedB64 = Base64.getEncoder().encodeToString(oversized)
        assertNull(InboxAttachmentUtils.decodeAttachmentBytes(oversizedB64))
    }

    @Test
    fun downloadAttachmentFetchesCloudPayloadSanitizesAndSavesToDownloads() = runTest {
        val payload = "%PDF-1.7 Alpha term sheet".toByteArray(StandardCharsets.UTF_8)
        val payloadB64 = Base64.getEncoder().encodeToString(payload)
        val sink = RecordingAttachmentSink()
        val probe = ScriptedCloudProbe { frame ->
            when {
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    CloudResponseFrame(frame.callId, 200, accountsJson())
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH ->
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "messages": [
                                {
                                  "id": "m1",
                                  "threadId": "t1",
                                  "subject": "Term sheet",
                                  "from": "Jordan <jordan@northpoint.example>",
                                  "to": ["you@gmail.example"],
                                  "snippet": "See attached.",
                                  "receivedAt": "2026-12-10T10:00:00Z",
                                  "labels": ["INBOX"],
                                  "isUnread": false,
                                  "hasAttachments": true,
                                  "metadata": {"historyId": "777"}
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_ATTACHMENT ->
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "version": 1,
                              "messageId": "m1",
                              "historyId": "777",
                              "partId": "p-1",
                              "name": "../../Term sheet v3.pdf",
                              "mimeType": "application/pdf",
                              "size": ${payload.size},
                              "dataBase64": "$payloadB64"
                            }
                        """.trimIndent(),
                    )
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence(), attachmentSink = sink)
        assertTrue(store.refreshAll())

        val tooBig = MailAttachment(partId = "p-big", name = "huge.zip", mimeType = "application/zip", sizeBytes = MAX_ATTACHMENT_BYTES + 10L)
        assertFalse(store.downloadAttachment("m1", tooBig))
        assertEquals("Attachment exceeds 5 MB limit", store.uiState.value.statusNotice)
        assertTrue(probe.requests.none { it.path == AlphaCloudBrokerContract.PATH_GMAIL_ATTACHMENT })

        val att = MailAttachment(partId = "p-1", name = "Term sheet v3.pdf", mimeType = "application/pdf", sizeBytes = payload.size.toLong())
        assertTrue(store.downloadAttachment("m1", att))
        assertNull(store.uiState.value.downloadingAttachmentKey)
        assertEquals("Saved Term sheet v3.pdf to Files / Downloads", store.uiState.value.statusNotice)
        assertEquals(1, sink.entries.size)
        assertEquals("Term sheet v3.pdf", sink.entries.single().fileName)
        assertEquals("application/pdf", sink.entries.single().mimeType)
        assertArrayEquals(payload, sink.entries.single().bytes)

        val attReq = probe.requests.first { it.path == AlphaCloudBrokerContract.PATH_GMAIL_ATTACHMENT }
        assertEquals("grant-1", attReq.queryParams["grantId"])
        assertEquals("m1", attReq.queryParams["messageId"])
        assertEquals("p-1", attReq.queryParams["partId"])
        assertEquals("777", attReq.queryParams["historyId"])

        val nested = InboxJsonCodec.parseDownloadedAttachment(
            """{"attachment":{"partId":"p2","name":"note.txt","mimeType":"text/plain","size":4,"dataBase64":"dGVzdA=="}}""",
        )
        assertNotNull(nested)
        assertEquals("note.txt", nested!!.name)
        assertFalse(store.downloadAttachment("m1", att.copy(sizeBytes = att.sizeBytes + 1)))
        assertEquals(1, sink.entries.size)
        assertNull(store.uiState.value.downloadingAttachmentKey)

    }

    @Test
    fun downloadAttachmentRethrowsCancellationAndClearsInFlightState() = runTest {
        val probe = ScriptedCloudProbe { frame ->
            when {
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    CloudResponseFrame(frame.callId, 200, accountsJson())
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH ->
                    CloudResponseFrame(frame.callId, 200, """{"messages":[]}""")
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_ATTACHMENT ->
                    throw CancellationException("user cancelled")
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence(), attachmentSink = RecordingAttachmentSink())
        assertTrue(store.refreshAll())

        var caughtCancellation = false
        try {
            store.downloadAttachment("m1", MailAttachment("p1", "doc.pdf", "application/pdf", 120L))
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
        assertNull(store.uiState.value.downloadingAttachmentKey)
    }

    // spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
    @Test
    fun draftsFolderLoadsFromDraftsEndpointAndNeverSendsAnUnboundCopy() = runTest {
        var draftReachable = false
        var draftThreaded = true
        val probe = ScriptedCloudProbe { frame ->
            prepareOrDispatchResponse(frame)?.let { return@ScriptedCloudProbe it }
            when {
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    CloudResponseFrame(frame.callId, 200, accountsJson())
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH ->
                    CloudResponseFrame(frame.callId, 200, """{"messages":[]}""")
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_DRAFTS ->
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "version": 1,
                              "drafts": [
                                {
                                  "draftId": "d-42",
                                  "messageId": "dm-42",
                                  "subject": "Quarterly plan",
                                  "to": ["alex@northpoint.example"],
                                  "snippet": "Sharing the Q1 outline",
                                  "updatedAt": "2026-12-10T11:30:00Z"
                                }
                              ],
                              "nextPageToken": null
                            }
                        """.trimIndent(),
                    )
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_DRAFT ->
                    if (!draftReachable) null else CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "version": 1,
                              "id": "d-42",
                              "messageId": "dm-42",
                              "providerDigest": "sha-draft-42",
                              "content": {
                                "to": ["alex@northpoint.example"],
                                "cc": ["sam@northpoint.example"],
                                "bcc": [],
                                "subject": "Quarterly plan",
                                "bodyText": "Sharing the Q1 outline in full.",
                                "plainText": true,
                                "threaded": $draftThreaded,
                                "attachmentCount": 0
                              }
                            }
                        """.trimIndent(),
                    )
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertTrue(store.refreshAll())

        store.selectFolder(MailFolder.DRAFTS)
        assertEquals(MailFolder.DRAFTS, store.uiState.value.folder)
        assertEquals(1, store.uiState.value.messages.size)
        val draftRow = store.uiState.value.messages.single()
        assertEquals("d-42", draftRow.draftId)
        assertEquals("dm-42", draftRow.id)
        assertTrue(probe.requests.any { it.path == AlphaCloudBrokerContract.PATH_GMAIL_DRAFTS && it.queryParams["grantId"] == "grant-1" })

        assertFalse(store.openMessage("dm-42"))
        assertNull(store.uiState.value.composeDraft)
        assertEquals(1, store.uiState.value.messages.size)

        draftReachable = true
        assertFalse(store.openMessage("dm-42"))
        assertNull(store.uiState.value.composeDraft)

        draftThreaded = false
        assertTrue(store.openMessage("dm-42"))
        val draft = store.uiState.value.composeDraft
        assertNotNull(draft)
        assertNull(store.uiState.value.selectedMessageId)
        assertEquals("alex@northpoint.example", draft!!.toText)
        assertEquals("sam@northpoint.example", draft.ccText)
        assertEquals("Quarterly plan", draft.subject)
        assertEquals("Sharing the Q1 outline in full.", draft.bodyText)
        assertEquals("d-42", draft.draftId)
        assertEquals("sha-draft-42", draft.expectedDigest)

        assertFalse(store.sendCurrentDraft())
        assertEquals(SAVED_DRAFT_NOTICE, store.uiState.value.statusNotice)
        assertEquals(draft, store.uiState.value.composeDraft)
        assertEquals(draftRow, store.uiState.value.messages.single())
        assertTrue(probe.requests.none { it.method == "POST" })
    }

    // spec/app/inbox/message.md, "Opening a row reads the exact message chosen while its account may be read"
    @Test
    fun trashFolderQueriesInTrashAndRestoreDispatchesUntrash() = runTest {
        val probe = ScriptedCloudProbe { frame ->
            prepareOrDispatchResponse(frame)?.let { return@ScriptedCloudProbe it }
            when {
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    CloudResponseFrame(frame.callId, 200, accountsJson())
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH -> {
                    if (frame.queryParams["query"]?.contains("in:trash") == true) {
                        CloudResponseFrame(
                            frame.callId,
                            200,
                            """
                                {
                                  "messages": [
                                    {
                                      "id": "tr-1",
                                      "threadId": "tt-1",
                                      "subject": "Old receipt",
                                      "from": "Billing <billing@shop.example>",
                                      "to": ["you@gmail.example"],
                                      "snippet": "Receipt #99",
                                      "receivedAt": "2026-12-09T09:00:00Z",
                                      "labels": ["TRASH"],
                                      "isUnread": false,
                                      "metadata": {"historyId": "301"}
                                    }
                                  ]
                                }
                            """.trimIndent(),
                        )
                    } else {
                        CloudResponseFrame(frame.callId, 200, """{"messages":[]}""")
                    }
                }
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_THREAD ->
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "messages": [
                                {
                                  "message": {
                                    "id": "tr-1",
                                    "threadId": "tt-1",
                                    "subject": "Old receipt",
                                    "from": "Billing <billing@shop.example>",
                                    "to": ["you@gmail.example"],
                                    "snippet": "Receipt #99",
                                    "receivedAt": "2026-12-09T09:00:00Z",
                                    "labels": ["TRASH"],
                                    "isUnread": false,
                                    "metadata": {"historyId": "301"}
                                  },
                                  "bodyText": "Receipt #99 paid."
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertTrue(store.refreshAll())

        store.selectFolder(MailFolder.TRASH)
        assertEquals(MailFolder.TRASH, store.uiState.value.folder)
        assertEquals(1, store.uiState.value.messages.size)
        assertTrue(probe.requests.any { it.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH && it.queryParams["query"] == "in:trash" })

        assertTrue(store.openMessage("tr-1"))
        store.closeMessage()
        val caller = Any()
        val actions = ScreenActions<Any, InboxScreenFrame> { before ->
            store.inboxScreenSurface(before, this) { expected, matches ->
                val live = store.uiState.value
                if (live.composeDraft != null) {
                    val compose = InboxScreenFrame(live, setOf(INBOX_CLOSE_COMPOSE), visit = before.visit)
                    true.takeIf { live === expected && matches(compose) }
                } else {
                    val body = live.threadMessages.single()
                    fun drawn(rendered: MailFullMessage?) =
                        matches(InboxScreenFrame(live, setOf("Back"), visit = before.visit, body = rendered))
                    assertFalse(drawn(null))
                    assertFalse(drawn(body.copy(previewOnly = true)))
                    assertFalse(drawn(body.copy(summary = body.summary.copy(id = "other"))))
                    true.takeIf { live === expected && drawn(body) }
                }
            }
        }
        val list = store.uiState.value
        val visit = InboxVisit()
        fun mounted() = InboxScreenFrame(
            list, setOf(INBOX_OPTIONS), visit = visit, rows = listOf(MountedInboxRow(1, list.messages.single())),
        )
        fun offeredRow(frame: InboxScreenFrame) = requireNotNull(actions.offer(caller, frame)).targets.single {
            it.role == AlphaIpcContract.REVIEWED_ROW_ROLE && it.label == "Open email in position 1"
        }
        val original = mounted()
        val stale = offeredRow(original)
        val fresh = mounted()
        assertEquals(false, actions.perform(caller, fresh, stale.id, ScreenInput.Press))
        assertNull(store.uiState.value.selectedMessageId)
        val row = offeredRow(fresh)
        assertEquals(true, actions.perform(caller, fresh, row.id, ScreenInput.Press))
        assertEquals("tr-1", store.uiState.value.selectedMessageId)
        assertEquals(false, actions.perform(caller, fresh, row.id, ScreenInput.Press))
        val message = InboxScreenFrame(store.uiState.value, setOf("Restore to Inbox", "Forward"), visit = fresh.visit)
        val offer = requireNotNull(actions.offer(caller, message))
        assertTrue(offer.targets.any { it.label == "Restore to Inbox" })
        val forward = offer.targets.single { it.label == "Forward" }
        assertEquals(true, actions.perform(caller, message, forward.id, ScreenInput.Press))
        assertEquals(ComposeMode.FORWARD, store.uiState.value.composeDraft?.mode)
        store.closeCompose()
        assertTrue(store.answerDiscard(store.uiState.value, discard = true))

        assertTrue(store.restoreMessage("tr-1"))
        assertTrue(store.uiState.value.messages.isEmpty())
        assertNull(store.uiState.value.selectedMessageId)
        assertEquals("Restored to Inbox", store.uiState.value.statusNotice)
        assertTrue(probe.requests.any {
            it.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS && it.bodyJson.orEmpty().contains(""""kind":"untrash"""")
        })
    }

    @Test
    fun forwardModePrefillsSubjectAndQuotedBodyAndSendsForwardProposal() = runTest {
        var reviewedAttachments = """[{"partId":"2","name":"timeline.pdf","mimeType":"application/pdf","size":2048}]"""
        val probe = ScriptedCloudProbe { frame ->
            prepareOrDispatchResponse(frame, ""","review":{"forwardedAttachments":$reviewedAttachments}""")?.let { return@ScriptedCloudProbe it }
            when {
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    CloudResponseFrame(frame.callId, 200, accountsJson())
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH ->
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "messages": [
                                {
                                  "id": "m-fwd",
                                  "threadId": "t-fwd",
                                  "subject": "Launch timeline",
                                  "from": "Maya Lin <maya@alpha.example>",
                                  "to": ["you@gmail.example"],
                                  "snippet": "Shipping next Friday.",
                                  "receivedAt": "2026-12-10T15:00:00Z",
                                  "labels": ["INBOX"],
                                  "isUnread": false,
                                  "metadata": {"historyId": "410"}
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_THREAD ->
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "messages": [
                                {
                                  "message": {
                                    "id": "m-fwd",
                                    "threadId": "t-fwd",
                                    "subject": "Launch timeline",
                                    "from": "Maya Lin <maya@alpha.example>",
                                    "to": ["you@gmail.example"],
                                    "snippet": "Shipping next Friday.",
                                    "receivedAt": "2026-12-10T15:00:00Z",
                                    "labels": ["INBOX"],
                                    "isUnread": false,
                                    "metadata": {"historyId": "410"}
                                  },
                                  "bodyText": "Shipping next Friday on schedule.",
                                  "attachments": [{"partId": "2", "name": "timeline.pdf", "mimeType": "application/pdf", "size": 2048}]
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertTrue(store.refreshAll())
        assertTrue(store.openMessage("m-fwd"))

        val summary = store.uiState.value.threadMessages.single().summary
        store.openForward(summary)
        val draft = store.uiState.value.composeDraft
        assertNotNull(draft)
        assertEquals(ComposeMode.FORWARD, draft!!.mode)
        assertEquals(listOf("timeline.pdf"), draft.forwardAttachments?.attachments?.map { it.name })
        assertEquals("", draft.toText)
        assertEquals("Fwd: Launch timeline", draft.subject)
        assertNull(draft.replyMessageId)
        assertTrue(draft.bodyText.contains("---------- Forwarded message ----------"))
        assertTrue(draft.bodyText.contains("From: Maya Lin <maya@alpha.example>"))
        assertTrue(draft.bodyText.contains("Shipping next Friday on schedule."))

        store.openForward(summary.copy(subject = "Fwd: Launch timeline"))
        assertEquals("Fwd: Launch timeline", store.uiState.value.composeDraft!!.subject)

        store.updateComposeDraft { it.copy(toText = "partner@alpha.example") }
        reviewedAttachments = """[{"partId":"2","name":"timeline-v2.pdf","mimeType":"application/pdf","size":2048}]"""
        assertFalse(store.sendCurrentDraft())
        assertTrue(probe.requests.none { it.path.endsWith("/dispatch") })
        assertNotNull(store.uiState.value.composeDraft)

        reviewedAttachments = """[{"partId":"2","name":"timeline.pdf","mimeType":"application/pdf","size":2048}]"""
        assertTrue(store.sendCurrentDraft())
        val sendReq = probe.requests.first {
            it.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS && it.bodyJson.orEmpty().contains(""""kind":"send"""")
        }
        assertTrue(sendReq.bodyJson.orEmpty().contains(""""mode":"forward""""))
        assertFalse(sendReq.bodyJson.orEmpty().contains(""""replyMessageId""""))
        assertTrue(
            sendReq.bodyJson.orEmpty().contains(
                """"forwardAttachments":{"messageId":"m-fwd","historyId":"410","partIds":["2"]}""",
            ),
        )
    }

    @Test
    fun archiveAndTrashSupportUndoRollbackAndRestoreOnFailure() = runTest {
        var failNextOperation = false
        val probe = ScriptedCloudProbe { frame ->
            if (failNextOperation && frame.path.startsWith(AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS)) {
                failNextOperation = false
                return@ScriptedCloudProbe CloudResponseFrame(frame.callId, 503, "{}")
            }
            prepareOrDispatchResponse(frame)?.let { return@ScriptedCloudProbe it }
            when {
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    CloudResponseFrame(frame.callId, 200, accountsJson())
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH ->
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "messages": [
                                {
                                  "id": "m1",
                                  "threadId": "t1",
                                  "subject": "First",
                                  "from": "Alice <alice@alpha.example>",
                                  "to": ["you@gmail.example"],
                                  "snippet": "One",
                                  "receivedAt": "2026-12-10T10:00:00Z",
                                  "labels": ["INBOX"],
                                  "isUnread": false,
                                  "metadata": {"historyId": "101"}
                                },
                                {
                                  "id": "m2",
                                  "threadId": "t2",
                                  "subject": "Second",
                                  "from": "Bob <bob@alpha.example>",
                                  "to": ["you@gmail.example"],
                                  "snippet": "Two",
                                  "receivedAt": "2026-12-10T09:00:00Z",
                                  "labels": ["INBOX"],
                                  "isUnread": false,
                                  "metadata": {"historyId": "102"}
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_THREAD -> {
                    val id = if (frame.queryParams["threadId"] == "t1") "m1" else "m2"
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """{"historyId":"999","messages":[{"message":{"id":"$id","threadId":"${frame.queryParams["threadId"]}","subject":"S","from":"a@alpha.example","labels":[],"metadata":{"historyId":"2${id.last()}"}},"bodyText":""}]}""",
                    )
                }
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertTrue(store.refreshAll())
        assertEquals(listOf("m1", "m2"), store.uiState.value.messages.map { it.id })

        assertTrue(store.archiveMessage("m1"))
        assertEquals(listOf("m2"), store.uiState.value.messages.map { it.id })
        assertEquals("unarchive", store.uiState.value.pendingUndo?.undoKind)
        assertEquals("Archived conversation", store.uiState.value.statusNotice)

        val list = InboxScreenFrame(store.uiState.value, setOf(INBOX_NEW, "Undo"))
        val surface = requireNotNull(store.inboxScreenSurface(list, this) { _, _ -> null })
        assertTrue(surface.controls.any { it.label == "Undo" })

        assertTrue(store.undoLastAction())
        assertEquals(listOf("m1", "m2"), store.uiState.value.messages.map { it.id })
        assertNull(store.uiState.value.pendingUndo)
        assertEquals("Restored to Inbox", store.uiState.value.statusNotice)
        assertTrue(probe.requests.any {
            it.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS &&
                it.bodyJson.orEmpty().contains(""""kind":"unarchive","messageId":"m1","expectedHistoryId":"21"""")
        })

        assertTrue(store.trashMessage("m2"))
        assertEquals(listOf("m1"), store.uiState.value.messages.map { it.id })
        assertEquals("untrash", store.uiState.value.pendingUndo?.undoKind)
        assertTrue(store.undoLastAction())
        assertEquals(listOf("m1", "m2"), store.uiState.value.messages.map { it.id })
        assertTrue(probe.requests.any {
            it.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS &&
                it.bodyJson.orEmpty().contains(""""kind":"untrash","messageId":"m2","expectedHistoryId":"22"""")
        })

        failNextOperation = true
        assertFalse(store.archiveMessage("m1"))
        assertEquals(listOf("m1", "m2"), store.uiState.value.messages.map { it.id })
        assertNull(store.uiState.value.pendingUndo)
    }

    @Test
    fun archiveCancellationRollsBackOptimisticRemovalAndRethrows() = runTest {
        val probe = ScriptedCloudProbe { frame ->
            when {
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS ->
                    CloudResponseFrame(frame.callId, 200, accountsJson())
                frame.method == "GET" && frame.path == AlphaCloudBrokerContract.PATH_GMAIL_SEARCH ->
                    CloudResponseFrame(
                        frame.callId,
                        200,
                        """
                            {
                              "messages": [
                                {
                                  "id": "m1",
                                  "threadId": "t1",
                                  "subject": "Keep me",
                                  "from": "Alice <alice@alpha.example>",
                                  "to": ["you@gmail.example"],
                                  "snippet": "Hello",
                                  "receivedAt": "2026-12-10T10:00:00Z",
                                  "labels": ["INBOX"],
                                  "isUnread": false,
                                  "metadata": {"historyId": "101"}
                                }
                              ]
                            }
                        """.trimIndent(),
                    )
                frame.path == AlphaCloudBrokerContract.PATH_GMAIL_OPERATIONS ->
                    throw CancellationException("cancelled")
                else -> CloudResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = InboxStore(InboxCloudClient(probe), InMemoryInboxCachePersistence())
        assertTrue(store.refreshAll())

        var cancelled = false
        try {
            store.archiveMessage("m1")
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals(listOf("m1"), store.uiState.value.messages.map { it.id })
        assertFalse(store.uiState.value.isOperating)
    }
}

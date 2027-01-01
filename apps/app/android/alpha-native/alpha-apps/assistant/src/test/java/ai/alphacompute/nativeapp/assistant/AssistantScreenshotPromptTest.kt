package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AssistantSendFailure
import ai.alphacompute.nativeapp.common.ipc.AssistantSendProblem
import ai.alphacompute.nativeapp.common.ipc.AssistantAgentReply
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.ChatImageAttachment
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantScreenshotPromptTest {

    private fun sampleShot(id: String, uri: String = "content://media/external/images/media/99"): AssistantScreenshotAttachment {
        val base64 = "AQIDBA=="
        return AssistantScreenshotAttachment(
            id = id,
            displayName = "Screenshot_01.jpg",
            mimeType = "image/jpeg",
            base64Data = base64,
            dataUrl = AssistantScreenshotCodec.buildDataUrl("image/jpeg", base64),
            width = 1080,
            height = 2048,
            byteSize = 4,
            sourceUri = uri,
        )
    }

    @Test
    fun shareParserAlignsWithSystemUiExtraKeepsSubjectOutOfDraftAndBlocksSelfCapture() {
        assertEquals("ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT", AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT)
        assertEquals("ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE", AssistantScreenshotCodec.EXTRA_SCREENSHOT_SOURCE_PACKAGE)

        val addToChat = AssistantShareIntentParser.extractSharePayload(
            action = AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT,
            mimeType = "image/png",
            subject = "Screenshot from Settings",
            text = null,
            streamUris = listOf(
                "content://com.android.systemui.fileprovider/screenshots/s1.png",
                "file:///sdcard/evil.png",
            ),
            sourcePackage = "com.android.settings",
        )
        assertNotNull(addToChat)
        assertTrue(addToChat!!.isScreenshotAction)
        assertFalse(addToChat.blockedSelfCapture)
        assertEquals(listOf("content://com.android.systemui.fileprovider/screenshots/s1.png"), addToChat.imageUris)
        assertEquals("", addToChat.draftText)
        assertEquals("Screenshot from Settings", addToChat.suggestedDisplayName)

        val selfBlocked = AssistantShareIntentParser.extractSharePayload(
            action = AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT,
            mimeType = "image/png",
            subject = "Screenshot",
            text = null,
            streamUris = listOf("content://com.android.systemui.fileprovider/screenshots/self.png"),
            sourcePackage = "ai.alphacompute.native.assistant",
        )
        assertNotNull(selfBlocked)
        assertTrue(selfBlocked!!.blockedSelfCapture)
        assertTrue(selfBlocked.imageUris.isEmpty())
    }

    @Test
    fun aRestoredOrHistoricalLaunchCannotStartAnotherHandoff() {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        assertTrue(AssistantActivity.shouldConsumeLaunch(flags))
        assertFalse(AssistantActivity.shouldConsumeLaunch(flags, restored = true))
        val history = flags or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        assertFalse(AssistantActivity.shouldConsumeLaunch(history))
        assertFalse(AssistantActivity.shouldConsumeLaunch(history, restored = true))
    }

    @Test
    fun eitherSelfCaptureSourceBlocksTheWholeShareEvenWithAConflictingAlias() {
        val sources = listOf(
            "ai.alphacompute.native.assistant" to "com.android.settings",
            "com.android.settings" to " ai.alphacompute.os.overlay ",
        )
        val actions = listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT)
        for (action in actions) {
            for ((source, alternate) in sources) {
                val blocked = requireNotNull(AssistantShareIntentParser.extractSharePayload(
                    action = action,
                    mimeType = "image/png",
                    subject = "Private title",
                    text = "Private caption",
                    streamUris = listOf("content://media/external/images/media/99"),
                    sourcePackage = source,
                    alternateSourcePackage = alternate,
                ))
                assertTrue(blocked.blockedSelfCapture)
                assertEquals("", blocked.draftText)
                assertNull(blocked.suggestedDisplayName)
                assertTrue(blocked.imageUris.isEmpty() && blocked.nonImageUris.isEmpty())

                val owner = MutableStateFlow<ResidentSession?>(null)
                val store = attachmentStore(owner)
                val unsafe = blocked.copy(draftText = "Must not appear")
                assertFalse(store.stageShare(unsafe, 10L, coldStart = true))
                owner.value = resident()
                store.replaceOwner(InMemoryAssistantPersistence())
                assertFalse(store.stageShare(unsafe, 11L, coldStart = false))
                assertNull(store.takeShare(12L, unlocked = true))
                assertEquals("", store.uiState.value.composerText)
                assertNull(store.uiState.value.attachmentRead)
            }
        }
    }

    @Test
    fun storeRoutesScreenshotsThroughConversationsMessagesWireFormat() = runTest {
        val capturedFrames = mutableListOf<BrokerRequestFrame>()
        val capturedTimeouts = mutableListOf<Long>()
        val liveProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                capturedFrames += frame
                capturedTimeouts += timeoutMs
                return when {
                    frame.method == "GET" && frame.path == AlphaBinderContract.PATH_CONVERSATIONS ->
                        BrokerResponseFrame(frame.callId, 200, """{"conversations":[]}""")
                    frame.method == "POST" && frame.path == AlphaBinderContract.PATH_CONVERSATIONS ->
                        BrokerResponseFrame(frame.callId, 201, """{"conversation":{"id":"conv-vision-7"}}""")
                    frame.method == "POST" && frame.path == "/api/conversations/conv-vision-7/messages" ->
                        BrokerResponseFrame(
                            callId = frame.callId,
                            status = 200,
                            bodyJson = """{"fullText":"The screenshot shows a boarding pass for gate B12."}""",
                        )
                    else -> BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
                }
            }
        }
        val transport = ResilientAlphaAgentTransport(probe = liveProbe)
        transport.connect()
        val store = AssistantStore(transport, InMemoryAssistantPersistence())

        assertFalse(store.uiState.value.canSendPrompt)
        val shot = sampleShot("shot-a")
        store.attachScreenshots(listOf(shot))
        assertEquals(1, store.uiState.value.attachedScreenshots.size)
        assertTrue(store.uiState.value.canSendPrompt)
        assertEquals("", store.uiState.value.composerText)

        store.removeScreenshot("shot-a")
        assertTrue(store.uiState.value.attachedScreenshots.isEmpty())
        assertFalse(store.uiState.value.canSendPrompt)

        store.attachScreenshots(listOf(shot))
        store.submitPrompt()

        assertTrue(store.uiState.value.attachedScreenshots.isEmpty())
        val messageFrame = capturedFrames.last()
        assertEquals("POST", messageFrame.method)
        assertEquals("/api/conversations/conv-vision-7/messages", messageFrame.path)
        assertTrue(capturedTimeouts.last() >= 20_000L)
        val body = messageFrame.bodyJson.orEmpty()
        assertTrue(body.contains("\"text\":\"${AssistantScreenshotCodec.DEFAULT_SINGLE_SCREENSHOT_PROMPT}\""))
        assertTrue(body.contains("\"images\":[{\"data\":\"AQIDBA==\",\"mimeType\":\"image/jpeg\",\"name\":\"Screenshot_01.jpg\"}]"))
        assertFalse(body.substringAfter("\"metadata\":").contains("data:"))

        val turns = store.uiState.value.activeThread!!.turns
        assertEquals(2, turns.size)
        assertEquals(1, turns[0].attachments.size)
        assertEquals("The screenshot shows a boarding pass for gate B12.", turns[1].text)
    }

    @Test
    fun liveConversationFailureSurfacesErrorAndPreservesScreenshotsForRetry() = runTest {
        var failMessages = true
        val failingLiveProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                return when {
                    frame.method == "GET" && frame.path == AlphaBinderContract.PATH_CONVERSATIONS ->
                        BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"conv-live-1"}]}""")
                    frame.method == "POST" && frame.path == "/api/conversations/conv-live-1/messages" ->
                        if (failMessages) {
                            BrokerResponseFrame(frame.callId, 503, """{"error":"vision_busy"}""")
                        } else {
                            BrokerResponseFrame(frame.callId, 200, """{"fullText":"Retry succeeded with vision."}""")
                        }
                    else -> BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
                }
            }
        }
        val transport = ResilientAlphaAgentTransport(probe = failingLiveProbe)
        transport.connect()
        val store = AssistantStore(transport, InMemoryAssistantPersistence())
        val shot = sampleShot("shot-live-err")
        store.attachScreenshots(listOf(shot))
        store.submitPrompt()

        assertNotNull(store.uiState.value.lastError)
        assertEquals(AssistantSendProblem.BUSY.explanation, store.uiState.value.lastError)
        assertEquals(1, store.uiState.value.retryableAttachments.size)

        store.retryLastPrompt()
        assertEquals(listOf(shot), store.uiState.value.attachedScreenshots)
        assertFalse(store.uiState.value.isSending)
        failMessages = false
        store.submitPrompt()
        assertNull(store.uiState.value.lastError)
        assertTrue(store.uiState.value.retryableAttachments.isEmpty())
        assertEquals("Retry succeeded with vision.", store.uiState.value.activeThread!!.turns.last().text)
    }

    private class VisionTransport : AlphaAgentTransport {
        var shouldFail = true
        val receivedImages = mutableListOf<List<ChatImageAttachment>>()
        val prompts = mutableListOf<String>()
        override val connectionState: StateFlow<AgentConnectionState> =
            MutableStateFlow(AgentConnectionState(modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL))
        override fun connect() = Unit
        override fun disconnect() = Unit
        override suspend fun refreshRuntimeStatus() = Unit
        override suspend fun sendAssistantPrompt(prompt: String, threadId: String?): AssistantAgentReply {
            return AssistantAgentReply(text = "plain")
        }
        override suspend fun sendAssistantPrompt(
            prompt: String,
            threadId: String?,
            attachments: List<String>,
            images: List<ChatImageAttachment>,
        ): AssistantAgentReply {
            prompts += prompt
            receivedImages += images
            if (shouldFail) throw AssistantSendFailure(AssistantSendProblem.BUSY)
            return AssistantAgentReply(text = "Recovered vision answer.")
        }
        override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null
        override suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis =
            NoteAgentAnalysis(summary = "ok", actionItems = emptyList())
    }

    @Test
    fun storeRetryPreservesAttachedScreenshotsAcrossTransportFailure() = runTest {
        val transport = VisionTransport()
        val store = AssistantStore(transport, InMemoryAssistantPersistence())
        val shot = sampleShot("shot-retry")
        store.attachScreenshots(listOf(shot), draftText = "Explain this chart")
        store.submitPrompt()

        assertEquals(AssistantSendProblem.BUSY.explanation, store.uiState.value.lastError)
        assertEquals("Explain this chart", store.uiState.value.retryablePrompt)
        assertEquals(1, store.uiState.value.retryableAttachments.size)

        transport.shouldFail = false
        store.retryLastPrompt()
        assertEquals(1, transport.receivedImages.size)
        assertEquals("Explain this chart", store.uiState.value.composerText)
        assertEquals(listOf(shot), store.uiState.value.attachedScreenshots)
        store.submitPrompt()
        assertNull(store.uiState.value.lastError)
        assertTrue(store.uiState.value.retryableAttachments.isEmpty())
        assertEquals(2, transport.receivedImages.size)
        assertEquals(1, transport.receivedImages[0].size)
        assertEquals(1, transport.receivedImages[1].size)
        assertEquals("Recovered vision answer.", store.uiState.value.activeThread!!.turns.last().text)
    }

    @Test
    fun sendWithTheSameWordsAfterAFailurePostsTheNewImageAsANewTurn() = runTest {
        val transport = VisionTransport()
        val store = AssistantStore(transport, InMemoryAssistantPersistence())
        store.attachScreenshots(listOf(sampleShot("first")), draftText = "Check this")
        store.submitPrompt()
        transport.shouldFail = false
        store.attachScreenshots(listOf(sampleShot("second")), draftText = "Check this")
        store.submitPrompt()
        val current = store.uiState.value
        val userTurns = current.visibleTurns.filter { it.author == TurnAuthor.USER }
        assertEquals(listOf("first", "second"), userTurns.map { it.attachments.single().id })
        assertEquals("", current.composerText)
        assertTrue(current.attachedScreenshots.isEmpty())
        assertNull(current.retryablePrompt)
    }

    @Test
    fun retryRepeatsTheFailedQuoteAndImageAndLeavesANewerDraftAlone() = runTest {
        val transport = VisionTransport().apply { shouldFail = false }
        val store = AssistantStore(transport, InMemoryAssistantPersistence())
        store.attachScreenshots(listOf(sampleShot("one")), draftText = "First chart")
        store.submitPrompt()
        val original = store.uiState.value.visibleTurns.first()
        store.startReplyToTurn(original.id)
        store.attachScreenshots(listOf(sampleShot("two")), draftText = "Compare")
        transport.shouldFail = true
        store.submitPrompt()
        val failed = store.uiState.value.visibleTurns.last()
        assertEquals(original.text, failed.quotedText)
        assertTrue(transport.prompts.last().contains(original.text))
        store.updateComposer("Next message")
        transport.shouldFail = false
        store.retryLastPrompt()
        assertEquals(2, transport.prompts.size)
        assertEquals("Next message", store.uiState.value.composerText)
        store.updateComposer("")
        store.retryLastPrompt()
        assertEquals(2, transport.prompts.size)
        assertEquals(original, store.uiState.value.replyingToTurn)
        assertEquals("Compare", store.uiState.value.composerText)
        store.submitPrompt()
        assertEquals(transport.prompts[1], transport.prompts[2])
        val state = store.uiState.value
        assertEquals(failed, state.visibleTurns[state.visibleTurns.lastIndex - 1])
        assertEquals("", state.composerText)
        assertNull(state.retryablePrompt)
    }

    private fun resident(): ResidentSession = requireNotNull(
        ResidentSession.read("""{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":1}"""),
    )

    private fun attachmentStore(owner: MutableStateFlow<ResidentSession?> = MutableStateFlow(null)): AssistantStore = AssistantStore(
        ResilientAlphaAgentTransport(object : BinderBrokerProbe {
            override val ownerSession = owner
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = false
            override fun unbind() = Unit
        }),
    )

    @Test
    fun aReadOwnsItsDraftUntilSuccessCancellationOrOwnerRetirement() = runTest {
        val store = attachmentStore()
        store.startNewThread()
        val original = store.uiState.value.activeThreadId
        store.startNewThread()
        val next = store.uiState.value.activeThreadId
        val ticket = requireNotNull(store.beginAttachmentRead())
        assertNull(store.beginAttachmentRead())
        assertFalse(store.uiState.value.canStartEmptyThread)
        store.selectThread(original)
        store.startNewThread()
        assertEquals(next, store.uiState.value.activeThreadId)
        store.openVoiceSheet()
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        store.updateComposer("wait for the file")
        assertFalse(store.uiState.value.canSendPrompt)
        assertEquals(ComposerRightAction.CANCEL_ATTACHMENT, store.uiState.value.composerRightAction)
        store.submitPrompt()
        assertTrue(store.uiState.value.activeThread!!.turns.isEmpty())
        store.cancelAttachmentRead(ticket)
        assertTrue(store.uiState.value.canSendPrompt)
        store.updateComposer("")
        store.selectThread(original)
        assertEquals(original, store.uiState.value.activeThreadId)
        val timedOut = requireNotNull(store.beginAttachmentRead())
        store.finishAttachmentRead(timedOut, emptyList(), "Screenshot unavailable")
        assertTrue(store.uiState.value.canStartEmptyThread)
        store.startNewThread()
        val replacement = store.uiState.value.activeThreadId
        assertTrue(replacement != original && replacement != next)
        val retry = requireNotNull(store.beginAttachmentRead())
        store.finishAttachmentRead(ticket, listOf(sampleShot("stale")), "stale problem")
        store.cancelAttachmentRead(ticket)
        assertEquals(retry, store.uiState.value.attachmentRead)
        assertNull(store.uiState.value.attachmentNotice)
        store.finishAttachmentRead(retry, listOf(sampleShot("latest")))
        store.finishAttachmentRead(timedOut, listOf(sampleShot("late", "content://media/external/images/media/101")), "old draft")
        assertEquals(replacement, store.uiState.value.activeThreadId)
        assertNull(store.uiState.value.attachmentNotice)
        assertEquals("latest", store.uiState.value.attachedScreenshots.single().id)
        assertTrue(store.uiState.value.canSendPrompt)
        store.updateComposer("Compare these")
        assertTrue(store.uiState.value.canAddSavedScreenshot(false))
        val capture = requireNotNull(store.beginAttachmentRead())
        assertFalse(store.uiState.value.canAddSavedScreenshot(false))
        assertTrue(store.uiState.value.canAddSavedScreenshot(true))
        store.submitPrompt()
        assertTrue(store.uiState.value.visibleTurns.isEmpty())
        val second = sampleShot("second", "content://media/external/images/media/100")
        store.finishAttachmentRead(capture, listOf(second, second))
        assertEquals(listOf("latest", "second"), store.uiState.value.attachedScreenshots.map { it.id })
        assertEquals("Compare these", store.uiState.value.composerText)
        assertTrue(store.uiState.value.canSendPrompt)
        val batch = requireNotNull(store.beginAttachmentRead())
        store.setAttachmentNotice("One screenshot unavailable")
        store.attachScreenshots(listOf(sampleShot("third", "content://media/external/images/media/102")))
        store.cancelAttachmentRead(batch)
        assertEquals("third", store.uiState.value.attachedScreenshots.last().id)
        assertEquals("One screenshot unavailable", store.uiState.value.attachmentNotice)
        val previousOwner = requireNotNull(store.beginAttachmentRead())
        assertNull(store.uiState.value.attachmentNotice)
        store.replaceOwner(InMemoryAssistantPersistence())
        store.finishAttachmentRead(previousOwner, listOf(sampleShot("wrong-account")))
        assertTrue(store.uiState.value.attachedScreenshots.isEmpty())
        assertTrue(store.uiState.value.canStartEmptyThread)
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    @Test
    fun firstVerifiedSessionCannotInheritLocalTextAttachmentsOrAReadTicket() {
        val owner = MutableStateFlow<ResidentSession?>(null)
        val store = attachmentStore(owner)
        val waiting = requireNotNull(store.beginAttachmentRead(waitingForOwner = true))
        assertEquals(ComposerRightAction.CANCEL_ATTACHMENT, store.uiState.value.composerRightAction)
        store.updateComposer("not accepted while waiting")
        assertEquals("", store.uiState.value.composerText)
        store.finishAttachmentRead(waiting, listOf(sampleShot("unverified")))
        assertTrue(store.uiState.value.attachedScreenshots.isEmpty())
        store.updateComposer("Local scratch")
        store.attachScreenshots(listOf(sampleShot("private")))
        val ticket = requireNotNull(store.beginAttachmentRead())
        val conversation = AssistantThread("saved", "Private", "Now", emptyList(), "resident")
        owner.value = resident()
        store.replaceOwner(InMemoryAssistantPersistence().apply { saveThreadHeader(conversation, 1) })
        val current = store.uiState.value
        assertEquals(conversation, current.activeThread)
        assertEquals("", current.composerText)
        assertTrue(current.attachedScreenshots.isEmpty())
        assertNull(current.attachmentRead)
        val next = requireNotNull(store.beginAttachmentRead())
        store.updateComposer("typed during decode")
        assertEquals("typed during decode", store.uiState.value.composerText)
        store.finishAttachmentRead(ticket, listOf(sampleShot("stale")))
        assertEquals(next, store.uiState.value.attachmentRead)
        assertTrue(store.uiState.value.attachedScreenshots.isEmpty())
        store.finishAttachmentRead(next, emptyList(), "read failed")
        assertEquals("read failed", store.uiState.value.attachmentNotice)
        assertNotNull(store.beginAttachmentRead())
    }

    // spec/app/assistant/composer.md, "Text another area hands to Ask Alpha goes only into an empty composer, as a draft the owner sends"
    @Test
    fun incomingShareWaitsForOneVerifiedUntouchedEditorAndNeverSends() {
        val share = requireNotNull(AssistantShareIntentParser.extractSharePayload(
            "android.intent.action.SEND", "image/png", null, "Review", listOf("content://media/external/images/media/99"),
        ))
        for (case in listOf("ready", "expired", "late", "locked", "left", "edited", "typed", "thread", "rebound", "replaced")) {
            val owner = MutableStateFlow<ResidentSession?>(null)
            val store = attachmentStore(owner)
            assertTrue(store.stageShare(share, 10L, coldStart = true))
            assertNull(store.takeShare(11L, unlocked = true))
            assertEquals("", store.uiState.value.composerText)
            assertNull(store.uiState.value.attachmentRead)
            when (case) {
                "expired" -> {
                    store.expireShare(10L + ASSISTANT_SHARE_WAIT_MS)
                    assertEquals("Reconnect to Alpha, then share again.", store.uiState.value.attachmentNotice)
                }
                "edited" -> {
                    store.updateComposer("Scratch")
                    store.updateComposer("")
                }
                "left" -> store.retireWaitingDraft()
                "replaced" -> store.discardShare()
            }
            owner.value = resident()
            store.replaceOwner(InMemoryAssistantPersistence())
            when (case) {
                "typed" -> store.updateComposer("My words")
                "thread" -> store.startNewThread()
                "rebound" -> owner.value = resident()
            }
            val now = if (case == "late" || case == "expired") 10L + ASSISTANT_SHARE_WAIT_MS else 12L
            val received = store.takeShare(now, unlocked = case != "locked")
            assertNull(store.takeShare(now, unlocked = true))
            if (case == "ready") {
                assertEquals(share, received)
                val ticket = requireNotNull(store.beginAttachmentRead())
                store.finishAttachmentRead(ticket, listOf(sampleShot("share")))
                assertEquals("share", store.uiState.value.attachedScreenshots.single().id)
                assertEquals("Review", store.uiState.value.composerText)
                assertTrue(store.uiState.value.canSendPrompt)
            } else {
                assertNull(case, received)
                assertEquals(case, if (case == "typed") "My words" else "", store.uiState.value.composerText)
                assertTrue(store.uiState.value.attachedScreenshots.isEmpty())
            }
            assertFalse(store.uiState.value.isSending)
            assertTrue(store.uiState.value.visibleTurns.isEmpty())
        }
    }

    // spec/app/assistant/composer.md, "Text another area hands to Ask Alpha goes only into an empty composer, as a draft the owner sends"
    @Test
    fun aWarmShareRequiresTheCurrentSessionAndAnEmptyDestination() {
        val owner = MutableStateFlow<ResidentSession?>(null)
        val store = attachmentStore(owner)
        val share = requireNotNull(AssistantShareIntentParser.extractSharePayload(
            "android.intent.action.SEND", "text/plain", null, "For review", emptyList(),
        ))
        assertFalse(store.stageShare(share, 10L, coldStart = false))
        assertNotNull(store.uiState.value.attachmentNotice)
        owner.value = resident()
        store.replaceOwner(InMemoryAssistantPersistence())
        assertNull(store.takeShare(11L, unlocked = true))
        assertTrue(store.stageShare(share, 12L, coldStart = false))
        assertEquals(share, store.takeShare(13L, unlocked = true))
        assertEquals("For review", store.uiState.value.composerText)
        assertFalse(store.stageShare(share.copy(draftText = "Other"), 14L, coldStart = false))
        assertEquals("For review", store.uiState.value.composerText)
        assertTrue(store.uiState.value.visibleTurns.isEmpty())
    }

    @Test
    fun anAttachmentBatchOnlyReadsTheRemainingBudgetAndStopsBeforeTheNextUri() {
        val calls = mutableListOf<Int>()
        val existing = sampleShot("first").copy(
            mimeType = "application/pdf",
            base64Data = "A".repeat(AssistantScreenshotCodec.MAX_BATCH_BASE64_CHARS - 8),
        )
        val result = AssistantScreenshotCodec.decodeBatch(listOf(existing), 3) { index, budget ->
            calls.add(budget)
            if (index == 0) null else sampleShot("next", "content://other/1")
        }
        assertEquals(listOf(6, 6), calls)
        assertEquals("next", result.single().id)
    }

    @Test
    fun codecMatchesPhotosToChatDimensionsSampleSizeAndQualityBudget() {
        assertEquals(4, AssistantScreenshotCodec.MAX_ATTACHMENTS)
        assertEquals(2048, AssistantScreenshotCodec.MAX_LONG_EDGE_PX)
        assertEquals(960 to 2048, AssistantScreenshotCodec.computeTargetDimensions(1080, 2304, 2048))
        assertEquals(2, AssistantScreenshotCodec.computeInSampleSize(2160, 4608, 2048))
        assertEquals(1, AssistantScreenshotCodec.computeInSampleSize(800, 600, 2048))
        val encoded = AssistantScreenshotCodec.encodeWithinBudget(maxRawBytes = 64) { quality ->
            if (quality > 60) ByteArray(128) else ByteArray(48)
        }
        assertNotNull(encoded)
        assertEquals(48, encoded!!.size)
        val screenshot = AssistantScreenshotCodec.encodeWithinBudget(maxRawBytes = 1024 * 1024) { quality ->
            ByteArray(if (quality == 85) 796_540 else 180 * 1024)
        }
        assertEquals(180 * 1024, screenshot?.size)
        assertNull(AssistantScreenshotCodec.encodeWithinBudget(maxRawBytes = 8) { ByteArray(32) })
        assertEquals("capture.jpg", AssistantScreenshotCodec.sanitizeDisplayName("capture.png", ensureJpgExtension = true))
    }
}

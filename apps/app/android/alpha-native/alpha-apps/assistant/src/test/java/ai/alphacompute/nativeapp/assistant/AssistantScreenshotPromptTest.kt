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
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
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
    fun storeRoutesScreenshotsThroughUnifiedConversationsMessagesWireFormat() = runTest {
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

    private fun attachmentStore(): AssistantStore = AssistantStore(
        ResilientAlphaAgentTransport(object : BinderBrokerProbe {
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
        val retry = requireNotNull(store.beginAttachmentRead())
        store.finishAttachmentRead(ticket, listOf(sampleShot("obsolete")), "old problem")
        store.cancelAttachmentRead(ticket)
        assertEquals(retry, store.uiState.value.attachmentRead)
        assertNull(store.uiState.value.attachmentNotice)
        store.finishAttachmentRead(retry, listOf(sampleShot("latest")))
        assertEquals("latest", store.uiState.value.attachedScreenshots.single().id)
        assertTrue(store.uiState.value.canSendPrompt)
        val previousOwner = requireNotNull(store.beginAttachmentRead())
        store.replaceOwner(InMemoryAssistantPersistence())
        store.finishAttachmentRead(previousOwner, listOf(sampleShot("wrong-account")))
        assertTrue(store.uiState.value.attachedScreenshots.isEmpty())
        assertTrue(store.uiState.value.canStartEmptyThread)
    }

    @Test
    fun firstConnectionCanFinishAnIncomingShareButAnInterruptedReadCannotLockTheNextDraft() {
        val store = attachmentStore()
        val ticket = requireNotNull(store.beginAttachmentRead())
        store.replaceOwner(InMemoryAssistantPersistence(), keepDraft = true)
        store.finishAttachmentRead(ticket, listOf(sampleShot("share")))
        assertEquals("share", store.uiState.value.attachedScreenshots.single().id)
        val next = requireNotNull(store.beginAttachmentRead())
        store.finishAttachmentRead(next, emptyList(), "read failed")
        assertEquals("read failed", store.uiState.value.attachmentNotice)
        assertNotNull(store.beginAttachmentRead())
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
        assertNull(AssistantScreenshotCodec.encodeWithinBudget(maxRawBytes = 8) { ByteArray(32) })
        assertEquals("capture.jpg", AssistantScreenshotCodec.sanitizeDisplayName("capture.png", ensureJpgExtension = true))
    }
}

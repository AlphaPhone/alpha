package ai.alphacompute.os.overlay

import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.OverlayChatTransport
import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.OwnerComposerVisit
import ai.alphacompute.os.overlay.model.ScreenshotAttachment
import ai.alphacompute.os.overlay.model.ScreenshotAttachmentCodec
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotAttachmentPromptTest {

    private fun sampleAttachment(id: String, uri: String = "content://media/external/images/media/42"): ScreenshotAttachment {
        val base64 = "AQIDBA=="
        return ScreenshotAttachment(
            id = id,
            displayName = "Screenshot_20261206.jpg",
            mimeType = "image/jpeg",
            base64Data = base64,
            dataUrl = ScreenshotAttachmentCodec.buildDataUrl("image/jpeg", base64),
            width = 1080,
            height = 2048,
            byteSize = 4,
            sourceUri = uri,
        )
    }

    @Test
    fun signedAssistWithAFileKeepsItsPromptAsDraftWhilePublicSharesUseSharedText() {
        fun draft(action: String, text: String?) = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = action,
            mimeType = "image/png",
            subject = null,
            text = text,
            streamUris = listOf("content://media/image.png"),
            trustedPrompt = "Describe this image",
        )!!.draftText
        assertEquals("Describe this image", draft("ai.alphacompute.os.overlay.ASK_ALPHA", null))
        assertEquals("Describe this image", draft("ai.alphacompute.alphaphone.TEXT_ASK", ""))
        assertEquals("", draft("android.intent.action.SEND", null))
        assertEquals("owner text", draft("android.intent.action.SEND", "owner text"))
    }

    @Test
    fun codecMatchesPhotosToChatLimitsAndValidatesUrisAndSelfCapture() {
        assertEquals("ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT", ScreenshotAttachmentCodec.ACTION_ADD_SCREENSHOT_TO_CHAT)
        assertEquals("ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE", ScreenshotAttachmentCodec.EXTRA_SCREENSHOT_SOURCE_PACKAGE)
        assertEquals(4, ScreenshotAttachmentCodec.MAX_ATTACHMENTS)
        assertEquals(2048, ScreenshotAttachmentCodec.MAX_LONG_EDGE_PX)
        assertEquals(20L * 1024L * 1024L, ScreenshotAttachmentCodec.MAX_SOURCE_FILE_BYTES)
        assertEquals(5 * 1024 * 1024, ScreenshotAttachmentCodec.MAX_IMAGE_BASE64_CHARS)

        assertTrue(ScreenshotAttachmentCodec.isAllowedAttachmentUri("content://media/external/images/media/101"))
        assertFalse(ScreenshotAttachmentCodec.isAllowedAttachmentUri("file:///sdcard/Pictures/shot.png"))
        assertFalse(ScreenshotAttachmentCodec.isAllowedAttachmentUri("https://example.com/a.png"))
        assertFalse(ScreenshotAttachmentCodec.isAllowedAttachmentUri("content:///missing-authority"))
        assertFalse(ScreenshotAttachmentCodec.isAllowedAttachmentUri("content://media/bad\nuri"))

        assertTrue(ScreenshotAttachmentCodec.isSelfScreenshotSource("ai.alphacompute.os.overlay"))
        assertTrue(ScreenshotAttachmentCodec.isSelfScreenshotSource("ai.alphacompute.native.assistant"))
        assertFalse(ScreenshotAttachmentCodec.isSelfScreenshotSource("com.android.chrome"))
        assertFalse(ScreenshotAttachmentCodec.isSelfScreenshotSource(null))

        assertEquals(960 to 2048, ScreenshotAttachmentCodec.computeTargetDimensions(1080, 2304, 2048))
        assertEquals(640 to 480, ScreenshotAttachmentCodec.computeTargetDimensions(640, 480, 2048))
        assertEquals(2, ScreenshotAttachmentCodec.computeInSampleSize(2160, 4608, 2048))
        assertEquals(1, ScreenshotAttachmentCodec.computeInSampleSize(1080, 2048, 2048))

        val stepped = ScreenshotAttachmentCodec.encodeWithinBudget(maxRawBytes = 100) { quality ->
            when (quality) {
                85 -> ByteArray(250)
                72 -> ByteArray(140)
                60 -> ByteArray(80)
                else -> ByteArray(40)
            }
        }
        assertNotNull(stepped)
        assertEquals(80, stepped!!.size)
        val screenshot = ScreenshotAttachmentCodec.encodeWithinBudget { quality ->
            ByteArray(if (quality == 85) 796_540 else 180 * 1024)
        }
        assertEquals(180 * 1024, screenshot?.size)

        val impossible = ScreenshotAttachmentCodec.encodeWithinBudget(maxRawBytes = 10) { ByteArray(50) }
        assertNull(impossible)

        val dataUrl = ScreenshotAttachmentCodec.buildDataUrl("image/jpg", "AQIDBA==")
        assertEquals("data:image/jpeg;base64,AQIDBA==", dataUrl)
        assertTrue(ScreenshotAttachmentCodec.isValidImageDataUrl(dataUrl))
        assertFalse(ScreenshotAttachmentCodec.isValidImageDataUrl("https://example.com/shot.jpg"))
        assertEquals("Screenshot", ScreenshotAttachmentCodec.sanitizeDisplayName(null))
        assertEquals("shot.jpg", ScreenshotAttachmentCodec.sanitizeDisplayName("/path/to/shot.png", ensureJpgExtension = true))
    }

    @Test
    fun intentParserKeepsSubjectOutOfDraftTextAndBlocksSelfCapture() {
        val addToChat = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = ScreenshotAttachmentCodec.ACTION_ADD_SCREENSHOT_TO_CHAT,
            mimeType = "image/png",
            subject = "Screenshot from Chrome",
            text = null,
            streamUris = listOf("content://com.android.systemui.fileprovider/screenshots/shot1.png"),
            sourcePackage = "com.android.chrome",
        )
        assertNotNull(addToChat)
        assertTrue(addToChat!!.isScreenshotAction)
        assertFalse(addToChat.blockedSelfCapture)
        assertEquals(listOf("content://com.android.systemui.fileprovider/screenshots/shot1.png"), addToChat.imageUris)
        assertEquals("", addToChat.draftText)
        assertEquals("Screenshot from Chrome", addToChat.suggestedDisplayName)

        val selfBlocked = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = ScreenshotAttachmentCodec.ACTION_ADD_SCREENSHOT_TO_CHAT,
            mimeType = "image/png",
            subject = "Screenshot",
            text = null,
            streamUris = listOf("content://com.android.systemui.fileprovider/screenshots/self.png"),
            sourcePackage = "ai.alphacompute.os.overlay",
        )
        assertNotNull(selfBlocked)
        assertTrue(selfBlocked!!.blockedSelfCapture)
        assertTrue(selfBlocked.imageUris.isEmpty())

        val sharedImageWithNote = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = "android.intent.action.SEND",
            mimeType = "image/jpeg",
            subject = "IMG_20261206.png",
            text = "What error is this?",
            streamUris = listOf(
                "content://media/external/images/media/77",
                "file:///etc/passwd",
            ),
        )
        assertNotNull(sharedImageWithNote)
        assertEquals(listOf("content://media/external/images/media/77"), sharedImageWithNote!!.imageUris)
        assertEquals("What error is this?", sharedImageWithNote.draftText)
        assertEquals("IMG_20261206.png", sharedImageWithNote.suggestedDisplayName)

        val sharedPdfFile = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = "android.intent.action.SEND",
            mimeType = "application/pdf",
            subject = "Q4_Report.pdf",
            text = null,
            streamUris = listOf("content://ai.alphacompute.native.files.fileprovider/docs/Q4_Report.pdf"),
        )
        assertNotNull(sharedPdfFile)
        assertTrue(sharedPdfFile!!.imageUris.isEmpty())
        assertEquals(
            listOf("content://ai.alphacompute.native.files.fileprovider/docs/Q4_Report.pdf"),
            sharedPdfFile.nonImageUris,
        )
        assertEquals(
            listOf("content://ai.alphacompute.native.files.fileprovider/docs/Q4_Report.pdf"),
            sharedPdfFile.allAttachmentUris,
        )
        assertEquals("", sharedPdfFile.draftText)
        assertEquals("Q4_Report.pdf", sharedPdfFile.suggestedDisplayName)

        val crossAppAskWithFile = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = "ai.alphacompute.os.overlay.ASK_ALPHA",
            mimeType = "image/jpeg",
            subject = "IMG_001.jpg",
            text = null,
            streamUris = listOf("content://media/external/images/media/99"),
        )
        assertNotNull(crossAppAskWithFile)
        assertEquals(listOf("content://media/external/images/media/99"), crossAppAskWithFile!!.allAttachmentUris)
        assertEquals("", crossAppAskWithFile.draftText)

        val titledWebContext = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = "https://example.com/",
            packageName = "ai.alphacompute.native.browser",
            webTitle = "Example Domain",
        )
        assertNotNull(titledWebContext)
        assertEquals("Example Domain - example.com", titledWebContext!!.appName)
        assertEquals("https://example.com/", titledWebContext.webUri)
    }

    @Test
    fun brokerProtocolMatchesPhotosToChatConversationContract() {
        val listFrame = AlphaOverlayBrokerProtocol.buildConversationListRequest("c-list")
        assertEquals("GET", listFrame.method)
        assertEquals("/api/conversations", listFrame.path)

        val createFrame = AlphaOverlayBrokerProtocol.buildConversationCreateRequest("c-new")
        assertEquals("POST", createFrame.method)
        assertEquals("/api/conversations", createFrame.path)
        assertEquals("Ask Alpha", JSONObject(createFrame.bodyUtf8).getString("title"))

        assertEquals(
            "conv-42",
            AlphaOverlayBrokerProtocol.parseConversationId("""{"conversation":{"id":"conv-42"}}"""),
        )
        assertEquals(
            "conv-9",
            AlphaOverlayBrokerProtocol.parseConversationId("""{"conversations":[{"id":"conv-9"}]}"""),
        )

        val shot = sampleAttachment("shot-wire")
        val msgFrame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            callId = "c-msg",
            conversationId = "conv-42",
            prompt = "Explain this error",
            activeContext = ActiveAppContext("Chrome", "com.android.chrome", "Reading screen - Chrome", 0, false),
            images = listOf(shot.toWireImage()),
        )
        assertEquals("POST", msgFrame.method)
        assertEquals("/api/conversations/conv-42/messages", msgFrame.path)
        val body = JSONObject(msgFrame.bodyUtf8)
        assertEquals("Explain this error", body.getString("text"))
        val images = body.getJSONArray("images")
        assertEquals(1, images.length())
        assertEquals("AQIDBA==", images.getJSONObject(0).getString("data"))
        assertEquals("image/jpeg", images.getJSONObject(0).getString("mimeType"))
        assertEquals("Screenshot_20261206.jpg", images.getJSONObject(0).getString("name"))
        assertEquals("os-overlay", body.getJSONObject("metadata").getString("source"))
        assertEquals("com.android.chrome", body.getJSONObject("metadata").getString("contextPackage"))

        val parsedFullText = AlphaOverlayBrokerProtocol.parseChatResponse("""{"fullText":"Flight UA 412 departs at 14:30."}""")
        assertNotNull(parsedFullText)
        assertEquals("Flight UA 412 departs at 14:30.", parsedFullText!!.text)

        val largeBase64 = "A".repeat(80_000)
        val largeDataUrl = ScreenshotAttachmentCodec.buildDataUrl("image/jpeg", largeBase64)
        val largeFrame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            callId = "c-large",
            conversationId = "conv-42",
            prompt = "Inspect large screenshot",
            images = listOf(
                AlphaOverlayBrokerProtocol.OverlayImageAttachment(
                    data = largeBase64,
                    mimeType = "image/jpeg",
                    name = "large.jpg",
                ),
            ),
            sharedAttachments = listOf(largeDataUrl, "content://media/external/file/9"),
        )
        val largeBody = JSONObject(largeFrame.bodyUtf8)
        assertEquals(80_000, largeBody.getJSONArray("images").getJSONObject(0).getString("data").length)
        val largeMetadataJson = largeBody.getJSONObject("metadata").toString()
        assertFalse(largeMetadataJson.contains("data:"))
        assertTrue(largeMetadataJson.toByteArray(Charsets.UTF_8).size < AlphaOverlayBrokerProtocol.MAX_METADATA_BYTES)
    }

    @Test
    fun assistSheetReducerSupportsSendWithBlankTextRemovableChipsAndWireImages() {
        val shot = sampleAttachment("shot-1")
        val initial = AssistSheetState.defaultState()
        assertFalse(initial.canSendPrompt)

        val attached = AssistSheetReducer.attachScreenshots(initial, listOf(shot))
        assertEquals(1, attached.attachedScreenshots.size)
        assertEquals("", attached.composerText)
        assertTrue(attached.canSendPrompt)

        val deduped = AssistSheetReducer.attachScreenshots(attached, listOf(shot.copy(id = "shot-dup")))
        assertEquals(1, deduped.attachedScreenshots.size)

        val removed = AssistSheetReducer.removeScreenshot(attached, "shot-1")
        assertTrue(removed.attachedScreenshots.isEmpty())
        assertFalse(removed.canSendPrompt)

        var capturedPrompt = ""
        var capturedAttachments = emptyList<String>()
        var capturedImages = emptyList<AlphaOverlayBrokerProtocol.OverlayImageAttachment>()
        val fakeTransport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
                capturedPrompt = prompt
                capturedAttachments = sharedAttachments
                return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success(
                    AlphaOverlayBrokerProtocol.BrokerChatReply(text = "fallback", receipts = emptyList()),
                )
            }

            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                images: List<AlphaOverlayBrokerProtocol.OverlayImageAttachment>,
                nextSnapId: Int,
                timeoutMs: Long,
            ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
                capturedPrompt = prompt
                capturedAttachments = sharedAttachments
                capturedImages = images
                return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success(
                    AlphaOverlayBrokerProtocol.BrokerChatReply(
                        text = "That screenshot shows a flight confirmation.",
                        receipts = emptyList(),
                    ),
                )
            }
        }

        val settled = runBlocking {
            AssistSheetReducer.executeChatTurn(attached, fakeTransport, rawPrompt = "")
        }
        assertEquals(ScreenshotAttachmentCodec.DEFAULT_SINGLE_SCREENSHOT_PROMPT, capturedPrompt)
        assertEquals(emptyList<String>(), capturedAttachments)
        assertEquals(1, capturedImages.size)
        assertEquals(shot.base64Data, capturedImages.single().data)
        assertEquals("image/jpeg", capturedImages.single().mimeType)
        assertEquals(shot.displayName, capturedImages.single().name)
        assertTrue(settled.attachedScreenshots.isEmpty())
        assertEquals(1, settled.turns.size)
        assertEquals(1, settled.turns.single().attachments.size)
        assertEquals("That screenshot shows a flight confirmation.", settled.turns.single().answer)

        val typed = attached.copy(composerText = "Compare these")
        assertTrue(typed.canAddSavedScreenshot)
        val loading = typed.copy(screenshotRead = AlphaIntentUriGrants.SavedScreenshots(ScreenshotAttachmentCodec.MAX_ATTACHMENTS))
        val editor = OwnerComposerVisit()
        assertEquals(loading, editor.edit(loading, "not accepted while waiting"))
        val owner = requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":1}"""))
        val decoding = AssistSheetReducer.setBrokerConnected(loading, true)
        assertEquals("typed during decode", editor.edit(decoding, "typed during decode", owner).composerText)
        assertFalse(loading.canSendPrompt)
        assertFalse(loading.canSwitchChat)
        assertFalse(loading.canSendDictation)
        assertNull(AssistSheetReducer.beginSubmission(loading))
        val second = sampleAttachment("shot-2", "content://media/external/images/media/43")
        val ready = AssistSheetReducer.attachScreenshots(loading, listOf(second, second)).copy(screenshotRead = null)
        assertEquals("Compare these", ready.composerText)
        assertTrue(ready.turns.isEmpty())
        assertTrue(ready.canSendPrompt)
        val compared = runBlocking {
            AssistSheetReducer.executeChatTurn(ready, fakeTransport, rawPrompt = ready.composerText)
        }
        assertEquals("Compare these", capturedPrompt)
        assertEquals(listOf(shot, second), compared.turns.single().attachments)
        assertEquals(2, capturedImages.size)

        val failingTransport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
                return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(503, "Vision engine busy.")
            }

            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                images: List<AlphaOverlayBrokerProtocol.OverlayImageAttachment>,
                nextSnapId: Int,
                timeoutMs: Long,
            ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
                return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(503, "Vision engine busy.")
            }
        }
        val failed = runBlocking {
            AssistSheetReducer.executeChatTurn(attached, failingTransport, rawPrompt = "")
        }
        assertTrue(failed.attachedScreenshots.isEmpty())
        val restored = requireNotNull(AssistSheetReducer.prepareRetryTurn(failed, failed.turns.single().id))
        assertEquals("shot-1", restored.attachedScreenshots.single().id)
        assertTrue(restored.turns.isEmpty())
        assertEquals(failed.turns.single().userPrompt, restored.composerText)
        val newDraft = failed.copy(attachedScreenshots = listOf(sampleAttachment("other")))
        assertTrue(AssistSheetReducer.prepareRetryTurn(newDraft, failed.turns.single().id) == null)
        assertTrue(failed.turns.single().isError)
        assertEquals("Vision engine busy.", failed.statusMessage)
    }
}

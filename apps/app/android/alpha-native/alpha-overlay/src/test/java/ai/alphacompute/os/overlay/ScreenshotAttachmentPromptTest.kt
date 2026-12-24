package ai.alphacompute.os.overlay

import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.OverlayChatTransport
import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.ScreenshotAttachment
import ai.alphacompute.os.overlay.model.ScreenshotAttachmentCodec
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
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

        val impossible = ScreenshotAttachmentCodec.encodeWithinBudget(maxRawBytes = 10) { ByteArray(50) }
        assertNull(impossible)

        val dataUrl = ScreenshotAttachmentCodec.buildDataUrl("image/jpg", "AQIDBA==")
        assertEquals("data:image/jpeg;base64,AQIDBA==", dataUrl)
        assertTrue(ScreenshotAttachmentCodec.isValidImageDataUrl(dataUrl))
        assertFalse(ScreenshotAttachmentCodec.isValidImageDataUrl("https://example.com/shot.jpg"))
        assertEquals("Screenshot", ScreenshotAttachmentCodec.sanitizeDisplayName(null))
        assertEquals("shot.jpg", ScreenshotAttachmentCodec.sanitizeDisplayName("/path/to/shot.png", ensureJpgExtension = true))
        // spec/app/assistant/attachments.md, "Each file is checked against its limits: an image is made to fit, audio and video never go, and the message's files fit together"
        assertEquals("契約書.pdf", ScreenshotAttachmentCodec.sanitizeDisplayName("契約書.pdf"))
        assertEquals("résumé.jpg", ScreenshotAttachmentCodec.sanitizeDisplayName("rés\u202Eumé\n.png", ensureJpgExtension = true))
    }

    // spec/app/assistant/attachments.md, "Each file is checked against its limits: an image is made to fit, audio and video never go, and the message's files fit together"
    @Test
    @Config(sdk = [34])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTransparentPngGoesAsItIsAndBecomesAJpegOnlyWhenItDoesNotFit() {
        val context = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://media/external/images/media/7")
        val ink = Bitmap.createBitmap(IntArray(64 * 64) { if (it % 7 < 3) Color.WHITE else Color.TRANSPARENT }, 64, 64, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().also { assertTrue(ink.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { png.inputStream() }

        val sent = requireNotNull(ScreenshotAttachmentCodec.decodeAttachmentFromContentUri(context, uri, suggestedDisplayName = "logo.png"))
        assertEquals("image/png" to "logo.png", sent.mimeType to sent.displayName)
        assertArrayEquals(png, Base64.decode(sent.base64Data, Base64.DEFAULT))

        val photo = Bitmap.createBitmap(IntArray(64 * 64) { it * 40_503 }, 64, 64, Bitmap.Config.ARGB_8888)
        val large = ByteArrayOutputStream().also { assertTrue(photo.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { large.inputStream() }
        val encoded = requireNotNull(ScreenshotAttachmentCodec.decodeFromContentUri(context, uri, maxRawBytes = large.size - 1, suggestedDisplayName = "photo.png"))
        assertEquals("image/jpeg" to "photo.jpg", encoded.mimeType to encoded.displayName)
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

        // spec/app/assistant/attachments.md, "Attach reads the chosen files once, and adds only those within the type, name and size limits"
        val sixPhotos = List(6) { "content://media/external/images/media/$it" }
        val sharedPhotos = ScreenshotAttachmentCodec.parseIncomingIntent(
            action = "android.intent.action.SEND_MULTIPLE",
            mimeType = "image/jpeg",
            subject = null,
            text = null,
            streamUris = sixPhotos,
        )
        assertEquals(sixPhotos, sharedPhotos?.allAttachmentUris)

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

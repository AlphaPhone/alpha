package ai.alphacompute.os.overlay

import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.OverlayChatTransport
import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.AssistTurn
import ai.alphacompute.os.overlay.model.ScreenshotAttachment
import ai.alphacompute.os.overlay.model.ScreenshotAttachmentCodec
import ai.alphacompute.os.overlay.model.SeeScreenPreferenceSync
import ai.alphacompute.os.overlay.storage.InMemoryOverlayStore
import ai.alphacompute.os.overlay.storage.OverlayReceiptStore
import ai.alphacompute.os.overlay.ui.components.AlphaLucideIcons
import ai.alphacompute.os.overlay.ui.components.AlphaOverlayMotion
import ai.alphacompute.os.overlay.ui.components.ChatDragSample
import ai.alphacompute.os.overlay.ui.components.ChatSheetDragPhysics
import ai.alphacompute.os.overlay.ui.components.ChatSheetPosition
import ai.alphacompute.os.overlay.ui.components.ChatSheetRelease
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayAppearanceTest {

    // spec/app/assistant/dock.md, "While the keyboard covers the composer, a sheet rests at least 300 points tall, and never taller than the full screen"
    @Test
    fun resizingKeepsTheOwnersSheetPositionAndKeyboardHeightIsTemporary() {
        val portrait = ChatSheetDragPhysics.sheetBounds(900f)
        val landscape = ChatSheetDragPhysics.sheetBounds(400f)
        val cramped = ChatSheetDragPhysics.sheetBounds(230f)
        val half = ChatSheetPosition()
        assertEquals(540f, half.height(portrait, false))
        assertEquals(240f, half.height(landscape, false))
        assertEquals(300f, half.height(landscape, true))
        assertEquals(230f, half.height(cramped, true))
        assertEquals(240f, half.height(landscape, false))
        val short = ChatSheetDragPhysics.sheetBounds(158f)
        assertEquals(158f, half.height(short, true))
        assertEquals(158f, half.height(short, false))
        val kept = ChatSheetPosition(share = 0.7f)
        val full = kept.copy(expanded = true)
        assertEquals(400f, full.height(landscape, false))
        assertEquals(900f, full.height(portrait, false))
        assertEquals(630f, full.copy(expanded = false).height(portrait, false))
    }

    @Test
    fun dragPhysicsMatchesBoundsFlickHoldAndRadiusMorph() {
        assertEquals(420, AlphaOverlayMotion.DURATION_SHEET_SETTLE_MS)

        val bounds = ChatSheetDragPhysics.sheetBounds(800f)
        assertEquals(800f, bounds.fullDp, 0.01f)
        assertEquals(480f, bounds.halfDp, 0.01f)

        val smallBounds = ChatSheetDragPhysics.sheetBounds(240f)
        assertEquals(200f, smallBounds.halfDp, 0.01f)

        assertEquals(480f, ChatSheetDragPhysics.restingHeight(null, bounds), 0.01f)
        assertEquals(640f, ChatSheetDragPhysics.restingHeight(0.8f, bounds), 0.01f)
        assertEquals(200f, ChatSheetDragPhysics.restingHeight(0.1f, bounds), 0.01f)

        val fastUpSamples = listOf(
            ChatDragSample(yDp = -480f, timeMs = 1_000L),
            ChatDragSample(yDp = -620f, timeMs = 1_070L),
        )
        val upVelocity = ChatSheetDragPhysics.releaseVelocityDpPerMs(fastUpSamples, releaseTimeMs = 1_090L)
        assertTrue(upVelocity >= ChatSheetDragPhysics.CHAT_FLICK_VELOCITY_DP_PER_MS)
        assertEquals(
            ChatSheetRelease.ExpandFull,
            ChatSheetDragPhysics.resolveRelease(
                currentHeightDp = 620f,
                startHeightDp = 480f,
                bounds = bounds,
                samples = fastUpSamples,
                releaseTimeMs = 1_090L,
            ),
        )

        val heldVelocity = ChatSheetDragPhysics.releaseVelocityDpPerMs(fastUpSamples, releaseTimeMs = 1_200L)
        assertEquals(0f, heldVelocity, 0.001f)

        val fastDownFromFull = listOf(
            ChatDragSample(yDp = -800f, timeMs = 2_000L),
            ChatDragSample(yDp = -660f, timeMs = 2_070L),
        )
        val settledHalf = ChatSheetDragPhysics.resolveRelease(
            currentHeightDp = 660f,
            startHeightDp = 800f,
            bounds = bounds,
            samples = fastDownFromFull,
            releaseTimeMs = 2_090L,
        ) as ChatSheetRelease.SettleSheet
        assertEquals(480f, settledHalf.heightDp, 0.01f)
        assertNull(settledHalf.keptShare)

        val fastDownFromHalf = listOf(
            ChatDragSample(yDp = -480f, timeMs = 3_000L),
            ChatDragSample(yDp = -340f, timeMs = 3_070L),
        )
        assertEquals(
            ChatSheetRelease.Dismiss,
            ChatSheetDragPhysics.resolveRelease(
                currentHeightDp = 340f,
                startHeightDp = 480f,
                bounds = bounds,
                samples = fastDownFromHalf,
                releaseTimeMs = 3_090L,
            ),
        )

        assertEquals(
            ChatSheetRelease.Dismiss,
            ChatSheetDragPhysics.resolveRelease(
                currentHeightDp = 150f,
                startHeightDp = 480f,
                bounds = bounds,
                samples = emptyList(),
                releaseTimeMs = 4_000L,
            ),
        )
        assertEquals(
            ChatSheetRelease.ExpandFull,
            ChatSheetDragPhysics.resolveRelease(
                currentHeightDp = 710f,
                startHeightDp = 480f,
                bounds = bounds,
                samples = emptyList(),
                releaseTimeMs = 4_000L,
            ),
        )

        val slowMiddle = ChatSheetDragPhysics.resolveRelease(
            currentHeightDp = 560f,
            startHeightDp = 480f,
            bounds = bounds,
            samples = emptyList(),
            releaseTimeMs = 4_000L,
        ) as ChatSheetRelease.SettleSheet
        assertEquals(560f, slowMiddle.heightDp, 0.01f)
        assertEquals(0.7f, slowMiddle.keptShare ?: 0f, 0.01f)

        assertEquals(0f, ChatSheetDragPhysics.sheetTopRadiusDp(800f, 800f), 0.01f)
        assertEquals(30f, ChatSheetDragPhysics.sheetTopRadiusDp(480f, 800f), 0.01f)
        assertTrue(ChatSheetDragPhysics.sheetTopRadiusDp(782f, 800f) in 14f..16f)
        assertEquals(0f, ChatSheetDragPhysics.collapseShare(480f, fullDp = 800f), 0.01f)
        assertTrue(ChatSheetDragPhysics.collapseShare(120f, fullDp = 800f) > 0.5f)
    }

    @Test
    fun seeScreenPreferenceSyncParsesAllTypesAndGatesContextFailClosed() {
        assertEquals("content://ai.alphacompute.os.settings.theme/active", SeeScreenPreferenceSync.URI_STRING)
        assertEquals("see_screen_enabled", SeeScreenPreferenceSync.COLUMN_SEE_SCREEN_ENABLED)
        assertFalse(SeeScreenPreferenceSync.parseSeeScreenEnabled(null))
        assertTrue(SeeScreenPreferenceSync.parseSeeScreenEnabled(1))
        assertFalse(SeeScreenPreferenceSync.parseSeeScreenEnabled(0))
        assertTrue(SeeScreenPreferenceSync.parseSeeScreenEnabled("true"))
        assertTrue(SeeScreenPreferenceSync.parseSeeScreenEnabled("1"))
        assertFalse(SeeScreenPreferenceSync.parseSeeScreenEnabled("false"))
        assertFalse(SeeScreenPreferenceSync.parseSeeScreenEnabled("0"))
        assertFalse(SeeScreenPreferenceSync.parseSeeScreenEnabled("off"))
        assertFalse(SeeScreenPreferenceSync.parseSeeScreenEnabled("unknown"))
        assertFalse(SeeScreenPreferenceSync.parseSeeScreenEnabled(-1))

        val normalCtx = ActiveAppContext(
            appName = "Browser",
            packageName = "ai.alphacompute.native.browser",
            pillLabel = "Browser",
            availableAppFunctions = 0,
            usesAppFunctions = false,
            webUri = "https://example.com",
            isSensitive = false,
        )
        val withCtx = AssistSheetReducer.withForegroundContext(AssistSheetState.defaultState(), normalCtx)
        assertTrue(withCtx.seeScreenEnabled)
        assertNotNull(withCtx.effectiveActiveContext)

        val disabled = AssistSheetReducer.setSeeScreenEnabled(withCtx, false)
        assertFalse(disabled.seeScreenEnabled)
        assertNull(disabled.effectiveActiveContext)
        assertNull(AssistSheetReducer.setSeeScreenEnabled(disabled, true).effectiveActiveContext)
        val replacement = normalCtx.copy(webUri = "https://example.com/new-page")
        val nextPage = AssistSheetReducer.withForegroundContext(withCtx, replacement)
        assertEquals(replacement, nextPage.effectiveActiveContext)
        assertEquals(1, nextPage.contexts.size)
        assertNull(AssistSheetReducer.withForegroundContext(nextPage, replacement.copy(isSensitive = true)).effectiveActiveContext)

        val sensitiveCtx = normalCtx.copy(isSensitive = true, pillLabel = "Private tab")
        val withSensitive = AssistSheetReducer.withForegroundContext(AssistSheetState.defaultState(), sensitiveCtx)
        assertTrue(withSensitive.seeScreenEnabled)
        assertNull(withSensitive.effectiveActiveContext)

        val extractedVault = AlphaOverlayBrokerProtocol.extractAssistContext(
            webUri = null,
            packageName = "com.onepassword.android",
            appLabel = "1Password",
        )
        assertNotNull(extractedVault)
        assertTrue(extractedVault!!.isSensitive)
        val vaultState = AssistSheetReducer.withForegroundContext(AssistSheetState.defaultState(), extractedVault)
        assertNull(vaultState.effectiveActiveContext)
    }

    @Test
    fun documentAndImageAttachmentsRespectCapsAndWireSerialization() {
        assertEquals("application/pdf", ScreenshotAttachmentCodec.normalizeDocumentMimeType("application/pdf", "spec.pdf"))
        assertEquals("text/plain", ScreenshotAttachmentCodec.normalizeDocumentMimeType(null, "notes.txt"))
        assertEquals("text/csv", ScreenshotAttachmentCodec.normalizeDocumentMimeType("application/csv", "data.csv"))
        assertEquals("text/markdown", ScreenshotAttachmentCodec.normalizeDocumentMimeType("text/x-markdown", "README.md"))
        assertEquals("application/json", ScreenshotAttachmentCodec.normalizeDocumentMimeType(null, "config.json"))
        assertNull(ScreenshotAttachmentCodec.normalizeDocumentMimeType("application/octet-stream", "archive.bin"))
        assertTrue(ScreenshotAttachmentCodec.isSupportedDocumentMime("application/pdf"))
        assertFalse(ScreenshotAttachmentCodec.isSupportedDocumentMime("video/mp4", "clip.mp4"))

        val doc = ScreenshotAttachment(
            id = "doc-1",
            displayName = "report.pdf",
            mimeType = "application/pdf",
            base64Data = "JVBERi0xLjQ=",
            dataUrl = "data:application/pdf;base64,JVBERi0xLjQ=",
            width = 0,
            height = 0,
            byteSize = 8,
            sourceUri = "content://docs/report.pdf",
        )
        assertFalse(doc.isImage)
        assertTrue(ScreenshotAttachmentCodec.batchFits(emptyList(), doc))
        assertEquals(
            ScreenshotAttachmentCodec.DEFAULT_SINGLE_FILE_PROMPT,
            ScreenshotAttachmentCodec.defaultPromptForAttachments(listOf(doc)),
        )

        val bigDoc = doc.copy(id = "doc-big", base64Data = "A".repeat(6 * 1024 * 1024))
        assertTrue(ScreenshotAttachmentCodec.batchFits(emptyList(), bigDoc))

        val oversizedImage = ScreenshotAttachment(
            id = "img-big",
            displayName = "huge.jpg",
            mimeType = "image/jpeg",
            base64Data = "A".repeat(6 * 1024 * 1024),
            dataUrl = "data:image/jpeg;base64,AA==",
            width = 2048,
            height = 2048,
            byteSize = 4_500_000,
        )
        assertTrue(oversizedImage.isImage)
        assertFalse(ScreenshotAttachmentCodec.batchFits(emptyList(), oversizedImage))

        val frame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            callId = "call-doc-1",
            conversationId = "conv-7",
            prompt = "Summarize this attachment.",
            images = listOf(doc.toWireImage()),
        )
        val images = JSONObject(frame.bodyUtf8).getJSONArray("images")
        assertEquals(1, images.length())
        assertEquals("application/pdf", images.getJSONObject(0).getString("mimeType"))
        assertEquals("report.pdf", images.getJSONObject(0).getString("name"))
    }

    @Test
    fun freshConversationCarriesTheTurnsStillShown() {
        val shown = listOf(
            AssistTurn(id = 1, userPrompt = "Plan my Saturday", answer = "Hike, then lunch.", receipts = emptyList()),
            AssistTurn(id = 2, userPrompt = "Dropped", answer = "", receipts = emptyList(), isError = true),
        )
        assertEquals(
            "Earlier in this chat:\nUser: Plan my Saturday\nAlpha: Hike, then lunch.\n\nMake it rainy-day friendly",
            AssistSheetReducer.formatPromptWithHistory(shown, "Make it rainy-day friendly"),
        )
        assertEquals("Hi", AssistSheetReducer.formatPromptWithHistory(emptyList(), "Hi"))
    }

    @Test
    fun messageActionsQuoteEditReadAloudAndForkFlowCleanly() = runBlocking {
        var sentPrompt = ""
        var sentContext: ActiveAppContext? = null
        val transport = object : OverlayChatTransport {
            override suspend fun sendChat(
                prompt: String,
                activeContext: ActiveAppContext?,
                sharedAttachments: List<String>,
                nextSnapId: Int,
                timeoutMs: Long,
            ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
                sentPrompt = prompt
                sentContext = activeContext
                return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success(
                    AlphaOverlayBrokerProtocol.BrokerChatReply(
                        text = "Reply to your question.",
                        receipts = emptyList(),
                    ),
                )
            }
        }

        val initial = AssistSheetReducer.setBrokerConnected(AssistSheetState.defaultState(), true)
        val turnOne = AssistSheetReducer.executeChatTurn(initial, transport, "First question")
        assertEquals(1, turnOne.turns.size)

        val openedActions = AssistSheetReducer.toggleMessageActions(turnOne, "a:1")
        assertEquals("a:1", openedActions.selectedActionMessageKey)
        val closedActions = AssistSheetReducer.toggleMessageActions(openedActions, "a:1")
        assertNull(closedActions.selectedActionMessageKey)

        val quoted = AssistSheetReducer.quoteMessage(openedActions, "Reply to your question.")
        assertEquals("Reply to your question.", quoted.replyQuoteText)
        assertNull(quoted.selectedActionMessageKey)

        val turnTwo = AssistSheetReducer.executeChatTurn(quoted, transport, "Tell me more")
        assertEquals(2, turnTwo.turns.size)
        assertEquals("Reply to your question.", turnTwo.turns[1].quotedText)
        assertTrue(sentPrompt.startsWith("> Reply to your question.\n\nTell me more"))
        assertNull(turnTwo.replyQuoteText)
        assertNull(sentContext)

        val store = OverlayReceiptStore(InMemoryOverlayStore())
        store.saveTurns(turnTwo.turns)
        val reloaded = store.loadTurns()
        assertNotNull(reloaded)
        assertEquals("Reply to your question.", reloaded!![1].quotedText)

        val editingTurnTwo = AssistSheetReducer.startEditingTurn(turnTwo, 2)
        val editedTurnTwo = AssistSheetReducer.executeChatTurn(editingTurnTwo, transport, "Refined follow-up")
        assertEquals(2, editedTurnTwo.turns.size)
        assertEquals(1, editedTurnTwo.turns[0].id)
        assertEquals(2, editedTurnTwo.turns[1].id)
        assertEquals("Refined follow-up", editedTurnTwo.turns[1].userPrompt)
        assertEquals("Reply to your question.", editedTurnTwo.turns[1].quotedText)

        val editing = AssistSheetReducer.startEditingTurn(turnTwo, 1)
        assertEquals("First question", editing.composerText)
        assertEquals(1, editing.editingTurnId)
        assertNull(editing.replyQuoteText)
        // spec/app/assistant/composer.md, "Back, or removing the mark, leaves an edit as an ordinary draft"
        val cancelledEdit = AssistSheetReducer.cancelEditing(editing.copy(composerText = "Rewritten question"))
        assertNull(cancelledEdit.editingTurnId)
        assertEquals("Rewritten question", cancelledEdit.composerText)
        // spec/app/assistant/composer.md, "Edit and resend puts a message the owner sent in an empty composer, to be sent as a new message"
        assertEquals(cancelledEdit, AssistSheetReducer.startEditingTurn(cancelledEdit, 1))

        val editedSubmit = AssistSheetReducer.executeChatTurn(editing, transport, "Updated first question")
        assertEquals(turnTwo.conversationVisit + 1, editedSubmit.conversationVisit)
        assertEquals(1, editedSubmit.turns.size)
        assertEquals(1, editedSubmit.turns.single().id)
        assertEquals("Updated first question", editedSubmit.turns.single().userPrompt)
        assertEquals("Reply to your question.", editedSubmit.turns.single().answer)
        assertNull(editedSubmit.editingTurnId)
        assertEquals("", editedSubmit.composerText)
        assertEquals("Updated first question", sentPrompt)

        val reading = AssistSheetReducer.setReadingAloudTurn(turnTwo, 2)
        assertEquals(2, reading.readingAloudTurnId)
        assertNull(AssistSheetReducer.toggleSpeakerMuted(reading).readingAloudTurnId)
        assertNull(AssistSheetReducer.setReadingAloudTurn(reading, null).readingAloudTurnId)

        val forkedAssistant = AssistSheetReducer.forkConversationFromTurn(turnTwo, turnId = 1, includeAssistantReply = true)
        assertEquals(turnTwo.conversationVisit + 1, forkedAssistant.conversationVisit)
        val returned = AssistSheetReducer.withLoadedTurns(forkedAssistant, turnTwo.turns)
        assertEquals(forkedAssistant.conversationVisit + 1, returned.conversationVisit)
        assertEquals(1, forkedAssistant.turns.size)
        assertEquals("Reply to your question.", forkedAssistant.turns.single().answer)

        val forkedUser = AssistSheetReducer.forkConversationFromTurn(turnTwo, turnId = 1, includeAssistantReply = false)
        assertEquals(1, forkedUser.turns.size)
        assertEquals("First question", forkedUser.turns.single().userPrompt)
        assertEquals("", forkedUser.turns.single().answer)
    }

    @Test
    fun lucideIconsBuildValidNonEmptyVectors() {
        val required = listOf(
            AlphaLucideIcons.Maximize2,
            AlphaLucideIcons.Minimize2,
            AlphaLucideIcons.CornerUpLeft,
            AlphaLucideIcons.Copy,
            AlphaLucideIcons.Pencil,
            AlphaLucideIcons.Ellipsis,
            AlphaLucideIcons.GitBranch,
            AlphaLucideIcons.ArrowLeft,
            AlphaLucideIcons.FileText,
            AlphaLucideIcons.Scan,
            AlphaLucideIcons.Globe,
        )
        for (icon in required) {
            assertTrue(icon.root.size > 0)
            assertEquals(24f, icon.viewportWidth, 0.01f)
            assertEquals(24f, icon.viewportHeight, 0.01f)
        }
    }

    @Test
    fun clearActiveWebContextRemovesOnlyExplicitWebPageAttachment() {
        val webContext = ActiveAppContext(
            appName = "example.com",
            packageName = "ai.alphacompute.native.browser",
            pillLabel = "Reading page - example.com",
            availableAppFunctions = 0,
            usesAppFunctions = false,
            webUri = "https://example.com/",
        )
        val screenContext = ActiveAppContext(
            appName = "Calendar",
            packageName = "ai.alphacompute.native.calendar",
            pillLabel = "Reading screen - Calendar",
            availableAppFunctions = 0,
            usesAppFunctions = false,
        )
        val withScreen = AssistSheetReducer.withForegroundContext(AssistSheetState.defaultState(), screenContext)
        assertEquals(screenContext, AssistSheetReducer.clearActiveWebContext(withScreen).activeContext)

        val withWeb = AssistSheetReducer.withForegroundContext(withScreen, webContext)
        assertEquals("https://example.com/", withWeb.activeContext?.webUri)
        val cleared = AssistSheetReducer.clearActiveWebContext(withWeb)
        assertEquals(screenContext, cleared.activeContext)
    }
}

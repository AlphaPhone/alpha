package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.SpeechOutput
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ReplyQuestions
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AssistantAgentReply
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.ChatImageAttachment
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantScreenLayoutTest {

    private class FakeSpeechOutput : SpeechOutput {
        val spoken = mutableListOf<Pair<String, String>>()
        var stopCalls = 0
        var onDispatch: () -> Unit = {}
        var confirmStop: () -> Boolean = { true }
        var releaseCalls = 0
        var lastOnDone: (() -> Unit)? = null
        var lastOnError: (() -> Unit)? = null

        override fun speak(
            utteranceId: String,
            text: String,
            onDone: () -> Unit,
            onError: () -> Unit,
        ) {
            spoken += utteranceId to text
            lastOnDone = onDone
            lastOnError = onError
            onDispatch()
        }

        override fun stop(): Boolean {
            stopCalls += 1
            return confirmStop()
        }

        override fun release() {
            releaseCalls += 1
        }
    }

    private class LevelFakeVoiceBridge(
        private val mode: VoiceCaptureMode = VoiceCaptureMode.LISTENING_SPEECH_API,
    ) : AssistantVoiceBridge {
        var partialCallback: ((String) -> Unit)? = null
        var finalCallback: ((String) -> Unit)? = null
        var endedCallback: (() -> Unit)? = null
        var rmsCallback: ((Float) -> Unit)? = null
        var readyCallback: (() -> Unit)? = null
        var audioEndedCallback: (() -> Unit)? = null
        var beginCalls = 0
        var endCalls = 0

        override var hasPendingCapture = false
        var permission = mode == VoiceCaptureMode.PREPARING || mode == VoiceCaptureMode.LISTENING_SPEECH_API
        override fun hasMicPermission(): Boolean = permission
        override fun isRecognizerAvailable(): Boolean = hasMicPermission()

        override fun beginCapture(
            onPartial: (String) -> Unit,
            onFinal: (String) -> Unit,
            onEnded: () -> Unit,
        ): VoiceCaptureMode = beginCaptureWithLevel(onPartial, onFinal, onEnded, {})

        override fun beginCaptureWithLevel(
            onPartial: (String) -> Unit,
            onFinal: (String) -> Unit,
            onEnded: () -> Unit,
            onRmsLevel: (Float) -> Unit,
            onReady: () -> Unit,
            onAudioEnded: () -> Unit,
        ): VoiceCaptureMode {
            beginCalls += 1
            readyCallback = onReady
            audioEndedCallback = onAudioEnded
            partialCallback = onPartial
            finalCallback = onFinal
            endedCallback = onEnded
            rmsCallback = onRmsLevel
            return mode
        }

        override fun endCapture() {
            endCalls += 1
        }

        override fun release() = Unit
    }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    private val choiceText = "Pick one\n[CHOICE:maps-share id=c7]\nSend now=Share\nSkip=No\n[/CHOICE]"
    private val choiceTurn = AssistantTurn("reply", TurnAuthor.ASSISTANT, choiceText, "Now")
    private val choiceThread = AssistantThread("chat", "Today", "Now", listOf(choiceTurn), "room")

    private fun liveChoices() = RecordingTransport().apply {
        ownerSession.value = requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":3}"""))
        connectionState.value = connectionState.value.copy(mode = TransportMode.BINDER_LIVE)
    }

    @Test
    fun aChoiceIsTheExactLatestQuestionAndDoesNotSendOrErasePrivateDrafts() = runTest {
        val transport = liveChoices()
        val store = AssistantStore(transport, initialThreads = listOf(choiceThread))
        val shown = store.uiState.value
        val name = "maps-share/c7"
        assertTrue(shown.canAnswer(choiceTurn))
        val shot = AssistantScreenshotAttachment("file", "private.jpg", "image/jpeg", "AA==", "data:", 1, 1, 1)
        val page = AssistantNoticePage(listOf(choiceTurn), 0, 1, null, "later")
        for (busy in listOf(
            shown.copy(composerText = " "), shown.copy(attachedScreenshots = listOf(shot)),
            shown.copy(replyingToTurn = choiceTurn), shown.copy(editingTurn = choiceTurn),
            shown.copy(noticePage = page), shown.copy(isSending = true), shown.copy(attachmentRead = AttachmentRead()),
            shown.copy(voiceInput = AssistantVoiceInput(VoiceCaptureMode.MANUAL_INPUT_ONLY)),
            shown.copy(readingAloudTurnId = choiceTurn.id), shown.copy(isRuntimeSheetOpen = true),
        )) assertFalse(busy.canAnswer(choiceTurn))
        store.answerQuestion(shown, choiceTurn.copy(), name, 0)
        store.answerQuestion(shown, choiceTurn, "wrong/c7", 0)
        store.answerQuestion(shown, choiceTurn, name, 2)
        store.updateComposer("My private note")
        store.attachScreenshots(listOf(shot))
        store.answerQuestion(store.uiState.value, choiceTurn, name, 1)
        store.answerQuestion(shown, choiceTurn, name, 1)
        assertEquals("My private note", store.uiState.value.composerText)
        assertEquals(listOf(shot), store.uiState.value.attachedScreenshots)
        store.removeScreenshot(shot.id)
        store.updateComposer("")
        store.answerQuestion(shown, choiceTurn, name, 1)
        assertTrue(transport.sentPrompts.isEmpty())
        assertTrue(store.questionAvailable(name))
        store.answerQuestion(store.uiState.value, choiceTurn, name, 1)
        assertEquals(listOf("Skip"), transport.sentPrompts)
        assertTrue(transport.sentImages.single().isEmpty())
        assertFalse(store.questionAvailable(name))
    }

    @Test
    fun anOldPageOwnerOrReopenedQuestionCannotSelectAnotherAnswer() = runTest {
        val transport = liveChoices()
        val questions = ReplyQuestions()
        val name = "maps-share/c7"
        fun opened() = AssistantStore(transport, initialThreads = listOf(choiceThread), questions = questions)
        val store = opened()
        val screen = store.uiState.value
        val newer = AssistantTurn("later", TurnAuthor.USER, "Later", "Now")
        val changed = screen.copy(threads = listOf(choiceThread.copy(turns = listOf(choiceTurn, newer))))
        assertFalse(changed.canAnswer(choiceTurn))
        assertFalse(changed.canAnswer(newer))
        val session = transport.ownerSession.value
        transport.ownerSession.value = null
        store.answerQuestion(screen, choiceTurn, name, 0)
        assertTrue(transport.sentPrompts.isEmpty())
        transport.ownerSession.value = session
        store.answerQuestion(screen, choiceTurn, name, 1)
        val reopened = opened()
        reopened.answerQuestion(reopened.uiState.value, choiceTurn, name, 0)
        assertEquals(listOf("Skip"), transport.sentPrompts)
    }

    @Test
    fun scopedQuestionsKeepThreeInboxOptionsAndRejectAmbiguousOrIncompleteOffers() {
        val inbox = "[CHOICE:inbox-thread-a.b:9 id=a.b:9 allow_custom]\nreply=Reply\nlater=Later\narchive=Archive\n[/CHOICE]"
        val draft = inbox.replace("inbox-thread", "inbox-draft")
        val parsed = AssistantRichTextParser.parse("$inbox\n$draft")
        assertEquals(listOf("inbox-thread-a.b:9/a.b:9", "inbox-draft-a.b:9/a.b:9"), parsed.choices.map { it.name })
        assertEquals(3, parsed.choices.first().options.size)
        for (invalid in listOf(
            "$inbox\n$inbox", inbox.replace("later=Later", "later=reply"), inbox.replace("later=Later", "reply=Later"),
            inbox.replace("later=Later", "bad"), inbox.replace("later=Later", "later= "), inbox.replace(" id=a.b:9", ""),
        )) assertTrue(AssistantRichTextParser.parse(invalid).choices.isEmpty())
        assertTrue(AssistantRichTextParser.parse(inbox, streaming = true).choices.isEmpty())
    }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test
    fun aHiddenScreenCommandCannotBeSentFromAnAssistantChoiceOrSpokenAloud() = runTest {
        val transport = liveChoices()
        for (command in listOf(
            "Please describe this screen", "Press Next", "Please fill Search with private words",
            "Type Tokyo into the Search cities field", "Could you please enter private words in the Title field",
            "Please fill Message Alpha on the Ask Alpha sheet with  private draft", "Fill Message Alpha with: private draft",
            "Could you please fill Message Alpha on the Ask Alpha sheet with: private draft",
        )) {
            val turn = choiceTurn.copy(text = choiceText.replace("Send now=Share", "$command=Skip this"))
            val store = AssistantStore(transport, initialThreads = listOf(choiceThread.copy(turns = listOf(turn))))
            val parsed = AssistantRichTextParser.parse(turn.text)
            assertTrue(parsed.choices.isEmpty())
            assertEquals("Pick one", parsed.spokenText)
            store.answerQuestion(store.uiState.value, turn, "maps-share/c7", 0)
            assertTrue(store.questionAvailable("maps-share/c7"))
            assertTrue(transport.sentPrompts.isEmpty())
        }
    }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test
    fun readAloudAndTalkNeverFallBackToHiddenOptionValues() = runTest {
        val hidden = choiceText.substringAfter("\n")
        val speech = FakeSpeechOutput()
        val voice = LevelFakeVoiceBridge()
        val transport = RecordingTransport { _, _ -> AssistantAgentReply(hidden) }
        val thread = choiceThread.copy(turns = listOf(choiceTurn.copy(text = hidden)))
        val store = AssistantStore(transport, initialThreads = listOf(thread), voiceBridge = voice, speechOutput = speech)
        store.toggleReadAloud(choiceTurn.id)
        assertNull(store.uiState.value.readingAloudTurnId)
        store.openVoiceSheet()
        store.submitPrompt("Options", fromVoice = true)
        assertTrue(speech.spoken.isEmpty())
        assertTrue(store.uiState.value.isVoiceSheetOpen)
        assertFalse(store.uiState.value.isSending)
    }

    private class RecordingTransport(
        private val replyProvider: suspend (String, List<ChatImageAttachment>) -> AssistantAgentReply = { prompt, _ ->
            AssistantAgentReply(text = "Reply to: $prompt")
        },
    ) : AlphaAgentTransport {
        val sentPrompts = mutableListOf<String>()
        val sentImages = mutableListOf<List<ChatImageAttachment>>()

        override val ownerSession = MutableStateFlow<ResidentSession?>(null)
        override val connectionState =
            MutableStateFlow(AgentConnectionState(modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL))

        override fun connect() = Unit
        override fun disconnect() = Unit
        override suspend fun refreshRuntimeStatus() = Unit

        override suspend fun sendAssistantPrompt(prompt: String, threadId: String?): AssistantAgentReply {
            sentPrompts.add(prompt)
            sentImages.add(emptyList())
            return replyProvider(prompt, emptyList())
        }

        override suspend fun sendAssistantPrompt(
            prompt: String,
            threadId: String?,
            attachments: List<String>,
            images: List<ChatImageAttachment>,
        ): AssistantAgentReply {
            sentPrompts.add(prompt)
            sentImages.add(images)
            return replyProvider(prompt, images)
        }

        override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null
        override suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis =
            NoteAgentAnalysis(summary = "ok", actionItems = emptyList())
    }

    @Test
    fun documentAttachmentsValidateMimesLimitsAndWireFormat() = runTest {
        assertEquals("application/pdf", AssistantScreenshotCodec.resolveSupportedDocumentMime("application/pdf", "spec.pdf"))
        assertEquals("text/plain", AssistantScreenshotCodec.resolveSupportedDocumentMime("text/plain; charset=utf-8", "notes.txt"))
        assertEquals("text/csv", AssistantScreenshotCodec.resolveSupportedDocumentMime("text/comma-separated-values", "table.csv"))
        assertEquals("text/markdown", AssistantScreenshotCodec.resolveSupportedDocumentMime("application/octet-stream", "README.md"))
        assertEquals("application/json", AssistantScreenshotCodec.resolveSupportedDocumentMime("application/octet-stream", "config.json"))
        assertNull(AssistantScreenshotCodec.resolveSupportedDocumentMime("audio/mpeg", "song.mp3"))
        assertNull(AssistantScreenshotCodec.resolveSupportedDocumentMime("video/mp4", "clip.mp4"))
        assertNull(AssistantScreenshotCodec.resolveSupportedDocumentMime("application/octet-stream", "archive.zip"))

        val doc = AssistantScreenshotCodec.createDocumentAttachment(
            bytes = "{\"ok\":true}".toByteArray(),
            mimeType = "application/json",
            rawDisplayName = "report.json",
            sourceUri = "content://com.android.providers.downloads/document/1",
        )
        assertNotNull(doc)
        assertTrue(doc!!.isDocument)
        assertEquals("application/json", doc.mimeType)
        assertEquals("report.json", doc.displayName)
        assertTrue(doc.dataUrl.startsWith("data:application/json;base64,"))

        val oversizedImage = AssistantScreenshotAttachment(
            id = "img-big",
            displayName = "big.jpg",
            mimeType = "image/jpeg",
            base64Data = "A".repeat(AssistantScreenshotCodec.MAX_IMAGE_BASE64_CHARS + 1),
            dataUrl = "data:image/jpeg;base64,A",
            width = 2048,
            height = 2048,
            byteSize = 4_000_000,
        )
        assertFalse(AssistantScreenshotCodec.batchFits(emptyList(), oversizedImage))

        val largeDoc = AssistantScreenshotAttachment(
            id = "doc-large",
            displayName = "book.pdf",
            mimeType = "application/pdf",
            base64Data = "A".repeat(AssistantScreenshotCodec.MAX_IMAGE_BASE64_CHARS + 1024),
            dataUrl = "data:application/pdf;base64,A",
            width = 0,
            height = 0,
            byteSize = 4_000_000,
        )
        assertTrue(AssistantScreenshotCodec.batchFits(emptyList(), largeDoc))

        val frames = mutableListOf<BrokerRequestFrame>()
        val probe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                frames += frame
                return when {
                    frame.method == "GET" && frame.path == AlphaBinderContract.PATH_CONVERSATIONS ->
                        BrokerResponseFrame(frame.callId, 200, """{"conversations":[{"id":"conv-doc-1"}]}""")
                    frame.method == "POST" && frame.path == "/api/conversations/conv-doc-1/messages" ->
                        BrokerResponseFrame(frame.callId, 200, """{"fullText":"JSON parsed cleanly."}""")
                    else -> BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
                }
            }
        }
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        val store = AssistantStore(transport, InMemoryAssistantPersistence())
        store.attachScreenshots(listOf(doc))
        assertEquals(3, store.uiState.value.remainingAttachmentSlots)
        assertEquals(ComposerRightAction.SEND, store.uiState.value.composerRightAction)
        store.submitPrompt()

        val msgBody = frames.last().bodyJson.orEmpty()
        assertTrue(msgBody.contains("\"text\":\"${AssistantScreenshotCodec.DEFAULT_SINGLE_FILE_PROMPT}\""))
        assertTrue(msgBody.contains("\"mimeType\":\"application/json\""))
        assertTrue(msgBody.contains("\"name\":\"report.json\""))
        assertEquals("JSON parsed cleanly.", store.uiState.value.activeThread!!.turns.last().text)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun dynamicComposerRightSlotSwitchesBetweenMicSendAndStopWithCancellation() = runTest {
        val gate = CompletableDeferred<AssistantAgentReply>()
        val transport = RecordingTransport { _, _ -> gate.await() }
        val store = AssistantStore(transport, InMemoryAssistantPersistence())

        assertEquals(ComposerRightAction.MIC, store.uiState.value.composerRightAction)

        store.updateComposer("   ")
        assertEquals(ComposerRightAction.MIC, store.uiState.value.composerRightAction)

        store.updateComposer("Draft prompt")
        assertEquals(ComposerRightAction.SEND, store.uiState.value.composerRightAction)

        val job = launch { store.submitPrompt() }
        advanceUntilIdle()
        assertTrue(store.uiState.value.isSending)
        assertEquals(ComposerRightAction.STOP, store.uiState.value.composerRightAction)

        job.cancel()
        advanceUntilIdle()
        assertFalse(store.uiState.value.isSending)
        assertEquals(ComposerRightAction.MIC, store.uiState.value.composerRightAction)
    }

    @Test
    fun inlineVoiceControlsHandleMicMuteSpeakerMuteRmsAndSpeechFlow() = runTest {
        val voice = LevelFakeVoiceBridge(VoiceCaptureMode.LISTENING_SPEECH_API)
        val speech = FakeSpeechOutput()
        val transport = RecordingTransport { _, _ -> AssistantAgentReply(text = "Spoken weather update.") }
        val store = AssistantStore(
            transport = transport,
            persistence = InMemoryAssistantPersistence(),
            voiceBridge = voice,
            speechOutput = speech,
        )

        var spokenFinal: String? = null
        store.openVoiceSheet { spokenFinal = it }
        assertTrue(store.uiState.value.isVoiceSheetOpen)
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
        assertFalse(store.uiState.value.isVoiceMicMuted)
        assertFalse(store.uiState.value.isSpeakerMuted)

        voice.rmsCallback?.invoke(1.5f)
        assertEquals(1f, store.uiState.value.voiceRmsLevel, 0.001f)
        for (invalid in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, -0.1f)) {
            voice.rmsCallback?.invoke(invalid)
            assertEquals(0f, store.uiState.value.voiceRmsLevel, 0.001f)
        }
        voice.rmsCallback?.invoke(0.75f)
        assertEquals(0.75f, store.uiState.value.voiceRmsLevel, 0.001f)

        voice.partialCallback?.invoke("What is the weather")
        assertEquals("What is the weather", store.uiState.value.voiceTranscript)

        store.toggleVoiceMicMuted()
        assertTrue(store.uiState.value.isVoiceMicMuted)
        assertEquals(VoiceUiPhase.MUTED, store.uiState.value.voicePhase)
        assertEquals(0f, store.uiState.value.voiceRmsLevel, 0.001f)

        store.toggleVoiceMicMuted()
        assertFalse(store.uiState.value.isVoiceMicMuted)
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
        assertEquals(2, voice.beginCalls)

        voice.finalCallback?.invoke("What is the weather today")
        assertEquals("What is the weather today", spokenFinal)

        store.submitPrompt(explicitPrompt = spokenFinal, fromVoice = true)
        assertTrue(store.uiState.value.isVoiceSheetOpen)
        assertEquals(VoiceUiPhase.SPEAKING, store.uiState.value.voicePhase)
        assertEquals(1, speech.spoken.size)
        assertEquals("Spoken weather update.", speech.spoken.single().second)

        store.toggleSpeakerMuted()
        assertTrue(store.uiState.value.isSpeakerMuted)
        assertTrue(speech.stopCalls >= 1)
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
        assertEquals(VoiceCaptureMode.LISTENING_SPEECH_API, store.uiState.value.voiceMode)
        val turn = requireNotNull(store.uiState.value.activeThread).turns.last().id
        store.toggleReadAloud(turn)
        speech.lastOnDone?.invoke()
        assertNull(store.uiState.value.readingAloudTurnId)
        assertEquals(3, voice.beginCalls)

        store.submitPrompt(explicitPrompt = "Second voice turn", fromVoice = true)
        assertEquals(1, speech.spoken.size)

        store.closeVoiceSheet()
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertEquals(VoiceUiPhase.IDLE, store.uiState.value.voicePhase)
    }

    @Test
    fun aQueuedRecognizerWaitsForReadinessAndOnlyItsFinalCanSubmit() {
        val voice = LevelFakeVoiceBridge(VoiceCaptureMode.PREPARING)
        val store = AssistantStore(RecordingTransport(), voiceBridge = voice)
        val finals = mutableListOf<String>()
        store.openVoiceSheet { _, words -> finals.add(words) }
        assertEquals(VoiceUiPhase.STARTING, store.uiState.value.voicePhase)
        val staleReady = checkNotNull(voice.readyCallback)
        val staleEnd = checkNotNull(voice.audioEndedCallback)
        store.toggleVoiceMicMuted()
        store.toggleVoiceMicMuted()
        staleReady()
        staleEnd()
        assertEquals(VoiceUiPhase.STARTING, store.uiState.value.voicePhase)
        voice.readyCallback?.invoke()
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
        voice.partialCallback?.invoke("early words")
        voice.rmsCallback?.invoke(0.6f)
        voice.audioEndedCallback?.invoke()
        voice.readyCallback?.invoke()
        voice.partialCallback?.invoke("late words")
        voice.rmsCallback?.invoke(0.7f)
        assertEquals(VoiceUiPhase.TRANSCRIBING, store.uiState.value.voicePhase)
        assertEquals(0f, store.uiState.value.voiceRmsLevel, 0.001f)
        assertEquals("early words", store.uiState.value.voiceTranscript)
        assertTrue(finals.isEmpty())
        voice.finalCallback?.invoke("final words")
        voice.finalCallback?.invoke("duplicate")
        assertEquals(listOf("final words"), finals)
        store.closeVoiceSheet()
        store.openVoiceSheet()
        voice.endedCallback?.invoke()
        voice.readyCallback?.invoke()
        assertEquals(VoiceUiPhase.MUTED, store.uiState.value.voicePhase)
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    fun switchingAppsBeforeRecognizerReadinessHandsOffOnceEvenWhenListeningAgainAfterSpeech() = runTest {
        for (afterReply in listOf(false, true)) {
            val voice = LevelFakeVoiceBridge(VoiceCaptureMode.PREPARING)
            val speech = FakeSpeechOutput()
            val store = AssistantStore(RecordingTransport(), voiceBridge = voice, speechOutput = speech)
            store.openVoiceSheet { _, _ -> error("Retired recognizer submitted locally") }
            if (afterReply) {
                voice.readyCallback?.invoke()
                store.submitPrompt("Go Home", fromVoice = true)
                assertEquals(VoiceUiPhase.SPEAKING, store.uiState.value.voicePhase)
                requireNotNull(speech.lastOnDone)()
            }
            assertEquals(VoiceUiPhase.STARTING, store.uiState.value.voicePhase)
            voice.hasPendingCapture = true
            val handoff = store.leaveVoiceScreen(true) { error("No reply is pending") }
            assertEquals(AssistantVoiceHandoff("", false), handoff)
            voice.readyCallback?.invoke()
            voice.partialCallback?.invoke("late")
            voice.finalCallback?.invoke("late")
            speech.lastOnDone?.invoke()
            assertFalse(store.uiState.value.isVoiceSheetOpen)
            assertFalse(store.uiState.value.voiceHoldsScreen)
            assertEquals(if (afterReply) 2 else 1, voice.beginCalls)
            assertNull(store.leaveVoiceScreen(true) { error("Duplicate handoff") })
        }
    }

    @Test
    fun aStartingSheetWithoutItsOwnLivePermittedRecordingCannotHandOff() {
        for (reason in listOf("no recording", "permission", "owner", "mute", "stop")) {
            val voice = LevelFakeVoiceBridge(VoiceCaptureMode.PREPARING)
            var allowed = true
            val store = AssistantStore(RecordingTransport(), voiceBridge = voice, voiceAllowed = { allowed })
            store.openVoiceSheet { _, _ -> error("Interrupted capture submitted locally") }
            voice.hasPendingCapture = reason != "no recording"
            when (reason) {
                "permission" -> voice.permission = false
                "owner" -> allowed = false
                "mute" -> store.toggleVoiceMicMuted()
                "stop" -> store.closeVoiceSheet()
            }
            assertNull(store.leaveVoiceScreen(true) { error("Stale handoff") })
            voice.readyCallback?.invoke()
            voice.finalCallback?.invoke("late")
            assertFalse(store.uiState.value.isVoiceSheetOpen)
        }
    }

    @Test
    fun micMuteDiscardsUnsentWordsAndIgnoresThePreviousRecognizerAfterRestart() {
        val voice = LevelFakeVoiceBridge()
        val store = AssistantStore(RecordingTransport(), voiceBridge = voice)
        store.openVoiceSheet { _, _ -> error("retired final cannot send") }
        val retired = voice.finalCallback
        val partial = voice.partialCallback
        val level = voice.rmsCallback
        partial?.invoke("Discard this")
        store.toggleVoiceMicMuted()
        assertEquals("", store.uiState.value.voiceTranscript)
        store.toggleVoiceMicMuted()
        partial?.invoke("Stale partial")
        level?.invoke(0.88f)
        retired?.invoke("Stale final")
        assertEquals(0f, store.uiState.value.voiceRmsLevel, 0.001f)
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
        assertEquals(AssistantVoiceHandoff("", false), store.handOffVoice {})
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aTypedVoicePromptSendsOnceWithoutStartingTalkOrHoldingTheDisplay() = runTest {
        val reply = CompletableDeferred<AssistantAgentReply>()
        val transport = RecordingTransport { _, _ -> reply.await() }
        val voice = LevelFakeVoiceBridge(VoiceCaptureMode.MANUAL_INPUT_ONLY)
        val speech = FakeSpeechOutput()
        val store = AssistantStore(transport, voiceBridge = voice, speechOutput = speech)
        store.updateComposer("Other draft")
        store.openVoiceSheet { _, _ -> error("A typed prompt cannot auto-submit") }
        val manual = store.uiState.value
        assertTrue(manual.canFillVoicePrompt)
        assertTrue(store.updateVoiceTranscript(manual.voiceVisit, "Typed question", manual))
        assertTrue(transport.sentPrompts.isEmpty())
        val send = launch { store.submitPrompt(store.uiState.value.voiceTranscript, fromVoice = true) }
        advanceUntilIdle()
        assertTrue(store.uiState.value.isSending)
        assertFalse(store.uiState.value.voiceHoldsScreen)
        assertNull(store.handOffVoice { error("Manual input handed off Talk") })
        reply.complete(AssistantAgentReply("Private answer"))
        send.join()
        assertEquals(listOf("Typed question"), transport.sentPrompts)
        assertEquals("Other draft", store.uiState.value.composerText)
        assertEquals("Private answer", store.uiState.value.activeThread!!.turns.last().text)
        assertFalse(store.uiState.value.voiceHoldsScreen)
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertFalse(store.uiState.value.isVoiceMicMuted)
        assertTrue(speech.spoken.isEmpty())
        assertEquals(1, voice.beginCalls)
    }

    // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stopVoiceRetiresAThinkingTurnAndIgnoresALateReplyWithoutStoppingANewVisit() = runTest {
        val gate = CompletableDeferred<AssistantAgentReply>()
        val voice = LevelFakeVoiceBridge()
        val speech = FakeSpeechOutput()
        val store = AssistantStore(RecordingTransport { _, _ -> gate.await() }, voiceBridge = voice, speechOutput = speech)
        store.openVoiceSheet()
        val visit = store.uiState.value.voiceVisit
        val sending = launch { store.submitPrompt("First turn", fromVoice = true) }
        advanceUntilIdle()
        assertEquals(VoiceUiPhase.THINKING, store.uiState.value.voicePhase)
        var cancellations = 0
        store.stopVoiceConversation(visit) {
            assertNull(store.pendingSend)
            cancellations++
        }
        assertEquals(1, cancellations)
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertFalse(store.uiState.value.voiceHoldsScreen)
        assertFalse(store.uiState.value.isSending)
        assertNotNull(store.uiState.value.lastError)
        store.openVoiceSheet()
        store.stopVoiceConversation(visit) { error("Retired Stop affected a new visit") }
        gate.complete(AssistantAgentReply("Late reply"))
        sending.join()
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
        assertEquals(listOf("First turn"), store.uiState.value.visibleTurns.map { it.text })
        assertTrue(speech.spoken.isEmpty())
        assertEquals(2, voice.beginCalls)
    }

    // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun audioInterruptionRetiresTheSpokenSendEvenAfterLeavingTheActivity() = runTest {
        for (phase in listOf("thinking", "handoff", "stopped", "reply before listener", "failure before listener")) {
            val reply = CompletableDeferred<AssistantAgentReply>()
            val voice = LevelFakeVoiceBridge()
            val speech = FakeSpeechOutput()
            var allowed = true
            val store = AssistantStore(
                RecordingTransport { _, _ -> reply.await() }, voiceBridge = voice, speechOutput = speech, voiceAllowed = { allowed },
            )
            store.openVoiceSheet()
            val sending = launch { store.submitPrompt("Spoken question", fromVoice = true) }
            advanceUntilIdle()
            assertNotNull(store.pendingSend)
            if (phase == "handoff") assertTrue(requireNotNull(store.leaveVoiceScreen(true) { error("Late handoff") }).replyPending)
            if (phase == "stopped") assertNull(store.leaveVoiceScreen(false) { error("Unexpected handoff") })
            allowed = false
            if (!phase.endsWith("before listener")) {
                var interrupted = 0
                store.retireVoice {
                    assertNull(store.pendingSend)
                    interrupted++
                }
                assertEquals(1, interrupted)
                allowed = true
            }
            if (phase == "failure before listener") reply.completeExceptionally(IllegalStateException())
            else reply.complete(AssistantAgentReply("Late answer"))
            sending.join()
            allowed = true
            store.keepHandedOffReply()
            val state = store.uiState.value
            assertEquals(phase, listOf("Spoken question"), state.visibleTurns.map { it.text })
            assertFalse(phase, state.isVoiceSheetOpen || state.isSending)
            assertNull(phase, state.lastError)
            assertTrue(phase, speech.spoken.isEmpty())
            assertEquals(phase, 1, voice.beginCalls)
        }
    }

    // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aTypedSendSurvivesAudioLossIncludingTheManualVoiceFallback() = runTest {
        for (manual in listOf(false, true)) {
            val reply = CompletableDeferred<AssistantAgentReply>()
            val voice = LevelFakeVoiceBridge(VoiceCaptureMode.MANUAL_INPUT_ONLY)
            var allowed = true
            val store = AssistantStore(RecordingTransport { _, _ -> reply.await() }, voiceBridge = voice, voiceAllowed = { allowed })
            if (manual) store.openVoiceSheet() else store.updateComposer("Typed")
            val sending = launch {
                if (manual) store.submitPrompt("Typed", fromVoice = true) else store.submitPrompt()
            }
            advanceUntilIdle()
            val pending = requireNotNull(store.pendingSend)
            allowed = false
            store.retireVoice { error("Cancelled a text message") }
            assertTrue(pending === store.pendingSend)
            reply.complete(AssistantAgentReply("Text answer"))
            sending.join()
            assertEquals(listOf("Typed", "Text answer"), store.uiState.value.visibleTurns.map { it.text })
            assertFalse(store.uiState.value.isVoiceSheetOpen)
        }
    }

    // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
    @Test
    fun selectingATextChoiceDuringSpeechRetiresTheReplyBeforeSending() = runTest {
        for (confirmed in listOf(true, false)) {
            val order = mutableListOf<String>()
            val transport = RecordingTransport { prompt, _ ->
                order += prompt
                AssistantAgentReply("Choose one")
            }
            val speech = FakeSpeechOutput()
            val voice = LevelFakeVoiceBridge()
            val store = AssistantStore(transport, voiceBridge = voice, speechOutput = speech)
            store.openVoiceSheet()
            store.submitPrompt("Options", fromVoice = true)
            val done = requireNotNull(speech.lastOnDone)
            val failed = requireNotNull(speech.lastOnError)
            speech.confirmStop = {
                order += "stop"
                done()
                confirmed
            }
            store.submitPrompt("First")
            done()
            failed()
            assertEquals(if (confirmed) listOf("Options", "stop", "First") else listOf("Options", "stop"), order)
            assertFalse(store.uiState.value.isVoiceSheetOpen)
            assertEquals(!confirmed, store.uiState.value.lastError != null)
            assertEquals(1, voice.beginCalls)
            assertEquals(1, speech.spoken.size)
            assertNull(store.leaveVoiceScreen(true) { error("Replaced reply handed off") })
        }
    }

    // spec/app/voice/index.md, "Interrupt stops Alpha speaking and listens for the next turn"
    @Test
    fun interruptListensOnceAfterConfirmedSilenceWithoutMutingTheNextAnswer() = runTest {
        val voice = LevelFakeVoiceBridge()
        val speech = FakeSpeechOutput()
        val store = AssistantStore(RecordingTransport(), voiceBridge = voice, speechOutput = speech)
        store.openVoiceSheet()
        store.submitPrompt("First turn", fromVoice = true)
        val first = store.playbackVisit
        val done = requireNotNull(speech.lastOnDone)
        val failed = requireNotNull(speech.lastOnError)
        speech.confirmStop = {
            done()
            assertEquals(1, voice.beginCalls)
            true
        }
        store.interruptVoiceReply(first)
        assertEquals(1, speech.stopCalls)
        assertEquals(2, voice.beginCalls)
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
        assertFalse(store.uiState.value.isSpeakerMuted)
        voice.partialCallback?.invoke("Next words")
        done()
        failed()
        store.interruptVoiceReply(first)
        assertEquals("Next words", store.uiState.value.voiceTranscript)
        speech.confirmStop = { true }
        store.submitPrompt("Next words", fromVoice = true)
        store.interruptVoiceReply(first)
        assertEquals(VoiceUiPhase.SPEAKING, store.uiState.value.voicePhase)
        assertEquals(2, speech.spoken.size)
        assertEquals(1, speech.stopCalls)
        val second = store.playbackVisit
        store.stopVoiceConversation(store.uiState.value.voiceVisit) { error("No pending send") }
        store.interruptVoiceReply(second)
        requireNotNull(speech.lastOnDone)()
        assertEquals(2, speech.stopCalls)
        assertEquals(2, voice.beginCalls)
        assertFalse(store.uiState.value.isVoiceSheetOpen)
    }

    // spec/app/voice/index.md, "Interrupt stops Alpha speaking and listens for the next turn"
    @Test
    fun interruptCannotStartCaptureAfterAnUnconfirmedStopOrLossOfAccess() = runTest {
        for (reason in listOf("stop", "permission", "lock", "owner", "release")) {
            val voice = LevelFakeVoiceBridge()
            val speech = FakeSpeechOutput()
            var allowed = true
            val store = AssistantStore(RecordingTransport(), voiceBridge = voice, speechOutput = speech, voiceAllowed = { allowed })
            store.openVoiceSheet()
            store.submitPrompt("Test", fromVoice = true)
            val ticket = store.playbackVisit
            when (reason) {
                "owner" -> store.replaceOwner(InMemoryAssistantPersistence())
                "release" -> store.release()
                else -> speech.confirmStop = {
                    voice.permission = reason != "permission"
                    allowed = reason != "lock"
                    reason != "stop"
                }
            }
            store.interruptVoiceReply(ticket)
            requireNotNull(speech.lastOnDone)()
            store.interruptVoiceReply(ticket)
            assertFalse(reason, store.uiState.value.isVoiceSheetOpen)
            assertEquals(reason, 1, voice.beginCalls)
            if (reason == "stop") assertNotNull(store.uiState.value.lastError)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aNonDuplexMicWaitsForTheActualReplyEndAndResumesOnlyOnce() = runTest {
        val gate = CompletableDeferred<AssistantAgentReply>()
        val voice = LevelFakeVoiceBridge()
        val speech = FakeSpeechOutput()
        val store = AssistantStore(RecordingTransport { _, _ -> gate.await() }, voiceBridge = voice, speechOutput = speech)
        store.openVoiceSheet()
        val sending = launch { store.submitPrompt("Test", fromVoice = true) }
        advanceUntilIdle()
        store.toggleVoiceMicMuted()
        assertEquals(VoiceUiPhase.THINKING, store.uiState.value.voicePhase)
        gate.complete(AssistantAgentReply(text = "This is my reply."))
        sending.join()
        store.toggleVoiceMicMuted()
        store.toggleVoiceMicMuted()
        assertEquals(VoiceUiPhase.SPEAKING, store.uiState.value.voicePhase)
        assertEquals(1, voice.beginCalls)
        speech.lastOnDone?.invoke()
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
        speech.lastOnError?.invoke()
        assertEquals(2, voice.beginCalls)
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    @Test
    fun unconfirmedReadAloudStopPreventsCaptureAndReplayEvenAfterALateCompletion() = runTest {
        val voice = LevelFakeVoiceBridge()
        val speech = FakeSpeechOutput()
        val store = AssistantStore(RecordingTransport(), voiceBridge = voice, speechOutput = speech)
        store.submitPrompt("Read this")
        val turn = requireNotNull(store.uiState.value.activeThread).turns.last().id
        store.toggleReadAloud(turn)
        speech.confirmStop = { false }
        store.openVoiceSheet()
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertNotNull(store.uiState.value.lastError)
        speech.lastOnDone?.invoke()
        speech.confirmStop = { true }
        store.toggleReadAloud(turn)
        store.openVoiceSheet()
        assertNull(store.handOffVoice { error("Retired reading opened the microphone") })
        assertEquals(1, speech.spoken.size)
        assertEquals(0, voice.beginCalls)
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    fun replayingTheSameAnswerReplacesTheReadAloudControl() = runTest {
        val speech = FakeSpeechOutput()
        val store = AssistantStore(RecordingTransport(), speechOutput = speech)
        store.submitPrompt("Read this")
        val turn = requireNotNull(store.uiState.value.activeThread).turns.last().id
        store.toggleReadAloud(turn)
        val first = store.playbackVisit
        val done = requireNotNull(speech.lastOnDone)
        store.toggleReadAloud(turn)
        store.toggleReadAloud(turn)
        val second = store.playbackVisit
        assertTrue(first !== second)
        done()
        assertTrue(second === store.playbackVisit)
        assertEquals(turn, store.uiState.value.readingAloudTurnId)
        store.stopReadAloud()
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    fun aThrowingStopCannotResumeTalkThroughAnInlineOrDelayedCallback() = runTest {
        val voice = LevelFakeVoiceBridge()
        val speech = FakeSpeechOutput()
        val store = AssistantStore(RecordingTransport(), voiceBridge = voice, speechOutput = speech)
        store.openVoiceSheet()
        store.submitPrompt("Hello", fromVoice = true)
        val turn = requireNotNull(store.uiState.value.activeThread).turns.last().id
        speech.confirmStop = {
            speech.lastOnDone?.invoke()
            error("Audio service unavailable")
        }
        store.toggleSpeakerMuted()
        speech.lastOnError?.invoke()
        store.toggleVoiceMicMuted()
        store.openVoiceSheet()
        store.toggleReadAloud(turn)
        assertEquals(1, speech.stopCalls)
        assertEquals(1, speech.spoken.size)
        assertEquals(1, voice.beginCalls)
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertNotNull(store.uiState.value.lastError)
        assertNull(store.handOffVoice { error("Unconfirmed stop handed off Talk") })
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    fun losingVoiceAccessDiscardsLateRecognitionAndBlocksAHandedOffReplyRestart() = runTest {
        val voice = LevelFakeVoiceBridge()
        val speech = FakeSpeechOutput()
        var allowed = true
        val store = AssistantStore(RecordingTransport(), voiceBridge = voice, speechOutput = speech, voiceAllowed = { allowed })
        store.openVoiceSheet { _, _ -> error("Retired capture submitted words") }
        allowed = false
        requireNotNull(voice.finalCallback)("Private words")
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        allowed = true
        store.openVoiceSheet()
        store.submitPrompt("Hello", fromVoice = true)
        assertNotNull(store.handOffVoice { error("Wrong owner resumed the microphone") })
        allowed = false
        requireNotNull(speech.lastOnDone)()
        store.openVoiceSheet()
        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertEquals(2, voice.beginCalls)
    }

    // spec/app/voice/output.md, "Story: Listen to a message, a note or a page"
    @Test
    fun aFailedReadingRetiresBeforeAnInlineCallbackAndCanReplayOnlyAfterConfirmedStop() = runTest {
        val speech = FakeSpeechOutput()
        val store = AssistantStore(RecordingTransport(), speechOutput = speech)
        store.submitPrompt("Read this")
        val turn = requireNotNull(store.uiState.value.activeThread).turns.last().id
        store.toggleReadAloud(turn)
        val failed = requireNotNull(speech.lastOnError)
        val done = requireNotNull(speech.lastOnDone)
        speech.confirmStop = { done(); failed(); true }
        failed()
        assertEquals(1, speech.stopCalls)
        assertNull(store.uiState.value.readingAloudTurnId)
        assertNotNull(store.uiState.value.lastError)
        store.toggleReadAloud(turn)
        failed()
        done()
        assertEquals(turn, store.uiState.value.readingAloudTurnId)
        assertEquals(1, speech.stopCalls)
        requireNotNull(speech.lastOnDone)()
        assertEquals(2, speech.stopCalls)
        assertNull(store.uiState.value.readingAloudTurnId)
    }

    @Test
    fun terminalCallbacksCannotReleaseTheMicrophoneOrHandoffWhenStopIsUnconfirmed() = runTest {
        for (success in listOf(true, false)) {
            val speech = FakeSpeechOutput()
            val voice = LevelFakeVoiceBridge()
            val store = AssistantStore(RecordingTransport(), voiceBridge = voice, speechOutput = speech)
            store.openVoiceSheet()
            store.submitPrompt("Hello", fromVoice = true)
            var handedOver = 0
            assertNotNull(store.handOffVoice { handedOver++ })
            speech.confirmStop = {
                speech.lastOnDone?.invoke()
                if (success) false else error("Audio service unavailable")
            }
            requireNotNull(if (success) speech.lastOnDone else speech.lastOnError)()
            speech.lastOnDone?.invoke()
            speech.lastOnError?.invoke()
            store.openVoiceSheet()
            assertEquals(0, handedOver)
            assertEquals(1, voice.beginCalls)
            assertEquals(1, speech.stopCalls)
            assertFalse(store.uiState.value.isVoiceSheetOpen)
            assertEquals("Speech could not be stopped. Restart Alpha.", store.uiState.value.lastError)
        }
    }

    @Test
    fun inlineFailureOrThrowAfterDoneRequiresANewOwnerRequestEvenAfterConfirmedStop() = runTest {
        for (throwAfterDone in listOf(true, false)) {
            val speech = FakeSpeechOutput()
            val voice = LevelFakeVoiceBridge()
            val store = AssistantStore(RecordingTransport(), voiceBridge = voice, speechOutput = speech)
            store.openVoiceSheet()
            speech.onDispatch = {
                if (throwAfterDone) {
                    requireNotNull(speech.lastOnDone)()
                    error("Audio dispatch failed")
                }
                requireNotNull(speech.lastOnError)()
            }
            store.submitPrompt("Hello", fromVoice = true)
            assertEquals(1, speech.stopCalls)
            assertEquals(1, voice.beginCalls)
            assertFalse(store.uiState.value.isVoiceSheetOpen)
            assertNotNull(store.uiState.value.lastError)
            store.openVoiceSheet()
            assertEquals(2, voice.beginCalls)
        }
    }

    @Test
    fun aFailedVoiceTurnRemainsMutedUntilTheOwnerResumes() = runTest {
        val voice = LevelFakeVoiceBridge()
        val store = AssistantStore(RecordingTransport { _, _ -> error("private provider diagnostics") }, voiceBridge = voice)
        store.openVoiceSheet()
        store.submitPrompt("Test", fromVoice = true)
        assertEquals("Alpha couldn’t confirm the outcome. Check this chat before trying again.", store.uiState.value.lastError)
        assertNull(store.uiState.value.retryablePrompt)
        assertEquals(VoiceUiPhase.MUTED, store.uiState.value.voicePhase)
        assertTrue(store.uiState.value.isVoiceMicMuted)
        assertNull(store.handOffVoice {})
        assertEquals(1, voice.beginCalls)
        store.toggleVoiceMicMuted()
        assertEquals(2, voice.beginCalls)
        assertEquals(VoiceUiPhase.LISTENING, store.uiState.value.voicePhase)
    }

    @Test
    fun messageActionsSupportReplyQuoteEditResendForkAndReadAloudToggle() = runTest {
        val persistence = InMemoryAssistantPersistence()
        val transport = RecordingTransport()
        val speech = FakeSpeechOutput()
        val store = AssistantStore(
            transport = transport,
            persistence = persistence,
            speechOutput = speech,
        )

        store.updateComposer("First question")
        store.submitPrompt()
        val initialTurns = store.uiState.value.activeThread!!.turns
        assertEquals(2, initialTurns.size)
        val firstUserTurn = initialTurns[0]
        val firstAssistantTurn = initialTurns[1]

        store.toggleTurnSelection(firstAssistantTurn.id)
        assertEquals(firstAssistantTurn.id, store.uiState.value.selectedTurnId)
        store.toggleTurnSelection(firstAssistantTurn.id)
        assertNull(store.uiState.value.selectedTurnId)

        store.toggleReadAloud(firstAssistantTurn.id)
        assertEquals(firstAssistantTurn.id, store.uiState.value.readingAloudTurnId)
        assertEquals(1, speech.spoken.size)
        val firstDone = requireNotNull(speech.lastOnDone)
        val firstError = requireNotNull(speech.lastOnError)
        store.toggleReadAloud(firstAssistantTurn.id)
        assertNull(store.uiState.value.readingAloudTurnId)
        assertTrue(speech.stopCalls >= 1)

        store.toggleReadAloud(firstAssistantTurn.id)
        assertNotEquals(speech.spoken.first().first, speech.spoken.last().first)
        firstDone()
        firstError()
        assertEquals(firstAssistantTurn.id, store.uiState.value.readingAloudTurnId)
        speech.lastOnDone?.invoke()
        assertNull(store.uiState.value.readingAloudTurnId)

        store.startReplyToTurn(firstAssistantTurn.id)
        assertEquals(firstAssistantTurn.id, store.uiState.value.replyingToTurn?.id)
        store.updateComposer("Tell me more")
        store.submitPrompt()
        assertNull(store.uiState.value.replyingToTurn)
        val turnsAfterReply = store.uiState.value.activeThread!!.turns
        assertEquals(4, turnsAfterReply.size)
        assertEquals(firstAssistantTurn.text, turnsAfterReply[2].quotedText)
        assertTrue(transport.sentPrompts.last().contains("Quoting:"))
        assertTrue(transport.sentPrompts.last().contains("Tell me more"))

        val originalThreadId = store.uiState.value.activeThreadId
        val forkedThreadId = store.forkConversationFromTurn(firstAssistantTurn.id)
        assertNotNull(forkedThreadId)
        assertNotEquals(originalThreadId, forkedThreadId)
        assertEquals(forkedThreadId, store.uiState.value.activeThreadId)
        assertEquals(2, store.uiState.value.activeThread!!.turns.size)
        assertEquals("First question", store.uiState.value.activeThread!!.turns[0].text)
        assertNotEquals(firstUserTurn.id, store.uiState.value.activeThread!!.turns[0].id)

        val persistedFork = persistence.loadThreads().first { it.id == forkedThreadId }
        assertEquals(2, persistedFork.turns.size)

        store.selectThread(originalThreadId)
        val turnToEdit = store.uiState.value.activeThread!!.turns[2]
        store.startEditingTurn(turnToEdit.id)
        assertEquals(turnToEdit.id, store.uiState.value.editingTurn?.id)
        assertEquals("Tell me more", store.uiState.value.composerText)

        store.cancelEditing()
        assertNull(store.uiState.value.editingTurn)
        assertEquals("Tell me more", store.uiState.value.composerText)
        assertTrue(store.uiState.value.attachedScreenshots.isEmpty())

        store.updateComposer("")
        store.startEditingTurn(turnToEdit.id)
        store.updateComposer("Edited follow-up question")
        store.submitPrompt()
        assertNull(store.uiState.value.editingTurn)
        val turnsAfterEdit = store.uiState.value.activeThread!!.turns
        assertEquals(4, turnsAfterEdit.size)
        assertEquals("Edited follow-up question", turnsAfterEdit[2].text)
        assertEquals("Reply to: Edited follow-up question", turnsAfterEdit[3].text)

        val reloadedOriginal = persistence.loadThreads().first { it.id == originalThreadId }
        assertEquals(4, reloadedOriginal.turns.size)
        assertEquals("Edited follow-up question", reloadedOriginal.turns[2].text)
        assertTrue(AssistantDbSchema.CREATE_TURNS_SQL.contains("quoted_text TEXT"))
    }

    @Test
    fun attachmentBatchCapEnforcesFourFilesAndStopsReadAloudOnThreadSwitch() = runTest {
        val speech = FakeSpeechOutput()
        val store = AssistantStore(
            transport = RecordingTransport(),
            persistence = InMemoryAssistantPersistence(),
            speechOutput = speech,
        )
        val docs = (1..5).map { idx ->
            AssistantScreenshotCodec.createDocumentAttachment(
                bytes = "line-$idx".toByteArray(),
                mimeType = "text/plain",
                rawDisplayName = "note-$idx.txt",
                sourceUri = "content://docs/$idx",
            )!!
        }
        store.attachScreenshots(docs)
        assertEquals(4, store.uiState.value.attachedScreenshots.size)
        assertEquals(0, store.uiState.value.remainingAttachmentSlots)
        assertNotNull(store.uiState.value.attachmentNotice)

        store.clearAttachmentNotice()
        assertNull(store.uiState.value.attachmentNotice)

        store.submitPrompt(explicitPrompt = "Read this answer")
        val assistantTurnId = store.uiState.value.activeThread!!.turns.last().id
        store.toggleReadAloud(assistantTurnId)
        assertEquals(assistantTurnId, store.uiState.value.readingAloudTurnId)

        store.startNewThread()
        assertNull(store.uiState.value.readingAloudTurnId)
        assertTrue(speech.stopCalls >= 1)
    }
}

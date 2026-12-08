package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AntiSlopGuard
import ai.alphacompute.nativeapp.common.ipc.AssistantAgentReply
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.CallAgentInsight
import ai.alphacompute.nativeapp.common.ipc.NoteAgentAnalysis
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStateTest {

    private class FakeVoiceBridge(
        private val mode: VoiceCaptureMode,
    ) : AssistantVoiceBridge {
        var partialCallback: ((String) -> Unit)? = null
        var finalCallback: ((String) -> Unit)? = null
        var endCalls = 0

        override fun hasMicPermission(): Boolean = mode == VoiceCaptureMode.LISTENING_SPEECH_API
        override fun isRecognizerAvailable(): Boolean = mode == VoiceCaptureMode.LISTENING_SPEECH_API

        override fun beginCapture(
            onPartial: (String) -> Unit,
            onFinal: (String) -> Unit,
            onEnded: () -> Unit,
        ): VoiceCaptureMode {
            partialCallback = onPartial
            finalCallback = onFinal
            return mode
        }

        override fun endCapture() {
            endCalls += 1
        }

        override fun release() = Unit
    }

    private fun createStore(
        persistence: AssistantPersistence = InMemoryAssistantPersistence(),
        voiceBridge: AssistantVoiceBridge = NoOpVoiceBridge(),
        probe: BinderBrokerProbe = object : BinderBrokerProbe {
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() = Unit
        },
    ): AssistantStore {
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        return AssistantStore(transport, persistence, voiceBridge)
    }

    @Test
    fun sqliteSchemaAndReceiptCodecRoundTripCleanly() {
        assertTrue(AssistantDbSchema.CREATE_THREADS_SQL.contains("CREATE TABLE IF NOT EXISTS threads"))
        assertTrue(AssistantDbSchema.CREATE_TURNS_SQL.contains("receipts_json TEXT NOT NULL"))

        val receipts = listOf(
            ToolCallReceipt(
                id = "r1",
                category = ToolReceiptCategory.PHONE_USE,
                title = "Phone Use · VirtualDisplay",
                summary = "Checked \"Keychron\" order #KC-4821",
                executionTier = "VirtualDisplay",
                verified = true,
            ),
            ToolCallReceipt(
                id = "r2",
                category = ToolReceiptCategory.MESSAGES,
                title = "Messages · Draft",
                summary = "Sent to Maya",
                executionTier = "Direct OS",
                verified = false,
            ),
        )
        val json = AssistantDbSchema.serializeReceipts(receipts)
        val parsed = AssistantDbSchema.deserializeReceipts(json)
        assertEquals(receipts, parsed)
    }

    @Test
    fun threadHistoryAndReceiptsPersistAcrossRestart() = runTest {
        val sharedDb = InMemoryAssistantPersistence()
        val first = createStore(persistence = sharedDb)
        first.startNewThread()
        first.updateComposer("Check my calendar for tomorrow")
        first.submitPrompt()

        val createdThreadId = first.uiState.value.activeThreadId

        // Cold relaunch reading from the same durable database
        val relaunched = createStore(persistence = sharedDb)
        val restored = relaunched.uiState.value.threads.firstOrNull { it.id == createdThreadId }
        assertTrue("Thread must survive restart", restored != null)
        assertEquals(2, restored!!.turns.size)
        assertEquals(TurnAuthor.USER, restored.turns[0].author)
        assertEquals(ToolReceiptCategory.CALENDAR, restored.turns[1].receipts.first().category)
    }

    @Test
    fun speechRecognizerCallbacksStreamPartialsAndLiveBinderAnswersChat() = runTest {
        val capturedPaths = mutableListOf<String>()
        val liveProbe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                capturedPaths += "${frame.method} ${frame.path}"
                return BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """{"reply":"Calendar clear after 5 PM.","toolTitle":"Calendar · Read","toolSummary":"0 evening events","executionTier":"AppFunctions"}""",
                )
            }
        }
        val fakeVoice = FakeVoiceBridge(VoiceCaptureMode.LISTENING_SPEECH_API)
        val store = createStore(voiceBridge = fakeVoice, probe = liveProbe)

        var autoSubmitted: String? = null
        store.openVoiceSheet { autoSubmitted = it }
        assertEquals(VoiceCaptureMode.LISTENING_SPEECH_API, store.uiState.value.voiceMode)

        fakeVoice.partialCallback?.invoke("Check my evening")
        assertEquals("Check my evening", store.uiState.value.voiceTranscript)

        fakeVoice.finalCallback?.invoke("Check my evening calendar")
        assertEquals("Check my evening calendar", autoSubmitted)

        store.submitPrompt(explicitPrompt = autoSubmitted)
        assertTrue(capturedPaths.contains("POST ${AlphaBinderContract.PATH_CHAT}"))
        val last = store.uiState.value.activeThread!!.turns.last()
        assertEquals("Calendar clear after 5 PM.", last.text)
        assertFalse(AntiSlopGuard.containsCannedAck(last.text))
    }

    @Test
    fun startsEmptyWithoutSeededDemoThreadsAndHandlesShareSheetIntents() = runTest {
        val store = createStore()
        assertTrue(store.uiState.value.threads.isEmpty())
        assertNull(store.uiState.value.activeThread)

        val sharedTextDraft = AssistantShareIntentParser.extractDraft(
            action = "android.intent.action.SEND",
            mimeType = "text/plain",
            subject = "Log excerpt",
            text = "NullPointerException at Main.kt:42",
            streamUris = emptyList(),
        )
        assertEquals("Log excerpt\nNullPointerException at Main.kt:42", sharedTextDraft)

        val sharedMultiDraft = AssistantShareIntentParser.extractDraft(
            action = "android.intent.action.SEND_MULTIPLE",
            mimeType = "image/*",
            subject = null,
            text = null,
            streamUris = listOf("content://media/1/img1.png", "content://media/1/img2.png"),
        )
        assertEquals("Shared 2 images", sharedMultiDraft)

        store.applySharedDraft(sharedTextDraft!!)
        assertEquals("Log excerpt\nNullPointerException at Main.kt:42", store.uiState.value.composerText)
        assertTrue(store.uiState.value.threads.isEmpty())

        store.submitPrompt()
        assertEquals(1, store.uiState.value.threads.size)
        val active = store.uiState.value.activeThread!!
        assertEquals(2, active.turns.size)
        assertEquals(TurnAuthor.USER, active.turns[0].author)
        assertFalse(AntiSlopGuard.containsCannedAck(active.turns[1].text))
    }

    @Test
    fun contextBuilderOmitsRawTurnBodiesAndAgentOpenHandlesNewAndPromptDraft() = runTest {
        val store = createStore()
        store.submitPrompt(explicitPrompt = "Private prompt secret-body-9921")
        val state = store.uiState.value
        val snapshot = AssistantContextBuilder.fromState(state)
        val wireJson = snapshot.toBoundedSnapshotJson()
        assertEquals("assistant", snapshot.view)
        assertEquals("chat", snapshot.screen)
        assertEquals(state.activeThreadId, snapshot.focusedEntityId)
        assertFalse(wireJson.contains("secret-body-9921"))

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openPrompt = VerifiedAgentOpen(
            uri = "alpha://assistant/new?prompt=Summarize+today",
            claimId = "c-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(AssistantAgentOpenHandler.apply(store, openPrompt))
        assertEquals("Summarize today", store.uiState.value.composerText)
        assertEquals(2, store.uiState.value.threads.size)
        assertTrue(store.uiState.value.activeThread!!.turns.isEmpty())
        assertEquals(listOf(true to null), replies)

        val wrongHost = VerifiedAgentOpen(
            uri = "alpha://notes/new",
            claimId = "c-2",
            ticket = 2,
            nonce = "n-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertFalse(AssistantAgentOpenHandler.apply(store, wrongHost))
        assertEquals(false to "RouteRefused", replies.last())
    }

    @Test
    fun submitPromptResetsSendingOnTransportFailureAndRetryReusesUserTurn() = runTest {
        var shouldFail = true
        val flakyTransport = object : AlphaAgentTransport {
            override val connectionState: StateFlow<AgentConnectionState> =
                MutableStateFlow(AgentConnectionState(modelLabel = ""))
            override fun connect() = Unit
            override fun disconnect() = Unit
            override suspend fun refreshRuntimeStatus() = Unit
            override suspend fun sendAssistantPrompt(prompt: String, threadId: String?): AssistantAgentReply {
                if (shouldFail) {
                    throw IllegalStateException("Local model timed out")
                }
                return AssistantAgentReply(text = "Logs look clean.")
            }
            override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null
            override suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis {
                return NoteAgentAnalysis(summary = "ok", actionItems = emptyList())
            }
        }
        val persistence = InMemoryAssistantPersistence()
        val store = AssistantStore(flakyTransport, persistence)
        assertEquals(AlphaBinderContract.DEFAULT_LOCAL_MODEL, store.currentModelLabel())

        store.submitPrompt(explicitPrompt = "Summarize logs")
        assertFalse(store.uiState.value.isSending)
        assertEquals("Local model timed out", store.uiState.value.lastError)
        assertEquals("Summarize logs", store.uiState.value.retryablePrompt)
        assertEquals(1, store.uiState.value.activeThread!!.turns.size)
        assertEquals(TurnAuthor.USER, store.uiState.value.activeThread!!.turns.single().author)

        shouldFail = false
        store.submitPrompt(explicitPrompt = store.uiState.value.retryablePrompt)
        assertFalse(store.uiState.value.isSending)
        assertNull(store.uiState.value.lastError)
        assertNull(store.uiState.value.retryablePrompt)
        val turns = store.uiState.value.activeThread!!.turns
        assertEquals(2, turns.size)
        assertEquals(TurnAuthor.USER, turns[0].author)
        assertEquals("Summarize logs", turns[0].text)
        assertEquals(TurnAuthor.ASSISTANT, turns[1].author)
        assertEquals("Logs look clean.", turns[1].text)
        assertEquals(2, persistence.loadThreads().single().turns.size)

        shouldFail = true
        store.submitPrompt(explicitPrompt = "Follow up")
        assertEquals("Local model timed out", store.uiState.value.lastError)
        store.startNewThread()
        assertNull(store.uiState.value.lastError)
        assertNull(store.uiState.value.retryablePrompt)
    }

    @Test
    fun assistantActivityHandsOffActiveVoiceOnlyWhenBackgroundedAcrossApps() {
        assertTrue(AssistantActivity.shouldHandoffVoiceOnStop(true, false, false))
        assertFalse(AssistantActivity.shouldHandoffVoiceOnStop(false, false, false))
        assertFalse(AssistantActivity.shouldHandoffVoiceOnStop(true, true, false))
        assertFalse(AssistantActivity.shouldHandoffVoiceOnStop(true, false, true))
    }

    @Test
    fun onboardingGateTriggersOnlyOnCleanUnconfiguredLaunch() {
        assertTrue(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "android.intent.action.MAIN",
                hasDirectPayload = false,
                hasExistingThreads = false,
            ),
        )
        assertTrue(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "ai.alphacompute.native.assistant.OPEN",
                hasDirectPayload = false,
                hasExistingThreads = false,
            ),
        )
        assertFalse(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "android.intent.action.SEND",
                hasDirectPayload = false,
                hasExistingThreads = false,
            ),
        )
        assertFalse(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "android.intent.action.MAIN",
                hasDirectPayload = true,
                hasExistingThreads = false,
            ),
        )
        assertFalse(
            AssistantOnboardingGate.shouldCheckWelcomeForIntent(
                action = "android.intent.action.MAIN",
                hasDirectPayload = false,
                hasExistingThreads = true,
            ),
        )
        assertTrue(AssistantOnboardingGate.needsWelcomeFromStatus(oobeCompleted = 0, configured = 0))
        assertFalse(AssistantOnboardingGate.needsWelcomeFromStatus(oobeCompleted = 1, configured = 0))
        assertFalse(AssistantOnboardingGate.needsWelcomeFromStatus(oobeCompleted = 0, configured = 1))
        assertFalse(AssistantOnboardingGate.needsWelcomeFromStatus(oobeCompleted = 1, configured = 1))
    }
}

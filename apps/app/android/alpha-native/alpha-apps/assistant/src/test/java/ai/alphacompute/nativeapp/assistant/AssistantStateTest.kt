package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AntiSlopGuard
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val last = store.uiState.value.activeThread.turns.last()
        assertEquals("Calendar clear after 5 PM.", last.text)
        assertFalse(AntiSlopGuard.containsCannedAck(last.text))
    }

    @Test
    fun defaultThreadIncludesStructuredReceiptsAndZeroCannedAcks() {
        val store = createStore()
        val turns = store.uiState.value.activeThread.turns
        assertEquals(4, turns.size)

        val receipts = turns.flatMap { it.receipts }
        assertTrue(receipts.any { it.category == ToolReceiptCategory.CALENDAR })
        assertTrue(receipts.any { it.category == ToolReceiptCategory.MESSAGES })
        assertTrue(receipts.any { it.category == ToolReceiptCategory.PHONE_USE })
        turns.filter { it.author == TurnAuthor.ASSISTANT }.forEach { turn ->
            assertFalse("Unexpected canned ack: ${turn.text}", AntiSlopGuard.containsCannedAck(turn.text))
        }
    }
}

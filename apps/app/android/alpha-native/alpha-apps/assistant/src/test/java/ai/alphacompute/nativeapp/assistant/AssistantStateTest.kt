package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AntiSlopGuard
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStateTest {

    private fun createStore(): AssistantStore {
        val transport = ResilientAlphaAgentTransport(
            probe = object : BinderBrokerProbe {
                override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
                override fun unbind() = Unit
            },
        )
        return AssistantStore(transport)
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

    @Test
    fun submittingPromptAppendsUserAndAssistantTurnsAndClearsComposer() = runTest {
        val store = createStore()
        store.startNewThread()
        assertTrue(store.uiState.value.activeThread.turns.isEmpty())

        store.updateComposer("Check my calendar for afternoon conflicts")
        store.submitPrompt()

        val active = store.uiState.value.activeThread
        assertEquals(2, active.turns.size)
        assertEquals(TurnAuthor.USER, active.turns[0].author)
        assertEquals(TurnAuthor.ASSISTANT, active.turns[1].author)
        assertEquals("", store.uiState.value.composerText)
        assertFalse(AntiSlopGuard.containsCannedAck(active.turns[1].text))
        assertEquals(ToolReceiptCategory.CALENDAR, active.turns[1].receipts.first().category)
    }

    @Test
    fun voiceSheetSubmitsExplicitTranscriptAndCloses() = runTest {
        val store = createStore()
        store.openVoiceSheet()
        assertTrue(store.uiState.value.isVoiceSheetOpen)

        store.updateVoiceTranscript("Track my order from Keychron")
        store.submitPrompt(explicitPrompt = store.uiState.value.voiceTranscript)

        assertFalse(store.uiState.value.isVoiceSheetOpen)
        assertEquals("", store.uiState.value.voiceTranscript)
        val lastTurn = store.uiState.value.activeThread.turns.last()
        assertEquals(TurnAuthor.ASSISTANT, lastTurn.author)
        assertEquals(ToolReceiptCategory.PHONE_USE, lastTurn.receipts.first().category)
    }
}

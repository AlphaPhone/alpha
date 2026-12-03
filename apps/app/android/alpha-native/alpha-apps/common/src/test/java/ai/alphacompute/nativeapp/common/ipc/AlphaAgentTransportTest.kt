package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.nativeapp.common.ui.computeMonogramInitials
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaAgentTransportTest {

    private class FakeBinderProbe(
        private val bindSucceeds: Boolean,
        private val statusJson: String? = null,
    ) : BinderBrokerProbe {
        var unbindCalls = 0
        private var disconnectCallback: (() -> Unit)? = null

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            disconnectCallback = onDisconnected
            if (bindSucceeds) {
                onConnected(statusJson)
            }
            return bindSucceeds
        }

        override fun unbind() {
            unbindCalls += 1
        }

        fun simulateDisconnect() {
            disconnectCallback?.invoke()
        }
    }

    @Test
    fun fallsBackToLocalRuntimeWhenBinderServiceUnavailable() = runTest {
        val probe = FakeBinderProbe(bindSucceeds = false)
        val transport = ResilientAlphaAgentTransport(probe)

        transport.connect()
        assertEquals(TransportMode.LOCAL_FALLBACK, transport.connectionState.value.mode)
        assertEquals(AlphaBinderContract.DEFAULT_LOCAL_MODEL, transport.connectionState.value.modelLabel)

        val reply = transport.sendAssistantPrompt("Move my 3pm design sync with Maya to 4:30")
        assertFalse(AntiSlopGuard.containsCannedAck(reply.text))
        assertEquals(1, reply.receipts.size)
        assertEquals(ToolReceiptCategory.CALENDAR, reply.receipts.first().category)
        assertTrue(reply.receipts.first().verified)
    }

    @Test
    fun transitionsToBinderLiveAndRecoversOnDisconnect() {
        val probe = FakeBinderProbe(
            bindSucceeds = true,
            statusJson = """{"ready":true,"localModel":"Gemma 4 E2B (Q4)"}""",
        )
        val transport = ResilientAlphaAgentTransport(probe)

        transport.connect()
        assertEquals(TransportMode.BINDER_LIVE, transport.connectionState.value.mode)
        assertEquals("Gemma 4 E2B (Q4)", transport.connectionState.value.modelLabel)

        probe.simulateDisconnect()
        assertEquals(TransportMode.LOCAL_FALLBACK, transport.connectionState.value.mode)
        assertEquals(AlphaBinderContract.DEFAULT_LOCAL_MODEL, transport.connectionState.value.modelLabel)

        transport.disconnect()
        assertEquals(1, probe.unbindCalls)
    }

    @Test
    fun localBackendNeverProducesCannedAcksAcrossCategories() = runTest {
        val transport = ResilientAlphaAgentTransport(FakeBinderProbe(bindSucceeds = false))
        val prompts = listOf(
            "Check my calendar for tomorrow",
            "Text Maya I am five minutes away",
            "Track my package from Keychron",
            "Add oat milk to my grocery note",
            "Summarize my voicemail from Dr. Priya Nair",
            "What is the weather in San Francisco?",
        )

        for (prompt in prompts) {
            val reply = transport.sendAssistantPrompt(prompt)
            assertTrue("Reply should be non-blank for: $prompt", reply.text.isNotBlank())
            assertFalse("Reply must not start with canned ack: ${reply.text}", AntiSlopGuard.containsCannedAck(reply.text))
        }
    }

    @Test
    fun callerLookupAndNoteAnalysisReturnGroundedResults() = runTest {
        val transport = ResilientAlphaAgentTransport(FakeBinderProbe(bindSucceeds = false))

        val businessInsight = transport.lookupCallerOrVoicemail("(415) 890-2410", null)
        assertNotNull(businessInsight)
        assertEquals("Blue Bottle Roasters", businessInsight!!.label)
        assertFalse(businessInsight.isVoicemailSummary)

        val voicemailInsight = transport.lookupCallerOrVoicemail("(415) 555-0194", "Dr. Priya Nair")
        assertNotNull(voicemailInsight)
        assertTrue(voicemailInsight!!.isVoicemailSummary)

        val noteAnalysis = transport.analyzeNote(
            title = "Weekend Packing",
            body = "",
            uncheckedItems = listOf("USB-C PD charger", "Passport"),
        )
        assertTrue(noteAnalysis.summary.contains("2 open checklist item"))
        assertEquals(2, noteAnalysis.actionItems.size)
        assertFalse(AntiSlopGuard.containsCannedAck(noteAnalysis.summary))
    }

    @Test
    fun computesCleanMonogramInitials() {
        assertEquals("ML", computeMonogramInitials("Maya Lin"))
        assertEquals("DN", computeMonogramInitials("Dr. Priya Nair"))
        assertEquals("S", computeMonogramInitials("Sam"))
        assertEquals("#", computeMonogramInitials("   "))
    }
}

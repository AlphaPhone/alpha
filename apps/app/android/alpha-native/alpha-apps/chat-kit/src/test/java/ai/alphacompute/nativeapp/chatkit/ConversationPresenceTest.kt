package ai.alphacompute.nativeapp.chatkit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ConversationPresenceTest {
    @Test
    fun pausedReadbacksNeverAdvertiseAnOldConversation() = runTest {
        val reports = mutableListOf<String?>()
        val presence = ConversationPresence<String>(initiallyResumed = false) { reports.add(it) }
        presence.select("first")
        presence.renew()
        presence.setResumed(true)
        presence.renew()
        presence.setResumed(false)
        presence.select("second")
        presence.renew(force = true)
        presence.setResumed(true)
        presence.clear()
        presence.setResumed(false)
        presence.setResumed(true)
        assertEquals(listOf("first", null, null, "second", null), reports)
    }

    @Test
    fun lateForegroundLeaseIsReleasedWithoutReplayingQueuedVisits() = runTest {
        val gate = CompletableDeferred<Unit>()
        val reports = mutableListOf<String?>()
        val presence = ConversationPresence<String> {
            if (it == "first") gate.await()
            reports.add(it)
        }
        val show = launch(start = CoroutineStart.UNDISPATCHED) { presence.select("first") }
        val changed = launch(start = CoroutineStart.UNDISPATCHED) { presence.select("replacement") }
        val paused = launch(start = CoroutineStart.UNDISPATCHED) { presence.setResumed(false) }
        assertFalse(presence.isResumed)
        gate.complete(Unit)
        show.join()
        changed.join()
        paused.join()
        assertEquals(listOf("first", null), reports)
        presence.setResumed(true)
        assertEquals(listOf("first", null, "replacement"), reports)
    }
}

package ai.alphacompute.os.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayChatResetTest {
    @Test
    fun cancelOrReturnRetiresTheConfirmationAndCannotResolveANewerVisit() {
        val reset = OverlayChatReset()
        assertNull(reset.begin("unprepared"))
        val first = checkNotNull(reset.begin(null))
        assertNull(reset.begin(null))
        reset.cancel()
        val second = checkNotNull(reset.begin(null))
        assertNull(reset.complete(first, false, true, "old", null))
        assertNull(reset.ticket)
        assertNull(reset.complete(second, false, true, "current", null))
        assertNull(reset.begin("old"))
        reset.cancel()
        assertNull(reset.begin("current"))
        assertFalse(reset.active)
    }

    @Test
    fun requireAnActualConfirmationAndUseTheTicketOnlyOnce() {
        val reset = OverlayChatReset()
        val missing = checkNotNull(reset.begin(null))
        assertTrue(reset.complete(missing, false, true, " ", null) != null)
        assertFalse(reset.active)
        for (ok in listOf(false, true)) {
            val prepare = checkNotNull(reset.begin(null))
            assertNull(reset.complete(prepare, false, true, "one", null))
            assertEquals("one", reset.ticket)
            val confirm = checkNotNull(reset.begin("one"))
            assertNull(reset.begin("one"))
            val status = reset.complete(confirm, true, ok, null, "busy")
            assertEquals(ok, status == "New chat ready")
            assertFalse(reset.active)
            assertNull(reset.complete(confirm, true, true, null, null))
        }
    }
}

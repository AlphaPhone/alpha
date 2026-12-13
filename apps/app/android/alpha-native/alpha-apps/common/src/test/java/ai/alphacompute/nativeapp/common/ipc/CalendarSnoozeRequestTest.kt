// spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
package ai.alphacompute.nativeapp.common.ipc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarSnoozeRequestTest {
    private val now = 1_900_000_000_000L
    private val until = now + 600_000L
    private val owner = "a".repeat(64)
    private fun session(scope: String = owner, epoch: Int = 3) =
        requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"$scope","epoch":$epoch}"""))

    private fun snooze() = requireNotNull(CalendarSnoozeRequest.create(session(), "r_1", 7L, until))

    @Test
    fun oneExactReceiptMatchesOnlyTheReviewedAttemptAndLiveSession() {
        val first = snooze()
        val replay = requireNotNull(CalendarSnoozeRequest.read(first.argument, now))
        assertEquals(first.receipt, replay.receipt)
        assertTrue(replay.receipt.endsWith("|8|$until"))
        assertNotEquals(snooze().receipt, replay.receipt)
        assertEquals("r_1", replay.id)
        assertEquals(7, replay.revision)
        assertEquals(until, replay.untilMs)
        assertTrue(replay.matches(session()))
        assertFalse(replay.matches(session("b".repeat(64))))
        assertFalse(replay.matches(session(epoch = 4)))
        assertFalse(replay.matches(null))
    }

    @Test
    fun rejectNoncanonicalOrLateRequestsBeforeOpeningTheOwnerStore() {
        val raw = snooze().argument
        for (arg in listOf(
            null, "", "$raw|other", raw.uppercase(), raw.dropLast(1), raw.repeat(2),
            raw.replace(owner, owner.drop(1)), raw.replace("|3|", "|0|"), raw.replace("|3|", "|+3|"),
            raw.replace("|7|", "|07|"), raw.replace("|7|", "|2147483647|"), raw.replace("|7|", "|0|"),
            raw.replace("r_1", "r:1"), raw.replace("r_1", "r.1"),
            raw.replace("r_1", "../x"), raw.replace("r_1", "r|x"), raw.replace("r_1", ""),
            raw.replace(until.toString(), "1.9E12"),
        )) assertNull(CalendarSnoozeRequest.read(arg, now))
        assertNull(CalendarSnoozeRequest.create(session(), "bad/path", 1, until))
        assertNull(CalendarSnoozeRequest.create(session(), "x", Int.MAX_VALUE.toLong(), until))
        assertNull(CalendarSnoozeRequest.read(raw, now - 1))
        assertNull(CalendarSnoozeRequest.read(raw, now + 15_001))
        assertNull(CalendarSnoozeRequest.read(raw, until))
    }
}

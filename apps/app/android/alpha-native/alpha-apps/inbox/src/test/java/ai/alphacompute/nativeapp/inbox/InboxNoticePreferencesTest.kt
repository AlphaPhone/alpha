// spec/app/inbox/notices.md, "Story: Hear about new mail"
package ai.alphacompute.nativeapp.inbox

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxNoticePreferencesTest {
    private fun watch(phase: String, allowed: Boolean = true, other: Boolean = false) =
        JSONObject().put("status", phase).put("notificationsAllowed", allowed).put("otherMailbox", other)

    @Test
    fun enrollmentRequiresTheGrantAcceptedByTheMailHistoryWorker() {
        val account = GoogleMailAccount("grant", "alice@example.org", true, listOf("google.gmail.triage"))
        assertTrue(account.supportsMailWatch)
        assertFalse(account.copy(connected = false).supportsMailWatch)
        assertFalse(account.copy(capabilities = listOf("google.gmail.drafts", "google.gmail.manage")).supportsMailWatch)
    }

    @Test
    fun enrollmentNeedsPermissionAndConnectivityWhileAnExistingMailboxCanAlwaysWithdraw() {
        val other = requireNotNull(MailWatch.read(watch("disabled", other = true)))
        assertTrue(other.replacing)
        assertFalse(other.selected)
        assertTrue(other.canChange(true))
        assertFalse(other.canChange(false))
        assertFalse(requireNotNull(MailWatch.read(watch("disabled", allowed = false))).canChange(true))
        for (phase in listOf(
            "watching-new-mail", "waiting", "catching-up", "retrying", "unsupported", "grant-unavailable",
            "history-expired", "capacity-reached",
        )) {
            val current = requireNotNull(MailWatch.read(watch(phase, allowed = false)))
            assertTrue(phase, current.selected)
            assertTrue(phase, current.canChange(false))
        }
    }

    @Test
    fun incompleteChecksSurfaceGapsAndAnInvalidStatusDoesNotOfferActions() {
        val partial = requireNotNull(MailWatch.read(watch("watching-new-mail").put("incompleteCatchup", true)))
        assertTrue(partial.summary.contains("missing"))
        assertTrue(requireNotNull(MailWatch.read(watch("waiting").put("uncertainNotices", 3))).summary.contains("missing"))
        assertNull(MailWatch.read(null))
        assertNull(MailWatch.read(watch("watching-new-mail", other = true)))
        assertNull(MailWatch.read(watch("unknown")))
        assertNull(MailWatch.read(watch("disabled").put("notificationsAllowed", "yes")))
    }
}

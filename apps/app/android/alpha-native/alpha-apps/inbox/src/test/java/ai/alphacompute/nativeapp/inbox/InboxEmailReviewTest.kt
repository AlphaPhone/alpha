// spec/app/inbox/message.md, "Story: Ask Alpha about a message"
package ai.alphacompute.nativeapp.inbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxEmailReviewTest {
    private val summary = MailSummary(
        id = "private-row", threadId = "conversation", subject = "Confidential",
        from = "Sender", to = listOf("Recipient"), snippet = "snippet", receivedAt = "2026-02-09",
        labels = listOf("INBOX"), isUnread = false, isStarred = false, historyId = "15",
    )
    private val message = MailFullMessage(summary, "Read these terms", "<b>not the body</b>")
    private val state = InboxUiState(
        connectionStatus = InboxConnectionStatus.CONNECTED,
        accounts = listOf(GoogleMailAccount("grant", "owner@example.org", true, listOf("google.gmail.triage", "google.gmail.mailbox"))),
        activeAccountId = "grant", selectedMessageId = summary.id, threadMessages = listOf(message),
    )

    @Test
    fun onlyTheSameLoadedMessageAndRevisionMayLeaveInbox() {
        val review = requireNotNull(InboxEmailReview.from(state, summary))
        assertTrue(review.matches(state))
        assertTrue(review.matches(listOf(message)))
        assertFalse(review.email.json.contains("not the body"))
        assertFalse(review.matches(state.copy(activeAccountId = "another")))
        assertFalse(review.matches(state.copy(selectedMessageId = "another")))
        assertFalse(review.matches(state.copy(connectionStatus = InboxConnectionStatus.OFFLINE_CACHE)))
        assertFalse(review.matches(listOf(message, message)))
        assertFalse(review.matches(listOf(message.copy(bodyText = "replacement"))))
        for (changed in listOf(
            summary.copy(historyId = "16"), summary.copy(from = "Elsewhere"),
            summary.copy(subject = "Different"), summary.copy(to = emptyList()), summary.copy(threadId = "other"),
        )) assertFalse(review.matches(listOf(message.copy(summary = changed))))
        assertNull(InboxEmailReview.from(state.copy(isLoadingThread = true), summary))
        assertNull(InboxEmailReview.from(state.copy(threadMessages = emptyList()), summary))
    }

    @Test
    fun ordinaryForegroundContextContainsNoMailboxIdentityOrMessageFields() {
        for (screen in listOf(state, state.copy(composeDraft = ComposeDraft(subject = summary.subject)))) {
            val context = InboxContextBuilder.fromState(screen).toString()
            for (field in listOf("Confidential", "Sender", "private-row", "owner@example.org")) {
                assertFalse(context.contains(field))
            }
        }
    }
}

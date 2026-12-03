package ai.alphacompute.nativeapp.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesLogicTest {

    @Test
    fun sortsPinnedThenNewestTimestampAndComputesTotalUnread() {
        val threads = defaultMessageThreads().reversed()
        val sorted = MessagesOrganizer.sortThreads(threads)

        // Maya Lin is pinned and newest
        assertEquals("msg-maya", sorted.first().id)
        // Sam Patel is newest unpinned
        assertEquals("msg-sam", sorted[1].id)
        assertEquals(3, MessagesOrganizer.totalUnreadCount(sorted))
    }

    @Test
    fun openingThreadClearsUnreadAndSendingPromotesThreadToTopOfUnpinned() {
        val store = MessagesStore()
        store.openThread("msg-elena")
        assertEquals("msg-elena", store.uiState.value.activeThreadId)

        store.updateComposer("Confirmed, zero idle wakeups overnight.")
        store.sendMessage()

        val state = store.uiState.value
        assertEquals("", state.composerText)
        val elena = state.threads.first { it.id == "msg-elena" }
        assertEquals("Confirmed, zero idle wakeups overnight.", elena.latestBody)
        assertEquals(0, elena.unreadCount)

        // Sorted list puts pinned Maya first, then newly updated Elena ahead of Sam
        val sorted = MessagesOrganizer.sortThreads(state.threads)
        assertEquals("msg-maya", sorted[0].id)
        assertEquals("msg-elena", sorted[1].id)
    }

    @Test
    fun groupedNotificationSummaryRedactsVerificationOtpCodes() {
        val unreadOtp = MessageThread(
            id = "msg-otp-unread",
            senderName = "Bank Alert",
            phoneNumber = "33221",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_709_999L,
            timeLabel = "Now",
            unreadCount = 1,
            isVerificationOtp = true,
            messages = listOf(
                MessageBubble(
                    id = "otp-1",
                    fromMe = false,
                    body = "Your 2FA verification code is 847291.",
                    timeLabel = "Now",
                ),
            ),
        )
        val summary = MessagesOrganizer.buildGroupedNotificationSummary(
            defaultMessageThreads() + unreadOtp,
        )
        assertNotNull(summary)
        assertTrue(summary!!.startsWith("4 unread"))
        assertFalse("OTP digits must never leak into summary", summary.contains("847291"))
        assertTrue(summary.contains("verification code redacted"))
    }

    @Test
    fun searchFiltersBySenderAndBodyAndDigestDisappearsWhenAllRead() {
        val store = MessagesStore()
        val ramenMatches = MessagesOrganizer.filterThreads(store.uiState.value.threads, "ramen")
        assertEquals("msg-david", ramenMatches.single().id)

        // Mark all unread threads read
        store.openThread("msg-maya")
        store.openThread("msg-sam")
        assertNull(MessagesOrganizer.buildGroupedNotificationSummary(store.uiState.value.threads))
    }
}

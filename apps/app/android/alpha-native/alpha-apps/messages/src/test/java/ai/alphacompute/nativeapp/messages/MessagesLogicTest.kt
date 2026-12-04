package ai.alphacompute.nativeapp.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesLogicTest {

    private class FakeSmsSystemProvider(
        private val perms: SmsPermissionsSnapshot,
        private val systemThreads: List<MessageThread> = emptyList(),
    ) : SmsSystemProvider {
        val carrierSent = mutableListOf<Pair<String, String>>()

        override fun permissionsSnapshot(): SmsPermissionsSnapshot = perms

        override fun readSystemThreads(): List<MessageThread>? {
            return if (perms.readSms) systemThreads else null
        }

        override fun sendUserInitiatedSms(
            destinationAddress: String,
            body: String,
            userInitiatedTap: Boolean,
        ): SmsDispatchOutcome {
            val decision = SmsSendGate.evaluate(
                userInitiatedTap = userInitiatedTap,
                hasSendSmsPermission = perms.sendSms,
                destinationAddress = destinationAddress,
                body = body,
            )
            return when (decision) {
                SmsSendGateDecision.ALLOW_CARRIER_SEND -> {
                    carrierSent += destinationAddress to body
                    SmsDispatchOutcome.SENT_VIA_CARRIER
                }
                SmsSendGateDecision.BLOCKED_NO_PERMISSION -> SmsDispatchOutcome.SAVED_LOCAL_ONLY
                else -> SmsDispatchOutcome.BLOCKED_SAFETY_GATE
            }
        }
    }

    @Test
    fun sortsPinnedThenNewestTimestampAndComputesTotalUnread() {
        val threads = defaultMessageThreads().reversed()
        val sorted = MessagesOrganizer.sortThreads(threads)

        assertEquals("msg-maya", sorted.first().id)
        assertEquals("msg-sam", sorted[1].id)
        assertEquals(3, MessagesOrganizer.totalUnreadCount(sorted))
    }

    @Test
    fun telephonyCursorMapperGroupsThreadsResolvesNamesAndFlagsOtpFailClosed() {
        val nowMs = 1_764_750_000_000L
        val rows = listOf(
            RawSmsRow("1", "t10", "+14155550142", "Are you free at 4:30?", nowMs - 300_000L, SmsProviderMappers.MESSAGE_TYPE_INBOX, read = false),
            RawSmsRow("2", "t10", "+14155550142", "Yes, works great.", nowMs - 120_000L, SmsProviderMappers.MESSAGE_TYPE_SENT, read = true),
            RawSmsRow("3", "t20", "22000", "Your sign-in code is 739104.", nowMs - 60_000L, SmsProviderMappers.MESSAGE_TYPE_INBOX, read = false),
        )
        val threads = SmsProviderMappers.groupRowsIntoThreads(
            rows = rows,
            resolveContactName = { addr -> if (addr.endsWith("0142")) "Maya Lin" else null },
            nowEpochMs = nowMs,
        )

        assertEquals(2, threads.size)
        val otpThread = threads.first { it.phoneNumber == "22000" }
        assertTrue("Short-code OTP row must be classified sensitive fail-closed", otpThread.isVerificationOtp)
        assertEquals(1, otpThread.unreadCount)

        val mayaThread = threads.first { it.senderName == "Maya Lin" }
        assertEquals(2, mayaThread.messages.size)
        assertEquals(1, mayaThread.unreadCount)

        val summary = MessagesOrganizer.buildGroupedNotificationSummary(threads)
        assertNotNull(summary)
        assertFalse("OTP code must NEVER leak into summary", summary!!.contains("739104"))
        assertTrue(summary.contains("1 verification code redacted"))
    }

    @Test
    fun smsSendGateStrictlyBlocksNonUserInitiatedAutoSend() {
        assertEquals(
            SmsSendGateDecision.BLOCKED_NON_USER_INITIATED,
            SmsSendGate.evaluate(
                userInitiatedTap = false,
                hasSendSmsPermission = true,
                destinationAddress = "+14155550142",
                body = "Auto reply attempt",
            ),
        )
        assertEquals(
            SmsSendGateDecision.BLOCKED_NO_PERMISSION,
            SmsSendGate.evaluate(
                userInitiatedTap = true,
                hasSendSmsPermission = false,
                destinationAddress = "+14155550142",
                body = "Hello",
            ),
        )
        assertEquals(
            SmsSendGateDecision.ALLOW_CARRIER_SEND,
            SmsSendGate.evaluate(
                userInitiatedTap = true,
                hasSendSmsPermission = true,
                destinationAddress = "+14155550142",
                body = "Hello",
            ),
        )

        val provider = FakeSmsSystemProvider(
            perms = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
        )
        val store = MessagesStore(smsProvider = provider)
        store.openThread("msg-maya")

        // Programmatic non-user-initiated send MUST be blocked and never hit SmsManager
        val blocked = store.sendMessage(explicitBody = "Auto send", userInitiatedTap = false)
        assertEquals(SmsDispatchOutcome.BLOCKED_SAFETY_GATE, blocked)
        assertTrue(provider.carrierSent.isEmpty())

        // Intent pre-fill (userInitiatedSend = false) MUST only populate draft, never send
        store.startOrOpenChat("New Person", "4155559999", initialMessage = "Draft only", userInitiatedSend = false)
        assertEquals("Draft only", store.uiState.value.composerText)
        assertTrue(provider.carrierSent.isEmpty())

        // Explicit user Send tap dispatches through carrier SmsManager
        val sent = store.sendMessage(userInitiatedTap = true)
        assertEquals(SmsDispatchOutcome.SENT_VIA_CARRIER, sent)
        assertEquals(listOf("4155559999" to "Draft only"), provider.carrierSent)
    }

    @Test
    fun openingThreadClearsUnreadAndSendingPromotesThreadToTopOfUnpinned() {
        val store = MessagesStore()
        store.openThread("msg-elena")
        assertEquals("msg-elena", store.uiState.value.activeThreadId)

        store.updateComposer("Confirmed, zero idle wakeups overnight.")
        store.sendMessage(userInitiatedTap = true)

        val state = store.uiState.value
        assertEquals("", state.composerText)
        val elena = state.threads.first { it.id == "msg-elena" }
        assertEquals("Confirmed, zero idle wakeups overnight.", elena.latestBody)
        assertEquals(0, elena.unreadCount)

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
        assertTrue(summary.contains("1 verification code redacted"))
    }

    @Test
    fun searchFiltersBySenderAndBodyAndDigestDisappearsWhenAllRead() {
        val store = MessagesStore()
        val ramenMatches = MessagesOrganizer.filterThreads(store.uiState.value.threads, "ramen")
        assertEquals("msg-david", ramenMatches.single().id)

        store.openThread("msg-maya")
        store.openThread("msg-sam")
        assertNull(MessagesOrganizer.buildGroupedNotificationSummary(store.uiState.value.threads))
    }
}

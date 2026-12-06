package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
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

    private fun fixtureThreads(): List<MessageThread> = listOf(
        MessageThread(
            id = "msg-maya",
            senderName = "Maya Lin",
            phoneNumber = "(415) 555-0142",
            transport = MessageTransportKind.RCS,
            lastUpdatedEpochSec = 1_764_708_840L,
            timeLabel = "2:14 PM",
            unreadCount = 2,
            isPinned = true,
            notificationDigestHint = "confirmed 4:30 PM sync",
            messages = listOf(
                MessageBubble("m-1", false, "4:30 works for me.", "2:14 PM"),
            ),
        ),
        MessageThread(
            id = "msg-sam",
            senderName = "Sam Patel",
            phoneNumber = "(415) 555-0188",
            transport = MessageTransportKind.RCS,
            lastUpdatedEpochSec = 1_764_707_100L,
            timeLabel = "1:45 PM",
            unreadCount = 1,
            notificationDigestHint = "shared gate access",
            messages = listOf(
                MessageBubble("s-1", false, "Lobby door is unlocked until 6.", "1:45 PM"),
            ),
        ),
        MessageThread(
            id = "msg-elena",
            senderName = "Elena Rostova",
            phoneNumber = "(650) 555-0131",
            transport = MessageTransportKind.RCS,
            lastUpdatedEpochSec = 1_764_701_200L,
            timeLabel = "12:06 PM",
            unreadCount = 0,
            messages = listOf(
                MessageBubble("e-1", false, "Battery stayed under 1.2%/hr idle.", "12:06 PM"),
            ),
        ),
        MessageThread(
            id = "msg-david",
            senderName = "David Chen",
            phoneNumber = "(415) 555-0167",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_640_000L,
            timeLabel = "Yesterday",
            unreadCount = 0,
            messages = listOf(
                MessageBubble("d-1", false, "Are we still doing ramen on Saturday?", "Yesterday"),
            ),
        ),
    )

    @Test
    fun startsEmptyWithoutFakeThreadsOnFreshDevice() {
        val ungranted = MessagesStore()
        ungranted.refreshFromSystemTelephony()
        assertTrue(ungranted.uiState.value.threads.isEmpty())
        assertEquals(MessagesDataSource.PERMISSION_REQUIRED, ungranted.uiState.value.dataSource)

        val grantedEmpty = MessagesStore(
            smsProvider = FakeSmsSystemProvider(
                perms = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
                systemThreads = emptyList(),
            ),
        )
        grantedEmpty.refreshFromSystemTelephony()
        assertTrue(grantedEmpty.uiState.value.threads.isEmpty())
        assertEquals(MessagesDataSource.SYSTEM_TELEPHONY, grantedEmpty.uiState.value.dataSource)
    }

    @Test
    fun sortsPinnedThenNewestTimestampAndComputesTotalUnread() {
        val threads = fixtureThreads().reversed()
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
        val store = MessagesStore(smsProvider = provider, initialThreads = fixtureThreads())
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
        val store = MessagesStore(initialThreads = fixtureThreads())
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
            fixtureThreads() + unreadOtp,
        )
        assertNotNull(summary)
        assertTrue(summary!!.startsWith("4 unread"))
        assertFalse("OTP digits must never leak into summary", summary.contains("847291"))
        assertTrue(summary.contains("1 verification code redacted"))
    }

    @Test
    fun searchFiltersBySenderAndBodyAndDigestDisappearsWhenAllRead() {
        val store = MessagesStore(initialThreads = fixtureThreads())
        val ramenMatches = MessagesOrganizer.filterThreads(store.uiState.value.threads, "ramen")
        assertEquals("msg-david", ramenMatches.single().id)

        store.openThread("msg-maya")
        store.openThread("msg-sam")
        assertNull(MessagesOrganizer.buildGroupedNotificationSummary(store.uiState.value.threads))
    }

    @Test
    fun contextBuilderRedactsOtpThreadsAndAgentOpenNeverAutoSends() {
        val otpThread = MessageThread(
            id = "msg-otp",
            senderName = "Bank Alert",
            phoneNumber = "33221",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_709_999L,
            timeLabel = "Now",
            unreadCount = 1,
            isVerificationOtp = true,
            messages = listOf(
                MessageBubble("otp-1", false, "Your 2FA verification code is 847291.", "Now"),
            ),
        )
        val unsavedThread = MessageThread(
            id = "msg-unsaved",
            senderName = "+1 (415) 555-7788",
            phoneNumber = "+14155557788",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_709_998L,
            timeLabel = "Now",
            unreadCount = 0,
            messages = listOf(
                MessageBubble("u-1", false, "See you outside", "Now"),
            ),
        )
        val store = MessagesStore(initialThreads = fixtureThreads() + otpThread + unsavedThread)
        store.openThread("msg-otp")
        val otpSnapshot = MessagesContextBuilder.fromState(store.uiState.value)
        val otpWire = otpSnapshot.toBoundedSnapshotJson()
        assertEquals("messages", otpSnapshot.view)
        assertEquals("/messages/thread/redacted", otpSnapshot.route)
        assertTrue(otpSnapshot.sensitive)
        assertNull(otpSnapshot.focusedEntityId)
        assertEquals("Verification thread (redacted)", otpSnapshot.summary)
        assertFalse(otpWire.contains("847291"))

        store.openThread("msg-unsaved")
        val unsavedSnapshot = MessagesContextBuilder.fromState(store.uiState.value)
        val unsavedWire = unsavedSnapshot.toBoundedSnapshotJson()
        assertEquals("Conversation", unsavedSnapshot.summary)
        assertFalse(unsavedWire.contains("7788"))

        store.openThread("msg-maya")
        val clearSnapshot = MessagesContextBuilder.fromState(store.uiState.value)
        val clearWire = clearSnapshot.toBoundedSnapshotJson()
        assertFalse(clearSnapshot.sensitive)
        assertEquals("msg-maya", clearSnapshot.focusedEntityId)
        assertFalse(clearWire.contains(store.uiState.value.activeThread!!.latestBody))

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val composeOpen = VerifiedAgentOpen(
            uri = "alpha://messages/compose?to=4155550199&name=Alex&body=On+my+way",
            claimId = "m-1",
            ticket = 1,
            nonce = "nm-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(MessagesAgentOpenHandler.apply(store, composeOpen))
        assertEquals("On my way", store.uiState.value.composerText)
        assertTrue(store.uiState.value.activeThread!!.messages.isEmpty())
        assertEquals(true to null, replies.last())
    }
}

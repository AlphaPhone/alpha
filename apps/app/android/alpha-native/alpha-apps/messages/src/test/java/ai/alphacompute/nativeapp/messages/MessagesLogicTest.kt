package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun namedControlsWorkOnTheListAndLocalDraftWithoutSending() = runTest {
        val provider = FakeSmsSystemProvider(SmsPermissionsSnapshot(sendSms = true))
        val store = MessagesStore(smsProvider = provider)
        val originalThreads = store.uiState.value.threads
        val assistant = Any()
        val mounts = MessagesScreenMounts()
        val actions = ScreenActions<Any, MessagesScreenFrame> { store.messagesScreenSurface(it, mounts) }
        fun frame() = mounts.frame(store.uiState.value)
        fun offer() = actions.offer(assistant, frame())
        suspend fun perform(id: String, input: ScreenInput) = requireNotNull(actions.perform(assistant, frame(), id, input))
        fun ScreenActions.Offer.id(label: String) = targets.single { it.label == label }.id

        val list = requireNotNull(offer())
        assertEquals("messages-list", list.layer)
        assertEquals(setOf("Search messages" to "field", "Start chat" to "button"), list.targets.map { it.label to it.role }.toSet())
        assertTrue(perform(list.id("Search messages"), ScreenInput.Fill("Maya")))
        assertEquals("Maya", store.uiState.value.searchQuery)
        assertFalse(perform(list.id("Start chat"), ScreenInput.Press))

        val filtered = requireNotNull(offer())
        assertTrue(perform(filtered.id("Start chat"), ScreenInput.Press))
        val draft = requireNotNull(offer())
        assertEquals("messages-new-conversation", draft.layer)
        assertEquals(
            setOf("Recipient" to "field", "Phone number" to "field", "Cancel" to "button"),
            draft.targets.map { it.label to it.role }.toSet(),
        )
        assertTrue(perform(draft.id("Recipient"), ScreenInput.Fill("QA Contact")))
        assertFalse(perform(draft.id("Cancel"), ScreenInput.Press))
        assertTrue(perform(requireNotNull(offer()).id("Phone number"), ScreenInput.Fill("2025550100")))
        assertEquals(NewChatDraft(recipient = "QA Contact", phoneNumber = "2025550100"), store.uiState.value.newChatDraft)

        val beforeOwnerTyped = requireNotNull(offer())
        store.updateNewChatDraft(NewChatField.MESSAGE, "Local private draft")
        assertFalse(perform(beforeOwnerTyped.id("Cancel"), ScreenInput.Press))
        assertTrue(perform(requireNotNull(offer()).id("Cancel"), ScreenInput.Press))
        assertNull(store.uiState.value.newChatDraft)
        assertFalse(perform(draft.id("Recipient"), ScreenInput.Fill("replay")))
        assertEquals(originalThreads, store.uiState.value.threads)
        assertTrue(provider.carrierSent.isEmpty())

        val rcs = originalThreads.first { it.transport == MessageTransportKind.RCS && !it.isVerificationOtp }
        store.openThread(rcs.id)
        val thread = requireNotNull(offer())
        assertEquals("messages-thread", thread.layer)
        assertEquals(listOf("Back" to "button", "RCS message" to "field"), thread.targets.map { it.label to it.role })
        store.updateComposer("An unsent owner draft")
        assertFalse(perform(thread.id("Back"), ScreenInput.Press))
        assertFalse(perform(thread.id("RCS message"), ScreenInput.Fill("Old request")))
        val current = requireNotNull(offer())
        assertFalse(perform(current.id("RCS message"), ScreenInput.Press))
        val written = "  An exact replacement 🚀 "
        assertTrue(perform(current.id("RCS message"), ScreenInput.Fill(written)))
        assertEquals(rcs.id to written, store.uiState.value.activeThreadId to store.uiState.value.composerText)
        assertFalse(perform(current.id("RCS message"), ScreenInput.Fill("Replay")))

        mounts.composer(rcs.id, true)
        val beforeAttachment = requireNotNull(offer())
        val opening = async { perform(beforeAttachment.id("Attach"), ScreenInput.Press) }
        val shown = requireNotNull(store.uiState.first { it.attachmentVisit != null }.attachmentVisit)
        assertFalse(opening.isCompleted)
        assertFalse(perform(beforeAttachment.id("RCS message"), ScreenInput.Fill("Behind attachment")))
        assertNull(offer())
        mounts.attachment(shown, true)
        assertTrue(opening.await())
        val sheet = requireNotNull(offer())
        assertEquals("messages-attachments", sheet.layer)
        assertEquals(listOf("Close attachments"), sheet.targets.map { it.label })
        val closing = async { perform(sheet.id("Close attachments"), ScreenInput.Press) }
        store.uiState.first { it.attachmentVisit == null }
        assertNull(offer())
        assertFalse(closing.isCompleted)
        mounts.attachment(shown, false)
        assertTrue(closing.await())
        assertFalse(perform(beforeAttachment.id("RCS message"), ScreenInput.Fill("Closed attachment")))
        assertFalse(perform(sheet.id("Close attachments"), ScreenInput.Press))
        store.setAttachSheetOpen(true)
        val reopened = requireNotNull(store.uiState.value.attachmentVisit)
        mounts.attachment(reopened, true)
        assertFalse(perform(sheet.id("Close attachments"), ScreenInput.Press))
        store.setAttachSheetOpen(false)
        mounts.attachment(reopened, false)
        store.setNewChatDialogOpen(true)
        assertNull(offer())
        store.setNewChatDialogOpen(false)
        assertEquals(written, store.uiState.value.composerText)
        assertTrue(perform(requireNotNull(offer()).id("Back"), ScreenInput.Press))
        assertNull(store.uiState.value.activeThread)

        val sms = originalThreads.first { it.transport == MessageTransportKind.SMS && !it.isVerificationOtp }
        store.openThread(sms.id)
        val text = requireNotNull(offer())
        assertEquals(listOf("Back" to "button", "Text message" to "field"), text.targets.map { it.label to it.role })
        assertTrue(perform(text.id("Text message"), ScreenInput.Fill("A local SMS draft")))
        assertEquals(sms.id to "A local SMS draft", store.uiState.value.activeThreadId to store.uiState.value.composerText)
        assertEquals(originalThreads.map { it.messages }, store.uiState.value.threads.map { it.messages })
        assertTrue(provider.carrierSent.isEmpty())

        store.openThread(originalThreads.first { it.isVerificationOtp }.id)
        assertNull(offer())
        assertFalse(perform(text.id("Text message"), ScreenInput.Fill("No verification draft")))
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

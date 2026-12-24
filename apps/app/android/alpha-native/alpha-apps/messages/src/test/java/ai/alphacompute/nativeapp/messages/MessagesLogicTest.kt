package ai.alphacompute.nativeapp.messages

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.ui.ContactPhotoQuery
import ai.alphacompute.nativeapp.common.ui.ContactPhotoResolver
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesLogicTest {
    // spec/app/messages/index.md, "A tap toggles message actions and a stationary hold opens them"
    @Test fun onlyTheTappedWebLinkLeavesMessages() {
        val first = "https://example.org/A_(B)"
        val second = "HTTP://example.org/path?q=1&y=2"
        val body = "See ($first), or $second! No https://user:pass@example.org https://bad:70000/ file:///private"
        val opened = mutableListOf<String>()
        val shown = messageLinks(body) { opened.add(it) }
        assertEquals(body, shown.text)
        val links = shown.getLinkAnnotations(0, shown.length)
        assertEquals(listOf(first, second), links.map { body.substring(it.start, it.end) })
        assertTrue(opened.isEmpty())
        val link = links.last().item as androidx.compose.ui.text.LinkAnnotation.Clickable
        requireNotNull(link.linkInteractionListener).onClick(link)
        assertEquals(listOf(second), opened)
        for (invalid in listOf("https://", "http://@example.org", "https://evil.org\\@other.org", "https://example.org/\u202efile")) {
            assertTrue(messageLinks(invalid) { error("wrong URL") }.getLinkAnnotations(0, invalid.length).isEmpty())
        }
    }


    private class FakeSmsSystemProvider(
        var perms: SmsPermissionsSnapshot,
        var systemThreads: List<MessageThread> = emptyList(),
        private val contactNames: Map<String, String> = emptyMap(),
        var forceCarrierError: Boolean = false,
    ) : SmsSystemProvider {
        val carrierSent = mutableListOf<Pair<String, String>>()
        val markedReadThreads = mutableListOf<String>()
        var page: ((Int, String?) -> MessagePage?)? = null

        override fun permissionsSnapshot(): SmsPermissionsSnapshot = perms

        override fun readPage(limit: Int, activeThreadId: String?, target: MessageNotice?): MessagePage? {
            if (!perms.readSms) return null
            val read = page ?: return MessagePage(systemThreads)
            return read(limit, activeThreadId)
        }

        override fun resolveContactName(address: String): String? {
            val digits = address.filter(Char::isDigit)
            return contactNames.entries.firstOrNull { (k, _) ->
                val kd = k.filter(Char::isDigit)
                kd.isNotEmpty() && digits.endsWith(kd)
            }?.value
        }

        override fun markShownRead(threadId: String, notice: MessageNotice): Boolean {
            markedReadThreads += threadId
            return true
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
                    if (forceCarrierError) {
                        SmsDispatchOutcome.FAILED_CARRIER_ERROR
                    } else {
                        carrierSent += destinationAddress to body
                        SmsDispatchOutcome.SENT_VIA_CARRIER
                    }
                }
                SmsSendGateDecision.BLOCKED_NO_PERMISSION -> SmsDispatchOutcome.BLOCKED_NO_PERMISSION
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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun namedControlsWorkOnTheListAndLocalDraftWithoutSending() = runTest {
        val otpThread = MessageThread(
            id = "msg-otp",
            senderName = "Bank Alert",
            phoneNumber = "88421",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_709_000L,
            timeLabel = "2:16 PM",
            unreadCount = 1,
            isVerificationOtp = true,
            messages = listOf(
                MessageBubble("otp-1", false, "Your verification code is 482910.", "2:16 PM"),
            ),
        )
        val readFixture = MessageThread(
            id = "sys-thread-601", senderName = "Harbor Read Fixture", phoneNumber = "2025550109",
            transport = MessageTransportKind.SMS, lastUpdatedEpochSec = 1_764_710_001L, timeLabel = "3:10 PM",
            unreadCount = 0, messages = listOf(MessageBubble("read-fixture", false, "The parcel arrived.", "3:10 PM")),
        )
        val unreadFixture = readFixture.copy(
            id = "sys-thread-602", senderName = "Harbor Unread Fixture", phoneNumber = "2025550110",
            lastUpdatedEpochSec = readFixture.lastUpdatedEpochSec + 1, unreadCount = 1,
        )
        val otpFixture = otpThread.copy(id = "sys-thread-603", senderName = "Harbor Verification Fixture", unreadCount = 0)
        val newer = List(59) { n ->
            unreadFixture.copy(id = "sys-thread-${700 + n}", senderName = "Harbor $n", lastUpdatedEpochSec = unreadFixture.lastUpdatedEpochSec + n + 1)
        }
        val provider = FakeSmsSystemProvider(
            perms = SmsPermissionsSnapshot(readSms = true, sendSms = true),
            systemThreads = fixtureThreads() + listOf(otpThread, unreadFixture, readFixture, otpFixture) + newer,
        )
        var clearedNotifications = 0
        val notifications = object : MessagesNotificationController by NoOpMessagesNotificationController {
            override fun cancelShown(notice: MessageNotice) { clearedNotifications++ }
        }
        val store = MessagesStore(smsProvider = provider, notificationController = notifications)
        store.refreshFromSystemTelephony()
        val originalThreads = store.uiState.value.threads
        val assistant = Any()
        var rowBottom = 800f
        val mounts = MessagesScreenMounts { rowBottom }
        val actions = ScreenActions<Any, MessagesScreenFrame> { store.messagesScreenSurface(it, mounts) }
        fun frame() = mounts.frame(store.uiState.value)
        fun offer() = actions.offer(assistant, frame())
        suspend fun perform(id: String, input: ScreenInput) = requireNotNull(actions.perform(assistant, frame(), id, input))
        fun ScreenActions.Offer.id(label: String) = targets.single { it.label == label }.id
        var startDrawn = true
        val listMount = MountedMessageList(MountedMessageControl { true }, MountedMessageControl { startDrawn })
        fun drawList() { mounts.list(DrawnMessageList(listMount, store.uiState.value.searchQuery)) }
        fun currentDraft() = requireNotNull(store.uiState.value.newChatDraft)

        drawList()
        var searchDrawing: SearchPillDrawing? = null
        val pill = MountedSearchPill { searchDrawing }
        mounts.foregroundChanged(true)
        mounts.searchPills.placed(pill, true)
        assertTrue(requireNotNull(offer()).targets.none { it.label == "Search messages" })
        searchDrawing = SearchPillDrawing("", emptyHintVisible = true)
        val list = requireNotNull(offer())
        assertEquals("messages-list", list.layer)
        assertEquals(setOf("Search messages" to "field", "Start chat" to "button"), list.targets.map { it.label to it.role }.toSet())
        val search = async(start = CoroutineStart.UNDISPATCHED) {
            perform(list.id("Search messages"), ScreenInput.Fill("Maya"))
        }
        assertEquals("Maya", store.uiState.value.searchQuery)
        assertFalse(search.isCompleted)
        searchDrawing = SearchPillDrawing("M", clearVisible = true)
        frame()
        runCurrent()
        assertFalse(search.isCompleted)
        searchDrawing = SearchPillDrawing("Maya", clearVisible = true)
        frame()
        assertTrue(search.await())
        assertFalse(perform(list.id("Start chat"), ScreenInput.Press))
        assertTrue(perform(requireNotNull(offer()).id("Search messages"), ScreenInput.Fill("Maya")))

        val beforeReplace = requireNotNull(offer()).id(CLEAR_SEARCH_LABEL)
        store.updateSearch("New owner filter")
        assertFalse(perform(beforeReplace, ScreenInput.Press))
        assertEquals("New owner filter", store.uiState.value.searchQuery)
        searchDrawing = SearchPillDrawing("New owner filter", clearVisible = true)
        val beforeRemount = requireNotNull(offer()).id(CLEAR_SEARCH_LABEL)
        val remounted = MountedSearchPill { searchDrawing }
        mounts.searchPills.placed(remounted, true)
        mounts.searchPills.placed(pill, false)
        assertFalse(perform(beforeRemount, ScreenInput.Press))
        val clearing = async(start = CoroutineStart.UNDISPATCHED) {
            perform(requireNotNull(offer()).id(CLEAR_SEARCH_LABEL), ScreenInput.Press)
        }
        assertEquals("", store.uiState.value.searchQuery)
        assertFalse(clearing.isCompleted)
        searchDrawing = SearchPillDrawing("", emptyHintVisible = true)
        drawList()
        frame()
        assertTrue(clearing.await())
        assertTrue(requireNotNull(offer()).targets.none { it.label == CLEAR_SEARCH_LABEL })

        store.updateSearch("Maya")
        searchDrawing = SearchPillDrawing("Maya", clearVisible = true)
        drawList()
        val clippedOpener = requireNotNull(offer()).id("Start chat")
        startDrawn = false
        assertFalse(perform(clippedOpener, ScreenInput.Press))
        drawList()
        assertTrue(requireNotNull(offer()).targets.none { it.label == "Start chat" })
        startDrawn = true
        drawList()
        val entering = async(start = CoroutineStart.UNDISPATCHED) {
            perform(requireNotNull(offer()).id("Start chat"), ScreenInput.Press)
        }
        val opened = currentDraft()
        assertFalse(entering.isCompleted)
        assertNull(offer())
        var titleDrawn = false
        var cancelDrawn = true
        var visibleFields = setOf(NewChatField.RECIPIENT)
        var ready = true
        val fields = NewChatField.entries.associateWith { field -> MountedMessageControl { ready && field in visibleFields } }
        val cancel = MountedMessageControl { ready && cancelDrawn }
        val dialog = MountedNewChat(opened.visit, MountedMessageControl { titleDrawn })
        fun drawChat(mount: MountedNewChat = dialog) {
            mounts.newChat(DrawnNewChat(mount, currentDraft(), fields, cancel))
        }
        drawChat()
        assertFalse(entering.isCompleted)
        titleDrawn = true
        drawChat()
        assertTrue(entering.await())
        val beforeDiscard = requireNotNull(offer())
        ready = false
        assertFalse(perform(beforeDiscard.id("Cancel"), ScreenInput.Press))
        assertFalse(perform(beforeDiscard.id("Recipient"), ScreenInput.Fill("Stale")))
        assertTrue(currentDraft() === opened)
        drawChat()
        ready = true
        drawChat()
        val draft = requireNotNull(offer())
        assertEquals("messages-new-conversation", draft.layer)
        assertEquals(
            setOf("Recipient" to "field", "Cancel" to "button"),
            draft.targets.map { it.label to it.role }.toSet(),
        )
        val recipient = async(start = CoroutineStart.UNDISPATCHED) {
            perform(draft.id("Recipient"), ScreenInput.Fill("QA Contact"))
        }
        assertEquals("QA Contact", currentDraft().recipient)
        assertFalse(recipient.isCompleted)
        assertNull(offer())
        visibleFields = setOf(NewChatField.PHONE_NUMBER)
        drawChat()
        assertFalse(recipient.isCompleted)
        visibleFields = setOf(NewChatField.RECIPIENT, NewChatField.PHONE_NUMBER)
        drawChat()
        assertTrue(recipient.await())
        assertFalse(perform(draft.id("Cancel"), ScreenInput.Press))
        val phone = async(start = CoroutineStart.UNDISPATCHED) {
            perform(requireNotNull(offer()).id("Phone number"), ScreenInput.Fill("2025550100"))
        }
        assertEquals("2025550100", currentDraft().phoneNumber)
        assertFalse(phone.isCompleted)
        drawChat()
        assertTrue(phone.await())
        val beforeOwnerTyped = requireNotNull(offer())
        store.updateNewChatDraft(NewChatField.MESSAGE, "Local private draft")
        val ownerDraft = currentDraft()
        assertEquals(Triple("QA Contact", "2025550100", "Local private draft"), Triple(ownerDraft.recipient, ownerDraft.phoneNumber, ownerDraft.message))
        assertFalse(perform(beforeOwnerTyped.id("Cancel"), ScreenInput.Press))
        visibleFields = NewChatField.entries.toSet()
        drawChat()
        val beforeRevert = requireNotNull(offer())
        store.updateNewChatDraft(NewChatField.MESSAGE, "An edit reverted before redraw")
        store.updateNewChatDraft(NewChatField.MESSAGE, ownerDraft.message)
        assertNull(offer())
        assertFalse(perform(beforeRevert.id("Message (optional)"), ScreenInput.Fill("Stale revision")))
        drawChat()
        val withMessage = requireNotNull(offer())
        assertEquals(
            setOf("Recipient" to "field", "Phone number" to "field", "Message (optional)" to "field", "Cancel" to "button"),
            withMessage.targets.map { it.label to it.role }.toSet(),
        )
        val message = "Bring a jacket.\nSee you soon."
        val messageId = withMessage.id("Message (optional)")
        assertFalse(perform(messageId, ScreenInput.Fill("Invalid\rcontrol character")))
        val filling = async(start = CoroutineStart.UNDISPATCHED) { perform(messageId, ScreenInput.Fill(message)) }
        val filled = currentDraft()
        assertEquals(Triple(ownerDraft.recipient, ownerDraft.phoneNumber, message), Triple(filled.recipient, filled.phoneNumber, filled.message))
        assertFalse(filling.isCompleted)
        assertNull(offer())
        drawChat()
        assertTrue(filling.await())

        val clippedCancel = requireNotNull(offer()).id("Cancel")
        cancelDrawn = false
        assertFalse(perform(clippedCancel, ScreenInput.Press))
        assertEquals(message, currentDraft().message)
        cancelDrawn = true
        drawChat()
        val beforeClose = requireNotNull(offer())
        val cancelling = async(start = CoroutineStart.UNDISPATCHED) {
            perform(beforeClose.id("Cancel"), ScreenInput.Press)
        }
        assertNull(store.uiState.value.newChatDraft)
        assertNull(offer())
        assertFalse(cancelling.isCompleted)
        mounts.retireNewChat(dialog)
        assertTrue(cancelling.await())
        assertEquals("Maya", store.uiState.value.searchQuery)
        assertFalse(perform(draft.id("Recipient"), ScreenInput.Fill("replay")))
        val reentering = async(start = CoroutineStart.UNDISPATCHED) {
            perform(requireNotNull(offer()).id("Start chat"), ScreenInput.Press)
        }
        val reopenedChat = MountedNewChat(currentDraft().visit, MountedMessageControl { true })
        drawChat(reopenedChat)
        assertTrue(reentering.await())
        val reopenedDialog = requireNotNull(offer())
        assertFalse(perform(beforeClose.id("Message (optional)"), ScreenInput.Fill("Wrong visit")))
        val recancelling = async(start = CoroutineStart.UNDISPATCHED) {
            perform(reopenedDialog.id("Cancel"), ScreenInput.Press)
        }
        assertFalse(recancelling.isCompleted)
        mounts.retireNewChat(reopenedChat)
        assertTrue(recancelling.await())

        store.updateSearch("Harbor")
        searchDrawing = SearchPillDrawing("Harbor", clearVisible = true)
        drawList()
        var rowDrawn = true
        mounts.row(MountedMessageRow(listMount, unreadFixture, 60) { true }, true)
        val readRow = MountedMessageRow(listMount, readFixture, 61) { rowDrawn && 800f <= it }
        mounts.row(readRow, true)
        mounts.row(MountedMessageRow(listMount, otpFixture, 62) { true }, true)
        fun ScreenActions.Offer.conversationRows() = targets.filter { it.label.startsWith("Open conversation in position ") }
        val listRows = requireNotNull(offer())
        assertEquals(listOf("Open conversation in position 61"), listRows.conversationRows().map { it.label })
        val clippedConversation = listRows.conversationRows().single()
        rowDrawn = false
        assertFalse(perform(clippedConversation.id, ScreenInput.Press))
        assertTrue(requireNotNull(offer()).conversationRows().isEmpty())
        rowDrawn = true
        val covered = requireNotNull(offer()).conversationRows().single()
        rowBottom = 799f
        assertFalse(perform(covered.id, ScreenInput.Press))
        assertTrue(requireNotNull(offer()).conversationRows().isEmpty())
        rowBottom = 800f
        val removedGrant = requireNotNull(offer()).conversationRows().single()
        val grants = provider.perms
        provider.perms = grants.copy(readSms = false)
        assertFalse(perform(removedGrant.id, ScreenInput.Press))
        assertTrue(requireNotNull(offer()).conversationRows().isEmpty())
        provider.perms = grants
        assertTrue(actions.invalidate() === assistant)
        assertNull(actions.invalidate())
        val oldPosition = requireNotNull(offer()).conversationRows().single().id
        store.updateSearch("Harbor Read Fixture")
        searchDrawing = SearchPillDrawing("Harbor Read Fixture", clearVisible = true)
        drawList()
        assertFalse(perform(oldPosition, ScreenInput.Press))
        assertTrue(requireNotNull(offer()).conversationRows().isEmpty())
        store.updateSearch("Harbor")
        searchDrawing = SearchPillDrawing("Harbor", clearVisible = true)
        drawList()
        val includingRead = requireNotNull(offer())
        val openingThread = async(start = CoroutineStart.UNDISPATCHED) {
            perform(includingRead.id("Open conversation in position 61"), ScreenInput.Press)
        }
        val visit = requireNotNull(store.uiState.value.readConversationVisit)
        assertEquals(readFixture.id, store.uiState.value.activeThreadId)
        assertFalse(openingThread.isCompleted)
        assertNull(offer())
        val privateContext = MessagesContextBuilder.fromState(store.uiState.value)
        assertEquals("/messages/thread", privateContext.route)
        assertEquals("Conversation", privateContext.summary)
        assertNull(privateContext.focusedEntityId)
        assertTrue(privateContext.metadata.isEmpty())
        val messageContext = privateContext.toBoundedSnapshotJson()
        assertTrue(listOf(readFixture.id, readFixture.senderName, readFixture.phoneNumber, readFixture.latestBody, "Harbor").none {
            it in messageContext
        })
        var threadBodyDrawn = false
        val readThread = MountedReadThread(visit, MountedMessageControl { true }, MountedMessageControl { threadBodyDrawn })
        mounts.readThread(DrawnReadThread(readThread))
        mounts.retireList(listMount)
        runCurrent()
        assertFalse(openingThread.isCompleted)
        threadBodyDrawn = true
        mounts.readThread(DrawnReadThread(readThread))
        assertTrue(openingThread.await())
        val openRead = requireNotNull(offer())
        assertEquals("messages-thread", openRead.layer)
        assertEquals(listOf("Back"), openRead.targets.map { it.label })
        assertFalse(perform(includingRead.id("Open conversation in position 61"), ScreenInput.Press))
        val field = MountedMessageReply(readFixture.id, readFixture.transport, visit) { "" }
        mounts.reply(DrawnMessageReply(field))
        val replyId = requireNotNull(offer()).targets.single { it.role == "field" }.id
        provider.perms = grants.copy(readSms = false)
        assertFalse(perform(replyId, ScreenInput.Fill("stale")))
        provider.perms = grants
        provider.systemThreads = originalThreads.map { if (it == readFixture) it.copy(unreadCount = 1) else it }
        store.refreshFromSystemTelephony()
        assertEquals(listOf("Back"), requireNotNull(offer()).targets.map { it.label })
        assertTrue(store.uiState.value.composerText.isEmpty())
        assertEquals(0, clearedNotifications)
        mounts.retireReply(field)
        provider.systemThreads = originalThreads
        store.refreshFromSystemTelephony()
        val restoredThread = requireNotNull(offer())
        val returning = async(start = CoroutineStart.UNDISPATCHED) {
            perform(restoredThread.id("Back"), ScreenInput.Press)
        }
        assertNull(store.uiState.value.activeThreadId)
        assertFalse(returning.isCompleted)
        mounts.retireReadThread(readThread)
        runCurrent()
        assertFalse(returning.isCompleted)
        val restoredList = MountedMessageList(MountedMessageControl { true }, MountedMessageControl { true })
        mounts.list(DrawnMessageList(restoredList, "Harbor"))
        assertTrue(returning.await())
        assertEquals("Harbor", store.uiState.value.searchQuery)
        assertNull(store.uiState.value.readConversationVisit)
        assertEquals(originalThreads, store.uiState.value.threads)
        assertTrue(provider.markedReadThreads.isEmpty())
        assertTrue(provider.carrierSent.isEmpty())

        val rcs = originalThreads.first { it.transport == MessageTransportKind.RCS && !it.isVerificationOtp }
        store.openThread(rcs.id)
        val rcsReply = ReplyDrawing(rcs, mounts)
        rcsReply.show("")
        val thread = requireNotNull(offer())
        assertEquals("messages-thread", thread.layer)
        assertEquals(listOf("Back" to "button", "RCS message" to "field"), thread.targets.map { it.label to it.role })
        store.updateComposer("An unsent owner draft")
        assertFalse(perform(thread.id("Back"), ScreenInput.Press))
        assertFalse(perform(thread.id("RCS message"), ScreenInput.Fill("Old request")))
        assertEquals(listOf("Back"), requireNotNull(offer()).targets.map { it.label })
        rcsReply.show("An unsent owner draft")
        val current = requireNotNull(offer())
        assertFalse(perform(current.id("RCS message"), ScreenInput.Press))
        val markedBeforeRcsFill = provider.markedReadThreads.toList()
        val written = "  An exact replacement 🚀\nSecond line "
        val writingRcs = async(start = CoroutineStart.UNDISPATCHED) {
            perform(current.id("RCS message"), ScreenInput.Fill(written))
        }
        runCurrent()
        assertFalse(writingRcs.isCompleted)
        assertEquals(rcs.id to written, store.uiState.value.activeThreadId to store.uiState.value.composerText)
        rcsReply.show(written.trim())
        runCurrent()
        assertFalse(writingRcs.isCompleted)
        rcsReply.show(written)
        assertTrue(writingRcs.await())
        assertEquals(markedBeforeRcsFill, provider.markedReadThreads)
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
        rcsReply.retire()

        val sms = originalThreads.first { it.transport == MessageTransportKind.SMS && !it.isVerificationOtp }
        store.openThread(sms.id)
        val smsReply = ReplyDrawing(sms, mounts)
        smsReply.show("")
        val text = requireNotNull(offer())
        assertEquals(listOf("Back" to "button", "Text message" to "field"), text.targets.map { it.label to it.role })
        val markedBeforeSmsFill = provider.markedReadThreads.toList()
        smsReply.show(null)
        assertFalse(perform(text.id("Text message"), ScreenInput.Fill("Clipped field")))
        assertEquals("", store.uiState.value.composerText)
        smsReply.show("")
        val stale = requireNotNull(offer())
        val smsDraft = "A local SMS draft"
        val interrupted = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), stale.id("Text message"), ScreenInput.Fill(smsDraft))
        }
        assertEquals(smsDraft, store.uiState.value.composerText)
        store.updateComposer("Owner changed the reply")
        store.updateComposer(smsDraft)
        smsReply.show(smsDraft)
        assertNull(interrupted.await())
        val fresh = requireNotNull(offer())
        val finalText = "A drawn SMS reply"
        val writingSms = async(start = CoroutineStart.UNDISPATCHED) {
            perform(fresh.id("Text message"), ScreenInput.Fill(finalText))
        }
        assertFalse(writingSms.isCompleted)
        smsReply.show(finalText)
        assertTrue(writingSms.await())
        assertEquals(sms.id to finalText, store.uiState.value.activeThreadId to store.uiState.value.composerText)
        assertEquals(markedBeforeSmsFill, provider.markedReadThreads)
        assertEquals(originalThreads.map { it.messages }, store.uiState.value.threads.map { it.messages })
        assertTrue(provider.carrierSent.isEmpty())

        store.openThread(originalThreads.first { it.isVerificationOtp }.id)
        assertNull(offer())
        assertFalse(perform(text.id("Text message"), ScreenInput.Fill("No verification draft")))
    }

    private class ReplyDrawing(thread: MessageThread, private val mounts: MessagesScreenMounts) {
        private var text: String? = null
        private val field = MountedMessageReply(thread.id, thread.transport, null) { text }

        fun show(value: String?) {
            text = value
            mounts.reply(DrawnMessageReply(field))
        }

        fun retire() = mounts.retireReply(field)
    }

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

        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        try {
            fun at(local: String) = LocalDateTime.parse(local).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            fun label(sent: String, now: String) = SmsProviderMappers.groupRowsIntoThreads(
                listOf(RawSmsRow("1", "t", "22000", "Hi", at(sent), SmsProviderMappers.MESSAGE_TYPE_INBOX, true)),
                nowEpochMs = at(now),
            ).single().timeLabel
            assertEquals(
                listOf("Sat", "Yesterday", "Tue", "Mar 8"),
                listOf(
                    label("2027-03-13T23:30", "2027-03-15T09:00"),
                    label("2027-11-07T00:30", "2027-11-08T09:00"),
                    label("2027-03-09T08:00", "2027-03-15T09:00"),
                    label("2027-03-08T23:30", "2027-03-15T09:00"),
                ),
            )
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    @Test
    fun unresolvedNameCannotBecomeAShortCodeAndReopeningDoesNotClearTyping() {
        val provider = FakeSmsSystemProvider(
            perms = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
        )
        val original = fixtureThreads().first()
        val sharedName = "Studio 1234"
        val threads = listOf(
            original.copy(senderName = sharedName),
            original.copy(id = "other", senderName = sharedName, phoneNumber = "+16505550142"),
        )
        val store = MessagesStore(smsProvider = provider, initialThreads = threads)
        for (recipient in listOf(sharedName, "Shop 1234")) {
            store.openNewChatWithDraft(recipient = recipient, message = "Keep this")
            store.startOrOpenChat(recipient, "", initialMessage = "Keep this", userInitiatedSend = true)
            assertTrue(provider.carrierSent.isEmpty())
            assertNull(store.uiState.value.activeThreadId)
            assertEquals(threads.size, store.uiState.value.threads.size)
            assertEquals("Keep this", store.uiState.value.newChatDraft?.message)
            assertNotNull(store.uiState.value.lastSendError)
        }
        store.startOrOpenChat(sharedName, original.phoneNumber, "Already typed")
        store.startOrOpenChat("", "+14155550142")
        assertEquals(original.id, store.uiState.value.activeThreadId)
        assertEquals("Already typed", store.uiState.value.composerText)
        assertTrue(provider.carrierSent.isEmpty())
    }

    @Test
    fun recipientValidationKeepsExplicitShortCodesButRejectsNamesAndMultipleNumbers() {
        for (invalid in listOf("Studio 1234", "+1+456", "555;1234", "123 / 456", "+12")) {
            assertEquals(SmsSendGateDecision.BLOCKED_INVALID_INPUT, SmsSendGate.evaluate(true, true, invalid, "Test"))
            assertNull(SmsPersistencePlanner.buildSentRecord(invalid, "Test", 1L))
        }
        for (valid in listOf("1234", " (415) 555-0142 ", "+1 415 555 0142")) {
            assertEquals(SmsSendGateDecision.ALLOW_CARRIER_SEND, SmsSendGate.evaluate(true, true, valid, "Test"))
        }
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
    fun deniedSendsAndAmbiguousNumbersCannotChangeATargetOrReportDelivery() {
        val provider = FakeSmsSystemProvider(SmsPermissionsSnapshot())
        val existing = fixtureThreads().first().copy(senderName = "Alex", phoneNumber = "4155550199")
        val store = MessagesStore(provider, listOf(existing))
        store.startOrOpenChat("Alex", "2025550199", "draft", userInitiatedSend = true)
        assertEquals("2025550199", store.uiState.value.activeThread?.phoneNumber)
        assertTrue(store.uiState.value.activeThread?.messages.orEmpty().isEmpty())
        assertEquals("draft", store.uiState.value.composerText)
        assertNotNull(store.uiState.value.lastSendError)
        assertTrue(provider.carrierSent.isEmpty())
        assertFalse(SmsSendGate.sameRecipient("+14155550199", "+442055550199"))
        assertTrue(SmsSendGate.sameRecipient("+1 (415) 555-0199", "+14155550199"))
        assertNull(SmsSendGate.destination("111;222"))
        assertNull(SmsSendGate.destination("Alex123"))
        assertNull(SmsSendGate.destination("1++2"))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun earlierPagesRequireTheSameDrawnPaneAndPreserveTheReadVisitAndReply() = runTest {
        val grants = SmsPermissionsSnapshot(readSms = true)
        val provider = FakeSmsSystemProvider(grants)
        val newest = MessageBubble("new", false, "Private update", "Today")
        val previous = newest.copy(id = "previous", body = "Private archive")
        val recent = fixtureThreads().last().copy(id = "sys-thread-1", unreadCount = 0, messages = listOf(newest))
        val older = recent.copy(
            id = "sys-thread-2", phoneNumber = "4155550999", lastUpdatedEpochSec = recent.lastUpdatedEpochSec - 1,
            messages = listOf(newest.copy(id = "archive")),
        )
        var extra = previous
        provider.page = { limit, active ->
            val open = active == recent.id
            val thread = if (open && limit > 2 * MESSAGE_PAGE_SIZE) recent.copy(messages = listOf(extra, newest)) else recent
            val more = limit == MESSAGE_PAGE_SIZE
            MessagePage(if (more) listOf(thread) else listOf(thread, older), more = more, earlier = open && thread == recent)
        }
        val store = MessagesStore(provider)
        store.refreshFromSystemTelephony()
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        var bottom = 800f
        val mounts = MessagesScreenMounts { bottom }
        val assistant = Any()
        val actions = ScreenActions<Any, MessagesScreenFrame> {
            store.messagesScreenSurface(it, mounts, dispatcher, refreshThread = store::refreshFromSystemTelephony)
        }
        fun frame() = mounts.frame(store.uiState.value)
        fun offer() = requireNotNull(actions.offer(assistant, frame()))
        fun id(label: String) = offer().targets.single { it.label == label }.id
        fun press(label: String) = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frame(), id(label), ScreenInput.Press)
        }
        val viewport = Any()
        fun draw(pane: EarlierPage, earlier: Boolean) {
            val page = DrawnMessagePage(pane, viewport, store.uiState.value) { true }
            mounts.page(page, true)
            if (earlier) mounts.earlier(MountedEarlier(page) { it >= 800f }, true)
        }
        val list = MountedMessageList(MountedMessageControl { true }, MountedMessageControl { true })
        mounts.foregroundChanged(true)
        mounts.list(DrawnMessageList(list, ""))
        draw(EarlierPage.CONVERSATIONS, true)
        val loadList = "Load earlier conversations"
        val clipped = id(loadList)
        bottom = 799f
        assertEquals(false, actions.perform(assistant, frame(), clipped, ScreenInput.Press))
        assertTrue(offer().targets.none { it.label == loadList })
        bottom = 800f
        val stale = press(loadList)
        store.refreshFromSystemTelephony()
        assertEquals(false, stale.await())
        assertEquals(listOf(recent), store.uiState.value.threads)
        draw(EarlierPage.CONVERSATIONS, true)
        val loading = press(loadList)
        runCurrent()
        assertEquals(listOf(recent, older), store.uiState.value.threads)
        assertFalse(loading.isCompleted)
        draw(EarlierPage.CONVERSATIONS, false)
        assertEquals(true, loading.await())
        assertTrue(offer().targets.none { it.label == loadList })

        mounts.row(MountedMessageRow(list, recent, 1) { true }, true)
        val opening = press("Open conversation in position 1")
        val visit = requireNotNull(store.uiState.value.readConversationVisit)
        val thread = MountedReadThread(visit, MountedMessageControl { true }, MountedMessageControl { true })
        mounts.retireList(list)
        mounts.readThread(DrawnReadThread(thread))
        assertEquals(true, opening.await())
        assertTrue(store.uiState.value.earlierMessages)
        store.updateComposer("Unsent draft")
        val reply = MountedMessageReply(recent.id, recent.transport, visit) { "Unsent draft" }
        mounts.reply(DrawnMessageReply(reply))
        draw(EarlierPage.MESSAGES, true)
        val loadThread = "Load earlier messages"
        val revoked = id(loadThread)
        provider.perms = SmsPermissionsSnapshot()
        assertEquals(false, actions.perform(assistant, frame(), revoked, ScreenInput.Press))
        provider.perms = grants
        for (hidden in listOf(previous.copy(unread = true), previous.copy(body = "Verification code 147913"))) {
            extra = hidden
            assertEquals(false, press(loadThread).await())
            assertEquals(recent, store.uiState.value.activeThread)
        }
        extra = previous
        val interrupted = press(loadThread)
        mounts.foregroundChanged(false)
        mounts.foregroundChanged(true)
        assertEquals(false, interrupted.await())
        val history = press(loadThread)
        runCurrent()
        assertFalse(history.isCompleted)
        draw(EarlierPage.MESSAGES, false)
        assertEquals(true, history.await())
        val loaded = store.uiState.value
        assertEquals(listOf(previous, newest), loaded.activeThread?.messages)
        assertTrue(loaded.readConversationVisit === visit)
        assertEquals("Unsent draft", loaded.composerText)
        assertEquals(setOf("Back", "Text message"), offer().targets.map { it.label }.toSet())
        val context = MessagesContextBuilder.fromState(loaded).toBoundedSnapshotJson()
        assertTrue(listOf(recent.id, recent.phoneNumber, recent.senderName, previous.body, loaded.composerText).none { it in context })
        assertTrue(provider.markedReadThreads.isEmpty())
        assertTrue(provider.carrierSent.isEmpty())
    }

    @Test
    fun delayedTelephonyReadCannotRestoreRowsAfterPermissionRevocation() = runTest {
        val row = fixtureThreads().first().copy(id = "sys-thread-7")
        val provider = FakeSmsSystemProvider(SmsPermissionsSnapshot(readSms = true), listOf(row))
        val store = MessagesStore(provider)
        store.refreshFromSystemTelephony()
        assertEquals(row, store.uiState.value.threads.single())
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.refreshOffMainThread(dispatcher) }
        provider.perms = SmsPermissionsSnapshot()
        store.discardRevokedRows()
        assertTrue(store.uiState.value.threads.isEmpty())
        assertFalse(pending.await())
        assertTrue(store.uiState.value.threads.isEmpty())
    }

    @Test
    fun mmsNotificationKeepsTheReferenceAndRejectsMalformedOrUntrustedInput() {
        fun field(text: String) = text.toByteArray() + byteArrayOf(0)
        fun bytes(vararg values: Int) = values.map(Int::toByte).toByteArray()
        val sender = field("+14155550199/TYPE=PLMN")
        val headers = bytes(0x8c, 0x82, 0x98) + field("transaction") + bytes(
            0x8d, 0x92, 0x89, sender.size + 1, 0x80,
        ) + sender + bytes(0x8a, 0x80, 0x8e, 2, 1, 0, 0x88, 3, 0x81, 1, 90, 0x83)
        val location = "https://mmsc.example.test/retrieve/1"
        val valid = headers + field(location)
        assertEquals(MmsNotification("transaction", location, "+14155550199", 190, 256), MmsNotification.decode(valid, 100))
        for (end in valid.indices) assertNull(MmsNotification.decode(valid.copyOf(end), 100))
        assertNull(MmsNotification.decode(headers + field("file:///private"), 100))
        assertNull(MmsNotification.decode(headers + field("http://user@host"), 100))
        assertNull(MmsNotification.decode(bytes(0x8c, 0x82, 0x88, 31, 255, 255, 255, 255, 127), 100))
        assertNull(MmsNotification.decode(valid + bytes(0x83) + field(location), 100))
    }

    @Test
    fun multipartReceiptsRequireEveryPartAndOutboxRowsNeverClaimDelivery() {
        val receipt = SmsSendReceipt(2, 500, 3)
        assertEquals(SmsProviderMappers.MESSAGE_TYPE_OUTBOX, receipt.nextType(setOf(0, 1), true))
        assertEquals(SmsProviderMappers.MESSAGE_TYPE_OUTBOX, receipt.nextType(setOf(1, 2, 3), true))
        assertEquals(SmsProviderMappers.MESSAGE_TYPE_SENT, receipt.nextType(setOf(0, 1, 2), true))
        assertEquals(SmsProviderMappers.MESSAGE_TYPE_FAILED, receipt.nextType(setOf(0, 1), false))
        val rows = listOf(3, 4, 5).map { type ->
            RawSmsRow("sms-$type", "123", "+14155550199", "body", 500 + type.toLong(), type, true)
        }
        val messages = SmsProviderMappers.groupRowsIntoThreads(rows, nowEpochMs = 600).single().messages
        assertEquals(2, messages.size)
        assertTrue(messages.all { it.fromMe })
        assertTrue(messages.first().deliveryLabel.orEmpty().contains("Awaiting"))
        assertTrue(messages.last().deliveryLabel.orEmpty().contains("failed"))
    }

    @Test
    fun openingThreadClearsUnreadAndSendingPromotesThreadToTopOfUnpinned() {
        val store = MessagesStore(
            smsProvider = FakeSmsSystemProvider(SmsPermissionsSnapshot(sendSms = true)),
            initialThreads = fixtureThreads(),
        )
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
    fun contextBuilderRedactsOtpThreadsAndAgentOpenNeverAutoSends() = runTest {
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
        store.draftOwnerChanged("owner")
        assertTrue(MessagesAgentOpenHandler.apply(store, composeOpen, current = { true }) { true })
        assertEquals("On my way", store.uiState.value.composerText)
        assertTrue(store.uiState.value.activeThread!!.messages.isEmpty())
        assertEquals(true to null, replies.last())
    }

    // spec/app/messages/composer.md, "The agent's draft goes into the open conversation's draft only while it is empty, and never sends"
    @Test
    fun assistantDraftRequiresTheReviewedRecipientAndAnEmptyCurrentOwnerSlot() = runTest {
        val phone = "4155550142"
        val row = fixtureThreads().first().copy(id = "sys-thread-42")
        val provider = FakeSmsSystemProvider(SmsPermissionsSnapshot(readSms = true, sendSms = true), listOf(row))
        val store = MessagesStore(provider)
        store.draftOwnerChanged("owner")
        store.refreshFromSystemTelephony()
        val route = "thread/${row.id}?to=$phone&body=Suggested"
        var live = true
        suspend fun open(path: String, vacant: suspend (DraftIdentity) -> Boolean): String? {
            val replies = mutableListOf<Pair<Boolean, String?>>()
            val request = VerifiedAgentOpen("alpha://messages/$path", "claim", 1, "nonce", null,
                AgentOpenReplySink { _, switched, _, err -> replies += switched to err })
            val opened = MessagesAgentOpenHandler.apply(store, request, current = { live }, vacant = vacant)
            val reply = replies.single()
            assertEquals(opened, reply.first)
            assertEquals(opened, reply.second == null)
            return reply.second
        }
        for (bad in listOf(route.replace(phone, "4155550199"), "$route&phone=4155550199", "$route&to=$phone",
            "thread/${row.id}?body=Suggested")) {
            assertEquals("RouteRefused", open(bad) { true })
        }
        assertEquals("DraftOccupied", open(route) { id ->
            assertEquals("owner", id.owner)
            assertEquals(DraftIdentity("owner", row.phoneNumber).target, id.target)
            false
        })
        assertEquals("NotReady", open(route) { error("storage unavailable") })
        assertNull(store.uiState.value.activeThreadId)
        provider.page = { _, _ -> null }
        store.refreshFromSystemTelephony()
        assertEquals("NotReady", open(route) { true })
        provider.page = null
        store.refreshFromSystemTelephony()
        assertEquals("NotReady", open(route) {
            live = false
            true
        })
        live = true
        assertEquals("NotReady", open(route) {
            store.draftOwnerChanged("other")
            true
        })
        assertNull(store.uiState.value.activeThreadId)
        assertNull(open(route) { it.owner == "other" })
        assertEquals(row.id, store.uiState.value.activeThreadId)
        assertEquals("Suggested", store.uiState.value.composerText)
        store.updateComposer("My own draft")
        for (path in listOf(route, "compose?to=$phone&body=Replacement")) {
            assertEquals("DraftOccupied", open(path) { true })
            assertEquals("My own draft", store.uiState.value.composerText)
        }
        assertNull(open("thread/${row.id}") { error("navigation should not read drafts") })
        assertEquals("My own draft", store.uiState.value.composerText)
        assertTrue(provider.carrierSent.isEmpty())
        assertTrue(provider.markedReadThreads.isEmpty())
    }

    @Test
    fun smsIntentParserHandlesEncodedViewSendToQueryBodyAndShareText() {
        val viewIntent = requireNotNull(
            SmsIntentParser.parse(
                action = "android.intent.action.VIEW",
                dataUri = "sms:%2B14155550142?body=See%20you+at+5+\uD83D\uDE00",
                smsBodyExtra = null,
                extraText = null,
            ),
        )
        assertEquals(listOf("+14155550142"), viewIntent.recipients)
        assertEquals("+14155550142", viewIntent.primaryRecipient)
        assertEquals("See you at 5 \uD83D\uDE00", viewIntent.body)

        val multiRecipient = requireNotNull(
            SmsIntentParser.parse(
                action = "android.intent.action.SENDTO",
                dataUri = "smsto:4155550142;4155550188",
                smsBodyExtra = "Dinner?",
                extraText = null,
            ),
        )
        assertEquals(listOf("4155550142", "4155550188"), multiRecipient.recipients)
        assertEquals("Dinner?", multiRecipient.body)

        val plainShare = requireNotNull(
            SmsIntentParser.parse(
                action = "android.intent.action.SEND",
                dataUri = null,
                smsBodyExtra = null,
                extraText = "Shared note excerpt",
            ),
        )
        assertTrue(plainShare.recipients.isEmpty())
        assertNull(plainShare.primaryRecipient)
        assertEquals("Shared note excerpt", plainShare.body)

        assertNull(
            SmsIntentParser.parse(
                action = "android.intent.action.MAIN",
                dataUri = "sms:4155550142",
                smsBodyExtra = "Hi",
                extraText = null,
            ),
        )
    }

    @Test
    fun startChatResolvesContactNamePreservesLocalDraftAndDoesNotMarkUnshownMessages() {
        val provider = FakeSmsSystemProvider(
            perms = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
            systemThreads = emptyList(),
            contactNames = mapOf("4155550199" to "Alex Rivera"),
        )
        val store = MessagesStore(smsProvider = provider)
        store.refreshFromSystemTelephony()

        store.startOrOpenChat(
            recipientName = "",
            phoneNumber = "+14155550199",
            initialMessage = "On my way",
            userInitiatedSend = false,
        )
        assertTrue(provider.carrierSent.isEmpty())
        assertEquals("Alex Rivera", store.uiState.value.activeThread!!.senderName)
        assertEquals("On my way", store.uiState.value.composerText)

        store.refreshFromSystemTelephony()
        assertNotNull(store.uiState.value.activeThread)
        assertEquals("Alex Rivera", store.uiState.value.activeThread!!.senderName)
        assertEquals("On my way", store.uiState.value.composerText)

        val syncedThread = MessageThread(
            id = "sys-thread-42",
            senderName = "Alex Rivera",
            phoneNumber = "+14155550199",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_710_000L,
            timeLabel = "Now",
            unreadCount = 0,
            messages = listOf(MessageBubble("sms-1", true, "On my way", "Now")),
        )
        val differentArea = syncedThread.copy(id = "sys-thread-41", phoneNumber = "+16505550199")
        provider.systemThreads = listOf(differentArea)
        store.refreshFromSystemTelephony()
        assertEquals("+14155550199", store.uiState.value.activeThread?.phoneNumber)
        assertEquals("On my way", store.uiState.value.composerText)
        provider.systemThreads = listOf(differentArea, syncedThread)
        store.refreshFromSystemTelephony()
        assertEquals("sys-thread-42", store.uiState.value.activeThreadId)

        store.openThread("sys-thread-42")
        assertTrue(provider.markedReadThreads.isEmpty())
    }

    @Test
    fun carrierSendFailurePreservesDraftSurfacesErrorAndSupportsRetryAndShareDraft() {
        val provider = FakeSmsSystemProvider(
            perms = SmsPermissionsSnapshot(readSms = true, sendSms = true),
            systemThreads = fixtureThreads(),
            forceCarrierError = true,
        )
        val store = MessagesStore(smsProvider = provider)
        store.refreshFromSystemTelephony()
        store.openThread("msg-david")
        val beforeCount = store.uiState.value.activeThread!!.messages.size

        store.updateComposer("Running five minutes late")
        val failed = store.sendMessage(userInitiatedTap = true)
        assertEquals(SmsDispatchOutcome.FAILED_CARRIER_ERROR, failed)
        assertEquals("Running five minutes late", store.uiState.value.composerText)
        assertEquals(beforeCount, store.uiState.value.activeThread!!.messages.size)
        assertNotNull(store.uiState.value.lastSendError)

        provider.forceCarrierError = false
        val retried = store.sendMessage(userInitiatedTap = true)
        assertEquals(SmsDispatchOutcome.SENT_VIA_CARRIER, retried)
        assertEquals("", store.uiState.value.composerText)
        assertNull(store.uiState.value.lastSendError)
        assertEquals(beforeCount + 1, store.uiState.value.activeThread!!.messages.size)

        store.openNewChatWithDraft(message = "Shared text")
        assertNull(store.uiState.value.activeThreadId)
        assertEquals("Shared text", store.uiState.value.newChatDraft?.message)
        assertEquals(1, provider.carrierSent.size)
    }

    @Test
    fun respondViaMessageParsesDraftOnlyAndIncomingSmsAssemblerJoinsMultipartPdus() {
        val respondIntent = requireNotNull(
            SmsIntentParser.parse(
                action = "android.intent.action.RESPOND_VIA_MESSAGE",
                dataUri = "smsto:%2B14155550142",
                smsBodyExtra = null,
                extraText = "In a meeting, calling back soon.",
            ),
        )
        assertEquals("+14155550142", respondIntent.primaryRecipient)
        assertEquals("In a meeting, calling back soon.", respondIntent.body)

        val provider = FakeSmsSystemProvider(
            perms = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
            contactNames = mapOf("4155550142" to "Maya Lin"),
        )
        val store = MessagesStore(smsProvider = provider)
        store.startOrOpenChat(
            recipientName = "",
            phoneNumber = respondIntent.primaryRecipient!!,
            initialMessage = respondIntent.body,
            userInitiatedSend = false,
        )
        assertTrue(provider.carrierSent.isEmpty())
        assertEquals("Maya Lin", store.uiState.value.activeThread!!.senderName)
        assertEquals("In a meeting, calling back soon.", store.uiState.value.composerText)

        val assembled = IncomingSmsAssembler.assemble(
            listOf(
                IncomingSmsPart("+14155550142", "Part one ", 1_764_750_000_000L),
                IncomingSmsPart("+14155550142", "part two.", 1_764_750_001_000L),
                IncomingSmsPart("   ", "ignored", 1_764_750_000_000L),
                IncomingSmsPart("+14155550188", "Second sender", 1_764_750_001_000L),
            ),
        )
        assertEquals(2, assembled.size)
        assertEquals("+14155550142", assembled[0].address)
        assertEquals("Part one part two.", assembled[0].body)
        assertEquals(1_764_750_000_000L, assembled[0].timestampMs)
        assertEquals("+14155550188", assembled[1].address)
        assertEquals("Second sender", assembled[1].body)
    }

    @Test
    fun smsPersistencePlannerResolvesRoleSmsWithoutFallbackFilterFailureAndBuildsSentInboxRecords() {
        assertTrue(
            SmsPersistencePlanner.resolveDefaultSmsApp(
                sdkInt = 35,
                isRoleSmsHeld = { true },
                fallbackDefaultSmsPackage = { throw SecurityException("AppsFilter blocked") },
                ownPackageName = "ai.alphacompute.native.messages",
            ),
        )
        assertFalse(
            SmsPersistencePlanner.resolveDefaultSmsApp(
                sdkInt = 35,
                isRoleSmsHeld = { false },
                fallbackDefaultSmsPackage = { "com.other.sms" },
                ownPackageName = "ai.alphacompute.native.messages",
            ),
        )
        assertTrue(
            SmsPersistencePlanner.resolveDefaultSmsApp(
                sdkInt = 28,
                isRoleSmsHeld = { false },
                fallbackDefaultSmsPackage = { "ai.alphacompute.native.messages" },
                ownPackageName = "ai.alphacompute.native.messages",
            ),
        )

        val sent = requireNotNull(
            SmsPersistencePlanner.buildSentRecord(
                destinationAddress = "+1 (415) 555-0199",
                body = "  Reply from E2E  ",
                nowEpochMs = 1_764_750_100_000L,
            ),
        )
        assertEquals("+14155550199", sent.address)
        assertEquals("Reply from E2E", sent.body)
        assertEquals(SmsProviderMappers.MESSAGE_TYPE_SENT, sent.type)
        assertEquals(1, sent.read)
        assertEquals(1, sent.seen)
        assertNull(SmsPersistencePlanner.buildSentRecord("12", "short", 1_764_750_100_000L))
        assertNull(SmsPersistencePlanner.buildSentRecord("5550199", "   ", 1_764_750_100_000L))

        val inbox = SmsPersistencePlanner.buildInboxRecords(
            listOf(
                IncomingSmsPart("5550199", "Hey from ", 1_764_750_200_000L),
                IncomingSmsPart("5550199", "E2E test", 1_764_750_200_000L),
            ),
        )
        assertEquals(1, inbox.size)
        assertEquals("5550199", inbox[0].address)
        assertEquals("Hey from E2E test", inbox[0].body)
        assertEquals(SmsProviderMappers.MESSAGE_TYPE_INBOX, inbox[0].type)
        assertEquals(0, inbox[0].read)
        assertEquals(0, inbox[0].seen)
    }

    @Test
    fun invalidRecipientSendPreservesDraftWithErrorAndBlankLatestAddressFallsBackToThreadAddress() {
        val provider = FakeSmsSystemProvider(
            perms = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
        )
        val store = MessagesStore(smsProvider = provider)
        store.startOrOpenChat(
            recipientName = "Alex",
            phoneNumber = "",
            initialMessage = "Check in",
            userInitiatedSend = true,
        )
        assertTrue(provider.carrierSent.isEmpty())
        assertNull(store.uiState.value.activeThreadId)
        assertEquals("Alex", store.uiState.value.newChatDraft?.recipient)
        assertEquals("Check in", store.uiState.value.newChatDraft?.message)
        assertNotNull(store.uiState.value.lastSendError)

        val nowMs = 1_764_750_000_000L
        val threads = SmsProviderMappers.groupRowsIntoThreads(
            rows = listOf(
                RawSmsRow("1", "t-9", "+14155550199", "First", nowMs - 120_000L, SmsProviderMappers.MESSAGE_TYPE_INBOX, true),
                RawSmsRow("2", "t-9", "   ", "Follow up", nowMs - 60_000L, SmsProviderMappers.MESSAGE_TYPE_SENT, true),
            ),
            resolveContactName = { addr -> if (addr == "+14155550199") "Maya Lin" else null },
            nowEpochMs = nowMs,
        )
        assertEquals(1, threads.size)
        assertEquals("+14155550199", threads.single().phoneNumber)
        assertEquals("Maya Lin", threads.single().senderName)
    }

    @Test
    fun messageThreadPeerPhotosDeduplicateAcrossFormattedAndE164PhoneNumbers() = runTest {
        var fetchCalls = 0
        val resolver = ContactPhotoResolver<String>(
            fetcher = { query ->
                fetchCalls += 1
                if (query.phoneNumber?.filter(Char::isDigit)?.endsWith("4155550142") == true) {
                    "maya-avatar-bitmap"
                } else {
                    null
                }
            },
        )
        val fromList = resolver.resolve(ContactPhotoQuery(phoneNumber = "+14155550142"))
        val fromTopBar = resolver.peek(ContactPhotoQuery(phoneNumber = "(415) 555-0142"))
        assertEquals("maya-avatar-bitmap", fromList)
        assertEquals("maya-avatar-bitmap", fromTopBar)
        assertEquals(1, fetchCalls)
        assertNull(resolver.resolve(ContactPhotoQuery(phoneNumber = "")))
        assertEquals(1, fetchCalls)
    }

    @Test
    fun newChatDialogCarrierFailureToExistingThreadKeepsSendErrorVisible() {
        val provider = FakeSmsSystemProvider(
            perms = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
            systemThreads = listOf(
                MessageThread(
                    id = "t-existing",
                    senderName = "Alex",
                    phoneNumber = "+14155550199",
                    transport = MessageTransportKind.SMS,
                    lastUpdatedEpochSec = 100L,
                    timeLabel = "10:00 AM",
                    unreadCount = 0,
                    messages = emptyList(),
                ),
            ),
            forceCarrierError = true,
        )
        val store = MessagesStore(smsProvider = provider)
        store.refreshFromSystemTelephony()
        store.setNewChatDialogOpen(true)
        store.updateNewChatDraft(NewChatField.RECIPIENT, "+14155550199")
        store.updateNewChatDraft(NewChatField.MESSAGE, "Hello again")
        store.startOrOpenChat(
            recipientName = "+14155550199",
            phoneNumber = "+14155550199",
            initialMessage = "Hello again",
            userInitiatedSend = true,
        )
        assertNull(store.uiState.value.newChatDraft)
        assertEquals("t-existing", store.uiState.value.activeThreadId)
        assertNotNull(store.uiState.value.lastSendError)
        assertEquals("Hello again", store.uiState.value.composerText)
    }

    @Test
    fun composerDockClearanceRemovesDeadVoidWhileClearingWideBarAndStowedPill() {
        val wideBarTopAboveNavDp = AlphaIpcContract.DOCK_BOTTOM_MARGIN_DP +
            AlphaIpcContract.DOCK_SHADOW_BOTTOM_DP +
            AlphaIpcContract.DOCK_BAR_HEIGHT_DP +
            2 * AlphaIpcContract.DOCK_RING_DP +
            AlphaIpcContract.DOCK_SHADOW_TOP_DP
        val stowedTouchTopAboveNavDp = AlphaIpcContract.DOCK_APP_BAR_CLEARANCE_DP +
            AlphaIpcContract.DOCK_SHADOW_BOTTOM_DP +
            AlphaIpcContract.DOCK_RING_DP +
            AlphaIpcContract.DOCK_STOWED_TOUCH_HEIGHT_DP
        val composerBottomAboveNavDp = MESSAGES_COMPOSER_ASK_ALPHA_DOCK_CLEARANCE.value +
            MESSAGES_COMPOSER_ROW_VERTICAL_PADDING.value

        assertTrue(
            "Composer clearance must eliminate the old 152dp dead void",
            MESSAGES_COMPOSER_ASK_ALPHA_DOCK_CLEARANCE.value <= 120f,
        )
        assertTrue(
            "Composer controls ($composerBottomAboveNavDp dp) must stay above wide Ask Alpha bar ($wideBarTopAboveNavDp dp)",
            composerBottomAboveNavDp > wideBarTopAboveNavDp.toFloat(),
        )
        assertTrue(
            "Composer controls ($composerBottomAboveNavDp dp) must clear stowed pill touch target ($stowedTouchTopAboveNavDp dp)",
            composerBottomAboveNavDp >= stowedTouchTopAboveNavDp.toFloat(),
        )
    }

    // spec/app/messages/index.md, "The title of a conversation with one person opens them in Contacts, and a group's lists its people"
    @Test
    fun contactHandoffPlansExistingNewAndFallbackRoutesAndFormatsSubtitles() {
        assertEquals(listOf("+14155550142"), conversationRecipients("+1 (415) 555-0142"))
        assertEquals(listOf("+14155550142", "+16505550188"), conversationRecipients("+14155550142, +16505550188"))
        assertTrue(conversationRecipients("Unknown").isEmpty())
        assertTrue(conversationRecipients("   ").isEmpty())

        assertTrue(isShortCodeNumber("22000"))
        assertTrue(isShortCodeNumber("123456"))
        assertFalse(isShortCodeNumber("4155550142"))
        assertFalse(isShortCodeNumber("+1 (415) 555-0142"))

        val existing = requireNotNull(
            planContactHandoff(
                phoneNumber = "+14155550142",
                hasReadContacts = true,
                match = ResolvedContactMatch(contactId = 42L, lookupKey = "abc-42", displayName = "Maya Lin"),
            ),
        )
        assertEquals(ContactHandoffAction.VIEW_EXISTING, existing.action)
        assertEquals(42L, existing.contactId)
        assertEquals("abc-42", existing.lookupKey)

        val insertNew = requireNotNull(
            planContactHandoff(
                phoneNumber = "+14155550199",
                hasReadContacts = true,
                match = null,
            ),
        )
        assertEquals(ContactHandoffAction.INSERT_NEW, insertNew.action)
        assertNull(insertNew.contactId)
        assertEquals("+14155550199", insertNew.phoneNumber)

        val showOrCreate = requireNotNull(
            planContactHandoff(
                phoneNumber = "+14155550199",
                hasReadContacts = false,
                match = null,
            ),
        )
        assertEquals(ContactHandoffAction.SHOW_OR_CREATE, showOrCreate.action)
        assertEquals("+14155550199", showOrCreate.phoneNumber)
        assertNull(planContactHandoff("Unknown", hasReadContacts = true, match = null))
        assertNull(planContactHandoff("   ", hasReadContacts = false, match = null))

        assertEquals(
            "SMS · +14155550142",
            formatThreadSubtitle(MessageTransportKind.SMS, "Maya Lin", "+14155550142", recipientCount = 1, hasPictures = false, offerAddContact = false),
        )
        assertEquals(
            "SMS · Add contact",
            formatThreadSubtitle(MessageTransportKind.SMS, "+14155550199", "+14155550199", recipientCount = 1, hasPictures = false, offerAddContact = true),
        )
        assertEquals(
            "SMS · +14155550199 · Add contact",
            formatThreadSubtitle(MessageTransportKind.SMS, "Alex", "+14155550199", recipientCount = 1, hasPictures = false, offerAddContact = true),
        )
        assertEquals(
            "MMS · +14155550142",
            formatThreadSubtitle(MessageTransportKind.SMS, "Maya Lin", "+14155550142", recipientCount = 1, hasPictures = true, offerAddContact = false),
        )
        assertEquals(
            "MMS · 3 people",
            formatThreadSubtitle(MessageTransportKind.SMS, "Group", "+14155550142, +14155550188, +14155550199", recipientCount = 3, hasPictures = false, offerAddContact = false),
        )
        assertEquals(
            "RCS - End-to-end encrypted",
            formatThreadSubtitle(MessageTransportKind.RCS, "Maya Lin", "+14155550142", recipientCount = 1, hasPictures = false, offerAddContact = false),
        )
        assertEquals(
            "RCS · Add contact",
            formatThreadSubtitle(MessageTransportKind.RCS, "+14155550199", "+14155550199", recipientCount = 1, hasPictures = false, offerAddContact = true),
        )
    }
}

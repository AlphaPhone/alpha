package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageDraftTest {
    private val phone = "+14155550199"

    private fun session(owner: String, epoch: Int) = requireNotNull(
        ResidentSession.read("""{"state":"running","epoch":$epoch,"ownerScope":"${owner.repeat(64)}"}"""),
    )

    @Test
    fun changedResidentRefusesExistingAndNewOffersBeforeTheMainCollectorRuns() = runTest {
        val a = session("a", 1)
        val store = MessagesStore()
        store.draftOwnerChanged(a.ownerScope)
        store.startOrOpenChat("", phone, "private draft")
        val state = store.uiState.value
        val caller = Any()
        val mounts = MessagesScreenMounts { Float.POSITIVE_INFINITY }
        val access = MessagesScreenAccess(mounts)
        val visit = MessagesScreenAccess.Visit(a).also { it.rendered = state }
        access.replace(visit)
        val actions = ScreenActions<Any, MessagesScreenFrame> { store.messagesScreenSurface(it, mounts) }
        for (live in listOf(session("b", 1), null, session("a", 2), session("a", 1))) {
            val offered = requireNotNull(actions.offer(caller, access.frame(state, a, false)))
            val back = offered.targets.single { it.label == MESSAGES_BACK_LABEL }.id
            assertFalse(access.accepts(visit, state.draftOwner, live))
            val stale = access.frame(state, live, false)
            assertNull(stale)
            assertEquals(false, actions.perform(caller, stale, back, ScreenInput.Press))
            assertNull(actions.offer(caller, stale))
            assertEquals("private draft", store.uiState.value.composerText)
        }
    }

    @Test
    fun newEpochKeepsTheDraftButRequiresARedrawAndNewControlIds() = runTest {
        val store = MessagesStore()
        val mounts = MessagesScreenMounts { Float.POSITIVE_INFINITY }
        val access = MessagesScreenAccess(mounts)
        val caller = Any()
        val actions = ScreenActions<Any, MessagesScreenFrame> { store.messagesScreenSurface(it, mounts) }
        val a = session("a", 1)
        val next = session("a", 2)
        store.draftOwnerChanged(a.ownerScope)
        store.startOrOpenChat("", phone, "retained")
        val state = store.uiState.value
        val first = MessagesScreenAccess.Visit(a).also { it.rendered = state }
        access.replace(first)
        val original = requireNotNull(actions.offer(caller, access.frame(state, a, false)))
        val back = original.targets.single { it.label == MESSAGES_BACK_LABEL }.id
        val replacement = MessagesScreenAccess.Visit(next)
        store.draftOwnerChanged(replacement.owner)
        assertTrue(store.uiState.value === state)
        access.replace(replacement)
        assertFalse(access.accepts(first, state.draftOwner, next))
        assertNull(access.frame(state, next, false))
        replacement.rendered = state
        val frame = requireNotNull(access.frame(state, next, false))
        assertEquals(false, actions.perform(caller, frame, back, ScreenInput.Press))
        assertEquals("retained", store.uiState.value.composerText)
        val fresh = requireNotNull(actions.offer(caller, frame))
        val newBack = fresh.targets.single { it.label == MESSAGES_BACK_LABEL }.id
        assertNotEquals(back, newBack)
        assertEquals(true, actions.perform(caller, frame, newBack, ScreenInput.Press))
    }

    @Test
    fun deviceDraftsRequireAnExplicitDeviceVisitAndNoResidentOrHandoff() {
        val store = MessagesStore()
        store.draftOwnerChanged(DEVICE_DRAFTS)
        store.openNewChatWithDraft(message = "device edit")
        val original = requireNotNull(store.uiState.value.newChatDraft)
        store.updateNewChatDraft(NewChatField.MESSAGE, "Edited")
        val edited = requireNotNull(store.uiState.value.newChatDraft)
        store.dismissNewChat(DEVICE_DRAFTS, original)
        assertTrue(store.uiState.value.newChatDraft === edited)
        store.openNewChatWithDraft(message = "device edit")
        store.dismissNewChat(DEVICE_DRAFTS, edited)
        val state = store.uiState.value
        val access = MessagesScreenAccess(MessagesScreenMounts { Float.POSITIVE_INFINITY })
        assertNull(access.frame(state, null, false))
        val device = MessagesScreenAccess.Visit(null).also { it.rendered = state }
        access.replace(device)
        assertTrue(access.frame(state, null, false)?.state === state)
        assertNull(access.frame(state, null, true))
        assertNull(access.frame(state, session("a", 1), false))
        access.replace(null)
        assertNull(access.frame(state, null, false))
        assertEquals("device edit", store.uiState.value.newChatDraft?.message)
        val shown = requireNotNull(state.newChatDraft)
        store.dismissNewChat("other", shown)
        assertTrue(store.uiState.value.newChatDraft === shown)
        store.dismissNewChat(DEVICE_DRAFTS, shown)
        assertNull(store.uiState.value.newChatDraft)
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun signedLaunchWaitsThroughDeviceFallbackAndOnlyOneMatchingOwnerCanTakeIt() = runTest {
        val rejected = mutableListOf<Any>()
        val launches = PendingMessageLaunch<Any>(this) { rejected.add(it) }
        val signed = Any()
        launches.replace(signed, requiresOwner = true)
        testScheduler.advanceTimeBy(1_500)
        assertFalse(launches.take(signed, DEVICE_DRAFTS, null))
        assertFalse(launches.take(signed, DEVICE_DRAFTS, "owner"))
        assertFalse(launches.take(signed, "prior", "owner"))
        assertTrue(launches.waitingForOwner)
        assertTrue(launches.take(signed, "owner", "owner"))
        assertFalse(launches.take(signed, "owner", "owner"))
        testScheduler.advanceUntilIdle()
        assertTrue(rejected.isEmpty())
        assertNull(launches.pending)
    }

    @Test
    fun replacedExpiredAndBackgroundedHandoffsAreRejectedWithoutBlockingPublicDrafts() = runTest {
        val rejected = mutableListOf<Any>()
        val launches = PendingMessageLaunch<Any>(this) { rejected.add(it) }
        val first = Any()
        val next = Any()
        val expired = Any()
        val ordinary = Any()
        launches.replace(first, requiresOwner = true)
        launches.replace(next, requiresOwner = true)
        assertFalse(launches.take(first, "owner", "owner"))
        launches.rejectHandoff()
        launches.rejectHandoff()
        launches.replace(expired, requiresOwner = true)
        testScheduler.advanceUntilIdle()
        assertFalse(launches.take(expired, "owner", "owner"))
        launches.replace(ordinary, requiresOwner = false)
        launches.rejectHandoff()
        assertFalse(launches.waitingForOwner)
        assertTrue(launches.take(ordinary, DEVICE_DRAFTS, null))
        assertEquals(listOf(first, next, expired), rejected)
    }

    @Test
    fun passiveNewConversationDismissalRequiresTheLatestMatchingSavedEdit() {
        val blank = NewChatDraft()
        val empty = MessageDraft()
        val draft = NewChatDraft("Alex", phone, "New text")
        val first = MessageDraft(draft.encodeFields())
        val retry = first.copy()
        fun allowed(
            visible: NewChatDraft = draft,
            latest: MessageDraft? = retry,
            saved: MessageDraft? = retry,
            ready: Boolean = true,
            failed: Boolean = false,
            conflict: Boolean = false,
        ) = canLeaveNewChat(visible, latest, saved, ready, failed, conflict)

        assertFalse(allowed(blank, null, null, ready = false))
        assertTrue(allowed(blank, empty, empty))
        assertFalse(allowed(latest = first, saved = null))
        assertFalse(allowed(latest = first, saved = null, failed = true))
        assertFalse(allowed(latest = null, saved = null))
        assertFalse(allowed(saved = first))
        assertFalse(allowed(ready = false))
        assertFalse(allowed(failed = true))
        assertFalse(allowed(conflict = true))
        assertFalse(allowed(draft.copy(phoneNumber = "123")))
        assertFalse(allowed(draft.copy(message = "Edited")))
        val pending = retry.copy(pending = "operation")
        assertFalse(allowed(draft, pending, pending))
        assertTrue(allowed())
    }

    @Test
    fun continueRetiresOnlyTheMatchingSourceAfterTheDestinationIsDurable() {
        val target = DraftIdentity("owner", phone)
        val handoff = NewChatHandoff("owner", 5L, target.target, "Keep this", "form-1")
        assertNull(handoff.forConversation(DraftIdentity("other", phone), 5L))
        assertNull(handoff.forConversation(DraftIdentity("owner", "+14155550111"), 5L))
        assertNull(handoff.forConversation(target, 6L))
        val accepted = requireNotNull(handoff.forConversation(target, 5L))
        val writes = mutableListOf<Pair<DraftIdentity, MessageDraft>>()
        fun observe(saved: MessageDraft) = accepted.retireIfSaved(saved) { id, change -> writes.add(id to change) }

        observe(MessageDraft())
        observe(MessageDraft("Keep this"))
        observe(MessageDraft("Earlier text", revision = "saved"))
        observe(MessageDraft("Keep this", revision = "carrier", pending = "pending"))
        assertTrue(writes.isEmpty())
        observe(MessageDraft("Keep this", revision = "committed"))
        val (source, deletion) = writes.single()
        assertEquals(DraftIdentity("owner", ""), source)
        assertTrue(deletion.empty)
        assertTrue(MessageDraft(revision = "form-1").replaceable(deletion.revision))
        assertFalse(MessageDraft(revision = "form-2").replaceable(deletion.revision))
    }

    @Test
    fun newConversationRetainsAllFieldsAndCancellationRemovesThePayload() {
        val before = NewChatDraft("Alex", phone, "Line one\nLine two")
        val after = decodeNewDraft(before.encodeFields())
        assertEquals(before.recipient, after.recipient)
        assertEquals(before.phoneNumber, after.phoneNumber)
        assertEquals(before.message, after.message)
        assertNotEquals(before.visit, after.visit)
        assertEquals("", NewChatDraft().encodeFields())
        assertNotEquals(DraftIdentity("owner", "").target, DraftIdentity("owner", phone).target)
    }

    @Test
    fun stopDiscardsProviderHistoryAndReusedThreadIdCannotRedirectDraft() {
        val thread = MessageThread(
            "sys-thread-1", "Friend", phone, MessageTransportKind.SMS, 123, "Today", 0,
            messages = listOf(MessageBubble("1", false, "Private", "Today")),
        )
        var rows = listOf(thread, thread.copy(id = "sys-thread-2"))
        val provider = object : SmsSystemProvider by NoOpSmsSystemProvider() {
            override fun permissionsSnapshot() = SmsPermissionsSnapshot(readSms = true)
            override fun readPage(limit: Int, activeThreadId: String?, target: MessageNotice?): MessagePage = MessagePage(rows)
        }
        val store = MessagesStore(provider)
        store.refreshFromSystemTelephony()
        store.openThread(thread.id)
        store.updateComposer("Draft")
        store.suspendSystemRows()
        val stopped = store.uiState.value
        assertTrue(stopped.threads.single().messages.isEmpty())
        assertEquals("", stopped.activeThread?.senderName)
        assertEquals("Draft", stopped.composerText)
        rows = listOf(thread.copy(phoneNumber = "+14155550198"))
        store.refreshFromSystemTelephony()
        assertNull(store.uiState.value.activeThread)
        assertEquals("", store.uiState.value.composerText)
    }

    // spec/app/messages/index.md, "Two numbers are one recipient when all their digits agree, or their last ten where at most one names its country"
    // spec/app/messages/composer.md, "Opening a conversation brings back the draft the phone saved for it"
    // spec/app/messages/composer.md, "A draft that met another one saved meanwhile is settled only by the owner's choice"
    @Test
    fun aReplyFromTheCountryCodeFormKeepsTheOpenConversationAndEachFormKeepsItsOwnDraft() = runTest {
        val sent = MessageBubble("1", true, "Hello", "Today")
        val reply = MessageBubble("2", false, "Hi", "Today")
        val earlier = MessageBubble("0", true, "Before", "Today")
        val people = listOf(
            "4155550199" to phone,
            "07911 123456" to "+447911123456",
            "4155550199, 4155550111" to "+14155550111, $phone",
        )
        for ((typed, international) in people) {
            val thread = MessageThread(
                "sys-thread-1", "Friend", typed, MessageTransportKind.SMS, 123, "Today", 0, messages = listOf(sent),
            )
            var page = MessagePage(listOf(thread))
            val store = MessagesStore(object : SmsSystemProvider by NoOpSmsSystemProvider() {
                override fun permissionsSnapshot() = SmsPermissionsSnapshot(readSms = true)
                override fun readPage(limit: Int, activeThreadId: String?, target: MessageNotice?) = page
            })
            store.refreshFromSystemTelephony()
            store.openThread(thread.id)
            store.updateComposer("Typing")
            val visit = store.uiState.value.conversationVisit
            val answered = thread.copy(phoneNumber = international, messages = listOf(sent, reply))
            page = MessagePage(listOf(answered), more = true, earlier = true)
            repeat(2) { store.refreshFromSystemTelephony() }
            assertEquals(answered.copy(phoneNumber = typed), store.uiState.value.activeThread)
            assertEquals("Typing" to visit, store.uiState.value.run { composerText to conversationVisit })
            page = MessagePage(listOf(answered.copy(messages = listOf(earlier, sent, reply))))
            val before = store.uiState.value
            assertEquals(3, store.loadEarlier(before, EarlierPage.MESSAGES) { true }?.activeThread?.messages?.size)

            store.startOrOpenChat("", typed, "From a link")
            assertEquals("From a link" to visit + 1, store.uiState.value.run { composerText to conversationVisit })

            store.closeThread()
            store.refreshFromSystemTelephony()
            store.startOrOpenChat("", typed, savedDraft = true)
            assertEquals(
                DraftIdentity("owner", typed).target,
                DraftIdentity("owner", requireNotNull(store.uiState.value.activeThread).phoneNumber).target,
            )
        }
    }

    @Test
    fun sameOwnerResumingKeepsEditsToSharedTextWithoutReplayingTheOriginalMessage() {
        val store = MessagesStore()
        store.draftOwnerChanged("owner")
        store.openNewChatWithDraft(message = "Shared")
        store.updateNewChatDraft(NewChatField.MESSAGE, "Shared and edited")
        store.updateNewChatDraft(NewChatField.PHONE_NUMBER, phone)
        val edited = store.uiState.value.newChatDraft
        store.suspendSystemRows()
        store.draftOwnerChanged("owner")
        store.refreshFromSystemTelephony()
        assertEquals(edited, store.uiState.value.newChatDraft)
        assertEquals("Shared and edited", store.uiState.value.newChatDraft?.message)
        store.draftOwnerChanged("other")
        assertNull(store.uiState.value.newChatDraft)
        store.draftOwnerChanged("owner")
        assertNull(store.uiState.value.newChatDraft)
    }

    @Test
    fun bindingsSeparateOwnersAndUseExactRecipientsIncludingGroups() {
        val first = DraftIdentity("a", phone)
        val second = DraftIdentity("b", phone)
        assertNotEquals(first.binding, second.binding)
        assertNotEquals(first.binding, DraftIdentity(DEVICE_DRAFTS, phone).binding)
        assertNotEquals(first.binding, DraftIdentity("a", "5550199").binding)
        assertEquals(first.binding, DraftIdentity("a", "+1 (415) 555-0199").binding)
        assertEquals(
            DraftIdentity("a", "$phone; +14155550198").binding,
            DraftIdentity("a", "+14155550198, $phone").binding,
        )
    }

    @Test
    fun switchingAccountsRemovesDraftEditorLocalRecipientAndLateAcknowledgement() {
        val store = MessagesStore()
        store.draftOwnerChanged("a")
        store.startOrOpenChat("", phone, "private draft")
        val before = store.uiState.value
        store.draftOwnerChanged("b")
        assertNull(store.uiState.value.activeThread)
        assertTrue(store.uiState.value.threads.isEmpty())
        assertEquals("", store.uiState.value.composerText)
        store.startOrOpenChat("", phone, "private draft")
        assertFalse(store.currentDraft(before))
        store.submitted(before)
        assertEquals("private draft", store.uiState.value.composerText)
    }

    @Test
    fun pendingRevisionAllowsOnlyConfirmedClearsAndKeepsFailedDrafts() {
        val plain = MessageDraft(text = "Draft", revision = "1")
        assertTrue(plain.replaceable("1"))
        assertFalse(plain.replaceable(null))
        assertFalse(plain.replaceable("2"))
        val pending = plain.copy(pending = "receipt")
        assertFalse(pending.replaceable("1"))
        assertNull(pending.reconciled("sent"))
        assertNull(pending.reconciled("delivered"))
        assertEquals(plain, pending.reconciled("denied"))
        assertEquals(plain, pending.reconciled("failed"))
        assertEquals(pending, pending.reconciled("submitted"))
        assertEquals(pending, pending.reconciled("unknown"))
        assertEquals(pending, pending.reconciled(null))
    }

    @Test
    fun pictureOrderingRoundTripsAndMalformedCollectionsCannotAllocateUnboundedData() {
        val first = MmsPicture("image/gif", byteArrayOf(1, 2))
        val second = MmsPicture("image/jpeg", byteArrayOf(2, 3, 4))
        val draft = MessageDraft("Text", listOf(first, second))
        val encoded = draft.encodePictures()
        val decoded = MessageDraft.decodePictures(encoded)
        assertEquals(listOf("image/gif", "image/jpeg"), decoded.map { it.mime })
        assertArrayEquals(first.bytes, decoded.first().bytes)
        assertArrayEquals(second.bytes, decoded.last().bytes)
        assertThrows(IllegalArgumentException::class.java) { MessageDraft.decodePictures(encoded + 0.toByte()) }
        assertThrows(IllegalArgumentException::class.java) { MessageDraft.decodePictures(byteArrayOf(0x7f, 0, 0, 0)) }
        assertThrows(IllegalArgumentException::class.java) { MessageDraft(pictures = List(6) { first }).encodePictures() }
    }
}

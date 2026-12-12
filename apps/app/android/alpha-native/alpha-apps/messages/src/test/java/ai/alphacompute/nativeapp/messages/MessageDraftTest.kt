package ai.alphacompute.nativeapp.messages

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

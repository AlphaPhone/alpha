package ai.alphacompute.nativeapp.messages

import ai.eliza.plugins.messages.MmsPdu
import ai.eliza.plugins.messages.ReviewedCarrierJournal
import ai.eliza.plugins.messages.SmsSendJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CarrierSendTest {
    private val first = "+14155550199"
    private val second = "+14155550198"
    private val line = SmsLine(3, "SIM one")

    private class Memory : SmsSendJournal.Storage {
        var state: String? = null
        override fun read(): String? = state
        override fun write(value: String) { state = value }
    }

    @Test
    fun groupPreservesAllAddressesExceptTheConfirmedReceivingNumber() {
        val mine = "+14155550197"
        val group = MmsAddresses(first, listOf(mine, second))
        assertEquals(listOf(first, second), group.conversation(mine))
        assertEquals(listOf(first, mine, second), group.conversation(null))
        assertEquals(listOf(first), MmsAddresses(first, listOf(mine)).conversation(null))
        assertEquals(listOf(first, mine, second), group.conversation("5550197"))
        for (id in listOf(-1, Int.MAX_VALUE)) {
            assertNull(confirmedReceivingNumber(id, { error("No SIM lookup") }, { error("No number lookup") }))
        }
        assertNull(confirmedReceivingNumber(3, { null }, { error("Inactive SIM") }))
        assertNull(confirmedReceivingNumber(3, { -1 }, { error("Unassigned slot") }))
        var slot = 0
        val changed = confirmedReceivingNumber(3, { slot }) {
            slot = 1
            mine
        }
        assertNull(changed)
        assertEquals(listOf(first, mine, second), group.conversation(changed))
        assertEquals(mine, confirmedReceivingNumber(3, { slot }) { id -> mine.takeIf { id == 3 } })
    }

    // spec/app/messages/composer.md, "An addressed send names the exact number, text and SIM before it can send"
    @Test
    fun aMissingOrPlaceholderSubscriptionNeverBecomesAnActualSim() {
        assertNull(mmsLineId(null))
        assertNull(mmsLineId(-1L))
        assertNull(mmsLineId(Int.MAX_VALUE.toLong()))
        assertNull(mmsLineId(1L shl 32))
        assertEquals(0, mmsLineId(0L))
        assertEquals(3, mmsLineId(3L))
        val ambiguous = SmsLines(listOf(SmsLine(Int.MAX_VALUE, "Automatic"), line), line.id, true)
        assertNull(ambiguous.selected(Int.MAX_VALUE))
        assertEquals(line, ambiguous.selected(null))
    }

    @Test
    fun lineChangesRequireAReviewAndNoFallbackToTheFirstSim() {
        val both = listOf(line, SmsLine(4, "SIM two"))
        assertNull(SmsLines(both, null, true).selected(null))
        assertEquals(line, SmsLines(both, null, true).selected(3))
        assertNull(SmsLines(both.drop(1), 4, true).selected(3))
        assertNull(SmsLines(emptyList(), 4, false).selected(3))
        assertEquals(4, SmsLines(emptyList(), 4, false).selected(null)?.id)
        assertNull(SmsLines(emptyList(), Int.MAX_VALUE, false).selected(null))
    }

    @Test
    fun recipientAndPhotoLimitsCannotSilentlyDropAnyoneOrSplitTheMessage() {
        assertNull(CarrierSend.recipients("$first,, $second"))
        assertNull(CarrierSend.recipients("$first; +1 415 555 0199"))
        assertNull(CarrierSend.recipients("$first;unknown"))
        assertTrue(SmsSendGate.sameRecipient("$first, $second", "$second;$first"))
        assertFalse(SmsSendGate.sameRecipient(first, "$first, $second"))
        assertFalse(SmsSendGate.sameRecipient(first, "$first,+14155550200"))
        val recipients = checkNotNull(CarrierSend.recipients("$first; +1 415 555 0198"))
        val group = CarrierSend(recipients, "Group", line, 3)
        assertTrue(group.mms)
        val encoded = MmsPdu.parse(group.encode(10_000))
        assertEquals(recipients, encoded.to)
        assertEquals("Group", MmsPdu.text(encoded))
        val picture = MmsPicture("image/jpeg", byteArrayOf(1, 2, 3))
        val request = CarrierSend(listOf(first), "", line, 3, listOf(picture))
        val pdu = request.encode(10_000)
        assertArrayEquals(picture.bytes, MmsPdu.attachments(MmsPdu.parse(pdu)).single().data)
        assertThrows(IllegalArgumentException::class.java) { request.encode(pdu.size - 1) }
        assertThrows(IllegalArgumentException::class.java) { CarrierSend(listOf(first), "", line, 3, List(6) { picture }).validate() }
        assertThrows(IllegalArgumentException::class.java) { MmsPicture("application/pdf", byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { CarrierSend(listOf(first), "", line, 3).validate() }
    }

    @Test
    fun smsReplaysAfterCrashNeverCallTheRadioAndLateReceiptsRemainBound() {
        val memory = Memory()
        val before = ReviewedCarrierJournal(memory, 2)
        val text = "Draft body"
        val parts = listOf("Draft", " body")
        assertEquals(parts, before.planSms("op", first, text, 3, 200) { parts })
        before.bind("op", 56)
        assertFalse(memory.state.orEmpty().contains(text))
        val after = ReviewedCarrierJournal(memory, 2)
        assertEquals("unknown", after.status("op"))
        assertNull(after.planSms("op", first, text, 3, 210) { error("repeated division") })
        assertThrows(IllegalArgumentException::class.java) { after.planSms("op", second, text, 3, 211) { parts } }
        assertNull(after.result("op", 1, true))
        assertNull(after.result("op", 1, false))
        assertArrayEquals(longArrayOf(56, 2), after.result("op", 0, true))
        assertEquals("sent", after.status("op"))
    }

    @Test
    fun reviewedMmsUsesOneBoundRecordAndRequiresCarrierAcceptance() {
        val memory = Memory()
        val before = ReviewedCarrierJournal(memory, 2)
        val recipients = arrayOf(first, second)
        assertTrue(before.planMms("op", recipients, "Hello", emptyArray(), 3, 100))
        before.bind("op", 34)
        before.returned("op", true)
        val restarted = ReviewedCarrierJournal(memory, 3)
        assertEquals("unknown", restarted.status("op"))
        assertFalse(restarted.planMms("op", recipients, "Hello", emptyArray(), 3, 150))
        assertArrayEquals(longArrayOf(34, 5), restarted.result("op", 0, false))
        assertEquals("failed", restarted.status("op"))
        val confirm = byteArrayOf(0x8c.toByte(), 0x81.toByte(), 0x98.toByte(), 111, 112, 0, 0x92.toByte(), 0x80.toByte())
        assertEquals(true, MmsTransfer.sendConfirmed(true, "op", confirm))
        assertEquals(false, MmsTransfer.sendConfirmed(false, "op", confirm))
        assertNull(MmsTransfer.sendConfirmed(true, "stale", confirm))
        assertNull(MmsTransfer.sendConfirmed(true, "op", confirm.copyOf(5)))
        confirm[7] = 0x81.toByte()
        assertEquals(false, MmsTransfer.sendConfirmed(true, "op", confirm))
    }

    @Test
    fun staleSendCannotClearEditedDraftOrAReopenedConversation() {
        val store = MessagesStore()
        store.startOrOpenChat("", first, "Before")
        val old = store.uiState.value
        assertTrue(store.currentDraft(old))
        store.updateComposer("Changed")
        store.submitted(old)
        assertEquals("Changed", store.uiState.value.composerText)
        store.updateComposer("Before")
        assertFalse(store.currentDraft(old))
        store.startOrOpenChat("", second, "Before")
        assertFalse(store.currentDraft(old))
        store.submitted(store.uiState.value)
        assertEquals("", store.uiState.value.composerText)
    }

    @Test
    fun checkCarrierReceiptRethrowsCancellationWithoutSettingError() = runTest {
        var errorCalled = false
        var threwCancellation = false
        try {
            checkCarrierReceipt(
                operation = "op-cancel",
                currentPending = { "op-cancel" },
                readStatus = { throw CancellationException("collectLatest superseded") },
                settle = { _, _ -> },
                onConfirmed = {},
                onFailed = {},
                onPending = {},
                onError = { errorCalled = true },
            )
        } catch (_: CancellationException) {
            threwCancellation = true
        }
        assertTrue(threwCancellation)
        assertFalse(errorCalled)

        var settleCancelled = false
        try {
            checkCarrierReceipt(
                operation = "op-settle-cancel",
                currentPending = { "op-settle-cancel" },
                readStatus = { "sent" },
                settle = { _, _ -> throw CancellationException("leaving screen") },
                onConfirmed = {},
                onFailed = {},
                onPending = {},
                onError = { errorCalled = true },
            )
        } catch (_: CancellationException) {
            settleCancelled = true
        }
        assertTrue(settleCancelled)
        assertFalse(errorCalled)

        var nonCancelError = false
        checkCarrierReceipt(
            operation = "op-io-error",
            currentPending = { "op-io-error" },
            readStatus = { "sent" },
            settle = { _, _ -> throw IllegalStateException("disk full") },
            onConfirmed = {},
            onFailed = {},
            onPending = {},
            onError = { nonCancelError = true },
        )
        assertTrue(nonCancelError)

        var confirmed = false
        var settledClear: Boolean? = null
        checkCarrierReceipt(
            operation = "op-ok",
            currentPending = { "op-ok" },
            readStatus = { "delivered" },
            settle = { _, clear -> settledClear = clear },
            onConfirmed = { confirmed = true },
            onFailed = {},
            onPending = {},
            onError = { errorCalled = true },
        )
        assertTrue(confirmed)
        assertEquals(true, settledClear)
        assertFalse(errorCalled)
    }

    // spec/app/messages/composer.md, "The phone says how many SIMs it has, and with more than one the owner picks one, which needs SIM access"
    @Test
    fun simSelectorStaysHiddenOnSingleSimAndShowsOnlyWhenChoiceOrSelectionIsNeeded() {
        val singleWithAccess = SmsLines(listOf(SmsLine(2, "SIM 2 · Verizon")), default = 2, hasAccess = true)
        assertFalse(shouldShowInlineSimSelector(singleWithAccess, selectedId = null, linesLoaded = true))
        assertFalse(shouldShowInlineSimSelector(singleWithAccess, selectedId = 2, linesLoaded = true))
        assertFalse(shouldShowAttachmentSimOption(singleWithAccess, selectedId = null, linesLoaded = true))

        // Before initial async subscription load finishes, avoid flashing an unresolved SIM control.
        val unloaded = SmsLines(emptyList(), default = null, hasAccess = false)
        assertFalse(shouldShowInlineSimSelector(unloaded, selectedId = null, linesLoaded = false))
        assertFalse(shouldShowAttachmentSimOption(unloaded, selectedId = null, linesLoaded = false))

        // Without READ_PHONE_STATE but with a valid default SMS line, keep the canvas clean and offer SIM selection in +.
        val defaultOnlyNoAccess = SmsLines(emptyList(), default = 2, hasAccess = false)
        assertFalse(shouldShowInlineSimSelector(defaultOnlyNoAccess, selectedId = null, linesLoaded = true))
        assertTrue(shouldShowAttachmentSimOption(defaultOnlyNoAccess, selectedId = null, linesLoaded = true))

        // Dual-SIM with access must surface the SIM selector cleanly.
        val dualSim = SmsLines(listOf(line, SmsLine(4, "SIM 2 · Verizon")), default = 3, hasAccess = true)
        assertTrue(shouldShowInlineSimSelector(dualSim, selectedId = null, linesLoaded = true))
        assertTrue(shouldShowInlineSimSelector(dualSim, selectedId = 3, linesLoaded = true))
        assertTrue(shouldShowAttachmentSimOption(dualSim, selectedId = 3, linesLoaded = true))

        // When no line resolves (no default or previously selected SIM removed), surface Choose SIM.
        val unresolvedDefault = SmsLines(emptyList(), default = null, hasAccess = false)
        assertTrue(shouldShowInlineSimSelector(unresolvedDefault, selectedId = null, linesLoaded = true))
        assertTrue(shouldShowAttachmentSimOption(unresolvedDefault, selectedId = null, linesLoaded = true))
        assertTrue(shouldShowInlineSimSelector(singleWithAccess, selectedId = 99, linesLoaded = true))
        assertTrue(shouldShowAttachmentSimOption(singleWithAccess, selectedId = 99, linesLoaded = true))
    }
}

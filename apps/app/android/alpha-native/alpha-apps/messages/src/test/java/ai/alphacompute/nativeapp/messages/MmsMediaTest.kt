package ai.alphacompute.nativeapp.messages

import ai.eliza.plugins.messages.MmsPdu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MmsMediaTest {
    private val sender = "+14155550199"
    private val notice = MmsNotification("x", "https://mmsc.example.test/retrieve", sender, 1000L, 1200)

    private fun bytes(vararg values: Int) = values.map(Int::toByte).toByteArray()

    private fun retrieve(sender: String = this.sender, status: Int = 0x80, transaction: String = "x"): ByteArray {
        val from = "$sender/TYPE=PLMN".toByteArray() + 0.toByte()
        val headers = bytes(0x8c, 0x84, 0x98) + transaction.toByteArray() +
            bytes(0, 0x99, status, 0x89, from.size + 1, 0x80) + from
        return headers + bytes(0x84, 0xa3, 2, 1, 5, 0x83) + "Hello".toByteArray() +
            bytes(1, 4, 0x9e, 0xff, 0xd8, 0xff, 0xd9)
    }

    @Test
    fun retrievedPartsRequireCompleteMatchingSuccessfulResponse() {
        val valid = retrieve()
        val message = notice.retrieved(valid)
        assertEquals("Hello", MmsPdu.text(message))
        assertEquals("image/jpeg", MmsPdu.attachments(message).single().contentType)
        for (end in valid.indices) {
            assertThrows(IllegalArgumentException::class.java) { notice.retrieved(valid.copyOf(end)) }
        }
        for (invalid in listOf(
            retrieve(sender = "+14155550190"),
            retrieve(status = 0xc0),
            retrieve(transaction = "stale"),
            MmsPdu.encodeAcknowledge("x"),
            ByteArray(MmsNotification.MAX_BYTES + 1),
        )) assertThrows(IllegalArgumentException::class.java) { notice.retrieved(invalid) }
        val email = retrieve(sender = "pat@example.com")
        assertEquals("pat@example.com", notice.copy(sender = null).retrieved(email).from)
        assertThrows(IllegalArgumentException::class.java) { notice.retrieved(email) }
    }

    @Test
    fun staleReceiveTicketsCannotPromoteAnotherMessage() {
        val key = notice.key(1, 2)
        assertEquals(key, notice.copy().key(1, 2))
        assertNotEquals(key, notice.key(1, 3))
        assertNotEquals(key, notice.key(2, 2))
        assertNotEquals(key, notice.copy(transaction = "other").key(1, 2))
        assertNotEquals(key, notice.copy(sender = null).key(1, 2))
    }

    @Test
    fun boundedDecodeAndMixedTelephonyRows() {
        assertEquals(1, mmsSampleSize(100, 200, 512))
        assertEquals(16, mmsSampleSize(4096, 8192, 512))
        assertThrows(IllegalArgumentException::class.java) { mmsSampleSize(1000, 0, 512) }
        val media = MessageMedia(1L, images = listOf(2L, 3L))
        val row = RawSmsRow("mms-1", "1", sender, "Photo", 100L, 1, false, media)
        val thread = SmsProviderMappers.groupRowsIntoThreads(
            listOf(row, row.copy(id = "1", media = null), row.copy(id = "mms-2", type = 4)), nowEpochMs = 1000L,
        ).single()
        assertEquals(2, thread.unreadCount)
        assertEquals(3, thread.messages.distinctBy { it.id }.size)
        assertEquals(media, thread.messages.first().media)
        assertTrue(thread.messages.last().deliveryLabel.orEmpty().endsWith("MMS"))
    }
}

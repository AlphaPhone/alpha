package ai.alphacompute.nativeapp.messages

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import java.net.URI

/** M-Notification.ind contains a retrieval reference, never a received media body. */
internal data class MmsNotification(
    val transaction: String,
    val location: String,
    val sender: String?,
    val expirySeconds: Long,
    val sizeBytes: Long,
) {
    companion object {
        const val TYPE = 0x82
        const val FROM = 0x89

        fun decode(data: ByteArray, nowSeconds: Long): MmsNotification? {
            if (data.size !in 2..65536) return null
            return runCatching {
                val cursor = MmsCursor(data)
                require(cursor.byte() == 0x8c && cursor.byte() == TYPE)
                var transaction: String? = null
                var location: String? = null
                var sender: String? = null
                var expiry: Long? = null
                var size: Long? = null
                while (cursor.remaining > 0) {
                    when (cursor.byte()) {
                        0x98 -> {
                            require(transaction == null)
                            transaction = cursor.text().also { require(it.length in 1..256) }
                        }
                        0x83 -> {
                            require(location == null)
                            location = cursor.text().also {
                                val url = URI(it)
                                require(it.length <= 4096 && url.scheme in setOf("https", "http"))
                                require(!url.host.isNullOrBlank() && url.userInfo == null)
                            }
                        }
                        0x88 -> {
                            val value = cursor.field()
                            val kind = value.byte()
                            require(kind == 0x80 || kind == 0x81)
                            val seconds = value.integer()
                            expiry = if (kind == 0x81) Math.addExact(nowSeconds, seconds) else seconds
                        }
                        0x8e -> size = cursor.integer()
                        FROM -> {
                            val value = cursor.field()
                            if (value.byte() == 0x80) {
                                val encoded = if (value.peek() <= 31) value.field().apply { integer() } else value
                                val number = encoded.text().substringBefore("/TYPE=")
                                sender = SmsSendGate.destination(number)
                            }
                        }
                        in 0x80..0xff -> cursor.skip()
                        else -> {
                            cursor.text()
                            cursor.skip()
                        }
                    }
                }
                MmsNotification(
                    requireNotNull(transaction), requireNotNull(location), sender,
                    requireNotNull(expiry), requireNotNull(size),
                )
            }.getOrNull()
        }
    }
}

private class MmsCursor(private val data: ByteArray) {
    private var offset = 0
    val remaining get() = data.size - offset
    fun peek(): Int = data[offset].toInt() and 255
    fun byte(): Int = peek().also { offset++ }

    fun text(): String {
        if (peek() == 0x7f) byte()
        val start = offset
        while (byte() != 0) Unit
        return String(data, start, offset - start - 1, Charsets.ISO_8859_1)
    }

    fun integer(): Long {
        val length = byte()
        if (length >= 128) return (length and 127).toLong()
        require(length in 1..8)
        var result = 0L
        repeat(length) { result = (result shl 8) or byte().toLong() }
        require(result >= 0)
        return result
    }

    fun field(): MmsCursor {
        var length = byte()
        if (length == 31) {
            length = 0
            do {
                val next = byte()
                require(length < 65536)
                length = (length shl 7) or (next and 127)
            } while (next >= 128)
        }
        require(length <= remaining)
        val field = MmsCursor(data.copyOfRange(offset, offset + length))
        offset += length
        return field
    }

    fun skip() {
        when (peek()) {
            in 0..31 -> field()
            in 32..127 -> text()
            else -> byte()
        }
    }
}

internal object MmsInbox {
    fun insert(context: Context, notice: MmsNotification, subscription: Int, nowSeconds: Long): Boolean {
        val resolver = context.contentResolver
        val duplicate = resolver.query(
            Telephony.Mms.CONTENT_URI,
            arrayOf(Telephony.Mms._ID),
            "${Telephony.Mms.CONTENT_LOCATION}=? AND ${Telephony.Mms.TRANSACTION_ID}=? AND ${Telephony.Mms.SUBSCRIPTION_ID}=?",
            arrayOf(notice.location, notice.transaction, subscription.toString()),
            null,
        )?.use { it.moveToFirst() } ?: return false
        if (duplicate) return false
        val sender = notice.sender
        val values = ContentValues().apply {
            put(Telephony.Mms.TRANSACTION_ID, notice.transaction)
            put(Telephony.Mms.CONTENT_LOCATION, notice.location)
            put(Telephony.Mms.MESSAGE_TYPE, MmsNotification.TYPE)
            put(Telephony.Mms.MESSAGE_SIZE, notice.sizeBytes)
            put(Telephony.Mms.SUBSCRIPTION_ID, subscription)
            put(Telephony.Mms.DATE, nowSeconds)
            put(Telephony.Mms.EXPIRY, notice.expirySeconds)
            put(Telephony.Mms.READ, 0)
            put(Telephony.Mms.SEEN, 0)
            if (sender != null) put(Telephony.Mms.THREAD_ID, Telephony.Threads.getOrCreateThreadId(context, sender))
        }
        val uri = resolver.insert(Telephony.Mms.Inbox.CONTENT_URI, values) ?: return false
        if (sender != null) {
            val address = ContentValues().apply {
                put(Telephony.Mms.Addr.ADDRESS, sender)
                put(Telephony.Mms.Addr.TYPE, MmsNotification.FROM)
                put(Telephony.Mms.Addr.CHARSET, 106)
            }
            resolver.insert(Uri.parse("content://mms/${uri.lastPathSegment}/addr"), address)
        }
        return true
    }

    fun notices(context: Context): List<RawSmsRow> {
        val rows = mutableListOf<RawSmsRow>()
        val resolver = context.contentResolver
        resolver.query(
            Telephony.Mms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE, Telephony.Mms.READ, Telephony.Mms.EXPIRY),
            "${Telephony.Mms.MESSAGE_TYPE}=?",
            arrayOf(MmsNotification.TYPE.toString()),
            "${Telephony.Mms.DATE} DESC",
        )?.use { cursor ->
            while (rows.size < 200 && cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val thread = cursor.getLong(1)
                val sender = resolver.query(
                    Uri.parse("content://mms/$id/addr"),
                    arrayOf(Telephony.Mms.Addr.ADDRESS),
                    "${Telephony.Mms.Addr.TYPE}=?",
                    arrayOf(MmsNotification.FROM.toString()),
                    null,
                )?.use { if (it.moveToFirst()) it.getString(0) else null }
                val expired = cursor.getLong(4) <= System.currentTimeMillis() / 1000L
                rows += RawSmsRow(
                    id = "mms-$id",
                    threadId = if (thread > 0) thread.toString() else "mms-$id",
                    address = sender.orEmpty(),
                    body = if (expired) "Multimedia message expired" else "Multimedia message · Not downloaded",
                    dateEpochMs = cursor.getLong(2) * 1000L,
                    type = SmsProviderMappers.MESSAGE_TYPE_INBOX,
                    read = cursor.getInt(3) != 0,
                )
            }
        }
        return rows
    }
}

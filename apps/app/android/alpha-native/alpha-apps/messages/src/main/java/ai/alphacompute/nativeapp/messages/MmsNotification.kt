package ai.alphacompute.nativeapp.messages

import ai.eliza.plugins.messages.MmsPdu
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.provider.Telephony
import android.provider.Telephony.Mms
import java.net.URI
import java.security.MessageDigest

data class MessageMedia(
    val rowId: Long,
    val pendingKey: String? = null,
    val images: List<Long> = emptyList(),
    val subscription: Int = -1,
    val sizeBytes: Long = 0,
)

internal data class MmsNotification(
    val transaction: String,
    val location: String,
    val sender: String?,
    val expirySeconds: Long,
    val sizeBytes: Long,
) {
    init {
        require(transaction.length in 1..256 && transaction.all { it in '!'..'~' })
        val url = URI(location)
        require(location.length <= 4096 && url.scheme in setOf("https", "http"))
        require(!url.host.isNullOrBlank() && url.userInfo == null && url.fragment == null)
        require(sizeBytes >= 0 && expirySeconds >= 0)
        require(sender == null || SmsSendGate.destination(sender) == sender)
    }

    fun key(rowId: Long, subscription: Int): String {
        val key = listOf(rowId, subscription, transaction, location, sender, expirySeconds, sizeBytes).joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun retrieved(data: ByteArray): MmsPdu.Message {
        val result = MmsPdu.parse(data)
        require(result.type == RETRIEVED && (result.retrieveStatus == -1 || result.retrieveStatus == MmsPdu.RESPONSE_OK))
        require(result.transactionId == null || result.transactionId == transaction)
        require(result.from == null || sender == null || SmsSendGate.sameRecipient(result.from, sender))
        require(result.from == null || SmsSendGate.destination(result.from) != null)
        require(result.parts.isNotEmpty() && result.parts.any { it.contentType != "application/smil" && it.data.isNotEmpty() })
        return result
    }

    companion object {
        const val TYPE = MmsPdu.NOTIFICATION_IND
        const val RETRIEVED = MmsPdu.RETRIEVE_CONF
        const val FROM = 137
        const val TO = 151
        const val CC = 130
        const val MAX_BYTES = 2 * 1024 * 1024

        fun decode(data: ByteArray, nowSeconds: Long): MmsNotification? {
            if (data.size !in 3..65536) return null
            return runCatching {
                val message = MmsPdu.parse(data)
                require(message.type == TYPE && message.expiry != -1L && message.contentType == null)
                val transaction = requireNotNull(message.transactionId)
                val location = requireNotNull(message.contentLocation)
                val encoded = data.toString(Charsets.ISO_8859_1)
                for ((field, value) in listOf('\u0098' to transaction, '\u0083' to location)) {
                    val offset = encoded.lastIndexOf("$field$value\u0000")
                    if (offset > 2) {
                        val prefix = MmsPdu.parse(data.copyOf(offset))
                        require(if (field == '\u0098') prefix.transactionId == null else prefix.contentLocation == null)
                    }
                }
                val expiry = if (message.expiry < 0) Math.subtractExact(nowSeconds, message.expiry) else message.expiry
                MmsNotification(transaction, location, message.from?.let(SmsSendGate::destination), expiry, message.size)
            }.getOrNull()
        }
    }
}

internal data class MmsAddresses(val sender: String?, val others: List<String>) {
    val group get() = others.distinct().size > 1

    fun conversation(own: String?): List<String> {
        if (!group) return listOfNotNull(sender)
        return (listOfNotNull(sender) + others.filterNot {
            own != null && SmsSendGate.sameRecipient(it, own)
        }).distinct()
    }
}

// A nullable provider column cannot be read with getInt: null would alias a real subscription 0.
internal fun mmsLineId(raw: Long?): Int? =
    raw?.toInt()?.takeIf { it.toLong() == raw && it.isConcreteSmsLine() }

internal object MmsInbox {
    private const val PREVIEW_CHARS = 8192
    val imageTypes = setOf("image/jpeg", "image/png", "image/gif", "image/webp")
    private val mediaColumns = arrayOf(
        Mms._ID, Mms.THREAD_ID, Mms.DATE, Mms.READ, Mms.EXPIRY, Mms.MESSAGE_TYPE, Mms.MESSAGE_BOX,
        Mms.SUBSCRIPTION_ID, Mms.MESSAGE_SIZE, Mms.TRANSACTION_ID, Mms.CONTENT_LOCATION, Mms.SUBJECT,
    )

    @Synchronized
    fun insert(context: Context, notice: MmsNotification, subscription: Int, nowSeconds: Long): MessageNotice? {
        val resolver = context.contentResolver
        val duplicate = resolver.query(
            Mms.CONTENT_URI,
            arrayOf(Mms._ID),
            "${Mms.CONTENT_LOCATION}=? AND ${Mms.TRANSACTION_ID}=? AND ${Mms.SUBSCRIPTION_ID}=?",
            arrayOf(notice.location, notice.transaction, subscription.toString()),
            null,
        )?.use { it.moveToFirst() } ?: return null
        if (duplicate) return null
        val sender = notice.sender
        val values = ContentValues().apply {
            put(Mms.TRANSACTION_ID, notice.transaction)
            put(Mms.CONTENT_LOCATION, notice.location)
            put(Mms.MESSAGE_TYPE, MmsNotification.TYPE)
            put(Mms.MESSAGE_SIZE, notice.sizeBytes)
            put(Mms.SUBSCRIPTION_ID, subscription)
            put(Mms.DATE, nowSeconds)
            put(Mms.EXPIRY, notice.expirySeconds)
            put(Mms.READ, 0)
            put(Mms.SEEN, 0)
            if (sender != null) put(Mms.THREAD_ID, Telephony.Threads.getOrCreateThreadId(context, sender))
        }
        val uri = resolver.insert(Mms.Inbox.CONTENT_URI, values) ?: return null
        if (sender != null) runCatching {
            insertAddress(context, requireNotNull(uri.lastPathSegment).toLong(), sender, MmsNotification.FROM)
        }
        val id = uri.lastPathSegment?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return MessageNotice(true, id, nowSeconds * 1_000L)
    }

    fun insertAddress(context: Context, row: Long, address: String, type: Int): Uri {
        val values = ContentValues().apply {
            put(Mms.Addr.ADDRESS, address)
            put(Mms.Addr.TYPE, type)
            put(Mms.Addr.CHARSET, 106)
            put(Mms.Addr.MSG_ID, row)
        }
        return checkNotNull(context.contentResolver.insert("content://mms/$row/addr".toUri(), values))
    }

    private fun addresses(context: Context, row: Long): MmsAddresses {
        var from: String? = null
        val recipients = mutableListOf<String>()
        context.contentResolver.query(
            "content://mms/$row/addr".toUri(), arrayOf(Mms.Addr.ADDRESS, Mms.Addr.TYPE),
            null, null, null,
        )?.use { cursor ->
            while (recipients.size <= 20 && cursor.moveToNext()) {
                val address = cursor.getString(0) ?: continue
                when (cursor.getInt(1)) {
                    MmsNotification.FROM -> from = address
                    MmsNotification.TO, MmsNotification.CC -> recipients += address
                }
            }
        }
        return MmsAddresses(from, recipients)
    }

    private fun android.database.Cursor.notice(sender: String?) = runCatching {
        MmsNotification(getString(9), getString(10), sender?.let(SmsSendGate::destination), getLong(4), getLong(8))
    }.getOrNull()

    private fun android.database.Cursor.lineId(): Int? =
        mmsLineId(if (isNull(7)) null else getLong(7))

    fun pending(context: Context, media: MessageMedia): MmsNotification? {
        val key = media.pendingKey ?: return null
        return context.contentResolver.query(
            Mms.Inbox.CONTENT_URI, mediaColumns, "${Mms._ID}=? AND ${Mms.MESSAGE_TYPE}=?",
            arrayOf(media.rowId.toString(), MmsNotification.TYPE.toString()), null,
        )?.use {
            if (!it.moveToFirst() || it.lineId() != media.subscription) return null
            val sender = addresses(context, media.rowId).sender
            it.notice(sender)?.takeIf { notice -> notice.key(media.rowId, media.subscription) == key }
        }
    }

    fun notices(context: Context, query: MessageQuery): List<RawSmsRow> {
        val rows = mutableListOf<RawSmsRow>()
        val ownNumbers = mutableMapOf<Int, String?>()
        val resolver = context.contentResolver
        checkNotNull(resolver.query(
            Mms.CONTENT_URI, mediaColumns,
            "${Mms.MESSAGE_TYPE} IN (?,?,?) AND ${Mms.MESSAGE_BOX} IN (1,2,4,5)" + query.clause,
            arrayOf(MmsNotification.TYPE.toString(), MmsNotification.RETRIEVED.toString(), MmsPdu.SEND_REQ.toString()) + query.args,
            "date DESC, _id DESC",
        )).use { cursor ->
            while (rows.size < query.limit && cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val thread = cursor.getLong(1)
                val box = cursor.getInt(6)
                val subscription = cursor.lineId() ?: -1
                val participants = addresses(context, id)
                val group = participants.group && box == Mms.MESSAGE_BOX_INBOX
                if (group && subscription >= 0 && subscription !in ownNumbers) {
                    ownNumbers[subscription] = SmsSubscriptions.ownNumber(context, subscription)
                }
                val address = when {
                    box != Mms.MESSAGE_BOX_INBOX -> participants.others.joinToString(", ")
                    group -> participants.conversation(ownNumbers[subscription]).joinToString(", ")
                    else -> participants.sender.orEmpty()
                }
                var media = MessageMedia(id, subscription = subscription, sizeBytes = cursor.getLong(8))
                val body = if (cursor.getInt(5) == MmsNotification.TYPE) {
                    val notice = cursor.notice(address)
                    when {
                        notice == null -> "Invalid multimedia message"
                        notice.expirySeconds <= System.currentTimeMillis() / 1000L -> "Multimedia message expired"
                        notice.sizeBytes > MmsNotification.MAX_BYTES -> "Multimedia message is too large"
                        subscription < 0 -> "Multimedia message · SIM unavailable"
                        else -> {
                            val key = notice.key(id, subscription)
                            media = media.copy(pendingKey = key)
                            MmsTransfer.status(context, key)
                        }
                    }
                } else {
                    val images = mutableListOf<Long>()
                    val text = mutableListOf<String>()
                    cursor.getString(11)?.takeIf { it.isNotBlank() }?.let(text::add)
                    resolver.query(
                        "content://mms/$id/part".toUri(), arrayOf(Mms.Part._ID, Mms.Part.CONTENT_TYPE, Mms.Part.TEXT),
                        null, null, Mms.Part.SEQ,
                    )?.use { parts ->
                        while (parts.position < 31 && parts.moveToNext()) {
                            when (parts.getString(1)) {
                                "text/plain" -> parts.getString(2)?.take(PREVIEW_CHARS)?.let(text::add)
                                in imageTypes -> images += parts.getLong(0)
                                "application/smil" -> Unit
                                else -> text += "Unsupported attachment"
                            }
                        }
                    }
                    media = media.copy(images = images)
                    text.joinToString("\n").take(PREVIEW_CHARS).ifBlank {
                        if (images.isEmpty()) "Multimedia message" else if (images.size == 1) "Photo" else "${images.size} photos"
                    }
                }
                rows += RawSmsRow(
                    id = "mms-$id",
                    threadId = if (thread > 0) thread.toString() else "mms-$id",
                    address = address,
                    body = if (group) "From ${participants.sender ?: "unknown"} · $body" else body,
                    dateEpochMs = cursor.getLong(2) * 1000L,
                    type = box,
                    read = cursor.getInt(3) != 0,
                    media = media,
                )
            }
        }
        return rows
    }
}

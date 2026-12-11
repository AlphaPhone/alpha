package ai.alphacompute.nativeapp.messages

import ai.eliza.plugins.messages.MmsPdu
import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.provider.Telephony.Mms
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

internal object MmsTransfer {
    private const val DOWNLOAD = "download"
    private const val RECEIPT = "receipt"
    private const val TIMEOUT = 5 * 60 * 1000L
    private const val MAX_AGE = 60 * 60 * 1000L

    private fun directory(context: Context) = File(context.cacheDir, "mms")
    private fun marker(context: Context, key: String) = File(directory(context), "$key.state")
    private fun file(context: Context, nonce: String) = File(directory(context), "$nonce.pdu")
    private fun contentUri(context: Context, file: File) =
        FileProvider.getUriForFile(context, "${context.packageName}.mms", file)

    private fun cleanup(context: Context, file: File) {
        runCatching {
            context.revokeUriPermission(
                contentUri(context, file), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        file.delete()
    }

    private fun transferFile(context: Context, nonce: String): File {
        val directory = directory(context)
        check(directory.isDirectory || directory.mkdirs())
        val cutoff = System.currentTimeMillis() - MAX_AGE
        directory.listFiles()?.forEach { if (it.lastModified() < cutoff) cleanup(context, it) }
        return file(context, nonce).also { check(it.createNewFile()) }
    }

    private fun recent(file: File): Boolean = System.currentTimeMillis() - file.lastModified() in 0L..TIMEOUT

    fun status(context: Context, key: String): String {
        val state = marker(context, key)
        return when {
            !state.exists() -> "Multimedia message · Not downloaded"
            state.length() == 0L -> "Download failed · Check your SIM or network"
            !recent(state) -> "Download timed out"
            else -> "Downloading multimedia message…"
        }
    }

    @Suppress("DEPRECATION")
    fun manager(context: Context, subscription: Int): SmsManager {
        require(SubscriptionManager.isValidSubscriptionId(subscription))
        check(isDefaultSmsApp(context) && context.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED)
        return if (Build.VERSION.SDK_INT >= 31) {
            requireNotNull(context.getSystemService(SmsManager::class.java)).createForSubscriptionId(subscription)
        } else {
            SmsManager.getSmsManagerForSubscriptionId(subscription)
        }
    }

    private fun callback(context: Context, action: String, nonce: String, media: MessageMedia? = null): PendingIntent {
        val intent = Intent(context, MmsTransferReceiver::class.java)
            .setAction(action)
            .setData(Uri.fromParts("alpha-mms", nonce, null))
            .putExtra("row", media?.rowId ?: -1L)
            .putExtra("key", media?.pendingKey)
            .putExtra("subscription", media?.subscription ?: -1)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
    }

    @Synchronized
    fun download(context: Context, media: MessageMedia) {
        val key = requireNotNull(media.pendingKey)
        val notice = requireNotNull(MmsInbox.pending(context, media))
        require(notice.sizeBytes <= MmsNotification.MAX_BYTES && notice.expirySeconds > System.currentTimeMillis() / 1000L)
        val manager = manager(context, media.subscription)
        val state = marker(context, key)
        if (state.length() > 0 && recent(state)) return
        val nonce = UUID.randomUUID().toString()
        val target = transferFile(context, nonce)
        try {
            state.writeText(nonce)
            manager.downloadMultimediaMessage(
                context, notice.location, contentUri(context, target), null, callback(context, DOWNLOAD, nonce, media),
            )
        } catch (error: Exception) {
            cleanup(context, target)
            state.delete()
            throw error
        } finally {
            SmsStoreChangeBus.notifyChanged()
        }
    }

    private fun acknowledge(context: Context, subscription: Int, transaction: String) {
        val manager = manager(context, subscription)
        val nonce = UUID.randomUUID().toString()
        val source = transferFile(context, nonce)
        runCatching {
            source.writeBytes(MmsPdu.encodeNotifyResponse(transaction, MmsPdu.STATUS_RETRIEVED))
            manager.sendMultimediaMessage(context, contentUri(context, source), null, null, callback(context, RECEIPT, nonce))
        }.onFailure { cleanup(context, source) }
    }

    @Synchronized
    fun complete(context: Context, intent: Intent, success: Boolean) {
        val nonce = intent.data?.schemeSpecificPart ?: return
        if (intent.data?.scheme != "alpha-mms" || runCatching { UUID.fromString(nonce).toString() }.getOrNull() != nonce) return
        val target = file(context, nonce)
        try {
            if (intent.action != DOWNLOAD) return
            val key = intent.getStringExtra("key")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: return
            val media = MessageMedia(intent.getLongExtra("row", -1), key, subscription = intent.getIntExtra("subscription", -1))
            val state = marker(context, key)
            if (!state.exists() || state.readText() != nonce) return
            runCatching {
                check(success && isDefaultSmsApp(context))
                val notice = requireNotNull(MmsInbox.pending(context, media))
                require(target.length() in 1..MmsNotification.MAX_BYTES.toLong())
                val result = notice.retrieved(target.readBytes())
                promote(context, media, notice, result)
                state.delete()
                runCatching { acknowledge(context, media.subscription, notice.transaction) }
            }.onFailure { state.writeText("") }
        } finally {
            cleanup(context, target)
            SmsStoreChangeBus.notifyChanged()
        }
    }

    private fun promote(context: Context, media: MessageMedia, notice: MmsNotification, message: MmsPdu.Message) {
        val row = media.rowId
        val resolver = context.contentResolver
        val sender = notice.sender ?: message.from?.let(SmsSendGate::destination)
        val values = ContentValues().apply {
            put(Mms.MESSAGE_TYPE, MmsNotification.RETRIEVED)
            put(Mms.MMS_VERSION, if (message.version < 0) MmsPdu.VERSION_1_2 else message.version)
            put(Mms.CONTENT_TYPE, message.contentType)
            put(Mms.TEXT_ONLY, if (MmsPdu.attachments(message).isEmpty()) 1 else 0)
            if (message.date > 0L) put(Mms.DATE_SENT, message.date)
            message.subject?.let { put(Mms.SUBJECT, it.take(1024)); put(Mms.SUBJECT_CHARSET, 106) }
            message.messageId?.let { put(Mms.MESSAGE_ID, it.take(256)) }
            if (notice.sender == null && sender != null) put(Mms.THREAD_ID, Telephony.Threads.getOrCreateThreadId(context, sender))
        }
        val written = mutableListOf<Uri>()
        try {
            storeParts(context, row, message.parts, written)
            if (notice.sender == null && sender != null) MmsInbox.insertAddress(context, row, sender, MmsNotification.FROM)
            message.to.forEach { MmsInbox.insertAddress(context, row, it, MmsNotification.TO) }
            message.cc.forEach { MmsInbox.insertAddress(context, row, it, MmsNotification.CC) }
            val updated = resolver.update(
                Mms.CONTENT_URI, values,
                "${Mms._ID}=? AND ${Mms.MESSAGE_TYPE}=? AND ${Mms.TRANSACTION_ID}=? AND ${Mms.CONTENT_LOCATION}=? AND ${Mms.SUBSCRIPTION_ID}=?",
                arrayOf(row.toString(), MmsNotification.TYPE.toString(), notice.transaction, notice.location, media.subscription.toString()),
            )
            check(updated == 1)
        } catch (error: Exception) {
            written.forEach { runCatching { resolver.delete(it, null, null) } }
            throw error
        }
    }

    private fun storeParts(context: Context, row: Long, parts: List<MmsPdu.Part>, written: MutableList<Uri>) {
        val resolver = context.contentResolver
        parts.forEachIndexed { index, part ->
            val text = part.isText() || part.contentType == "application/smil"
            val mime = part.contentType.takeIf { it.matches(Regex("[a-z0-9.+-]{1,32}/[a-z0-9.+-]{1,64}")) }
                ?: "application/octet-stream"
            val values = ContentValues().apply {
                put(Mms.Part.MSG_ID, row)
                put(Mms.Part.SEQ, index)
                put(Mms.Part.CONTENT_TYPE, mime)
                if (text) {
                    require(part.data.size <= 65536)
                    put(Mms.Part.CHARSET, 106)
                    put(Mms.Part.TEXT, part.text())
                }
                part.contentId?.let { put(Mms.Part.CONTENT_ID, it.take(256)) }
                part.location?.let { put(Mms.Part.CONTENT_LOCATION, it.take(256)) }
            }
            val uri = checkNotNull(resolver.insert(Uri.parse("content://mms/$row/part"), values))
            written += uri
            if (!text) checkNotNull(resolver.openOutputStream(uri)).use { it.write(part.data) }
        }
    }
}

class MmsTransferReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ok = resultCode == Activity.RESULT_OK
        persistAsync { MmsTransfer.complete(context.applicationContext, intent, ok) }
    }
}

package ai.alphacompute.nativeapp.messages

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.net.toUri
import android.provider.Telephony

/** A part acknowledgement belongs to a specific outbox row and creation time. */
internal data class SmsSendReceipt(
    val rowId: Long,
    val createdMs: Long,
    val partCount: Int,
    val operation: String? = null,
) {
    fun callbacks(context: Context): ArrayList<PendingIntent> = (0 until partCount).mapTo(ArrayList()) { index ->
        val intent = Intent(context, SmsPartSentReceiver::class.java).apply {
            data = "alpha-sms://sent/$rowId/$createdMs/$partCount/$index".toUri().buildUpon()
                .appendQueryParameter("operation", operation.orEmpty()).build()
        }
        PendingIntent.getBroadcast(context, index, intent, PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun nextType(reported: Set<Int>, success: Boolean): Int = when {
        !success -> SmsProviderMappers.MESSAGE_TYPE_FAILED
        partCount > 0 && reported.size == partCount && reported.all { it in 0 until partCount } ->
            SmsProviderMappers.MESSAGE_TYPE_SENT
        else -> SmsProviderMappers.MESSAGE_TYPE_OUTBOX
    }

    fun record(context: Context, index: Int, success: Boolean) {
        if (index !in 0 until partCount) return
        if (operation != null) {
            val settled = CarrierJournal.open(context).result(operation, index, success) ?: return
            if (settled.first() == rowId && isDefaultSmsApp(context)) updateRow(context, settled[1].toInt())
            return
        }
        if (!isDefaultSmsApp(context)) return
        val prefs = context.getSharedPreferences("sms_parts", Context.MODE_PRIVATE)
        val key = "$rowId:$createdMs"
        val reported = prefs.getStringSet(key, emptySet()).orEmpty() + index.toString()
        val type = nextType(reported.mapNotNullTo(mutableSetOf(), String::toIntOrNull), success)
        if (type == SmsProviderMappers.MESSAGE_TYPE_OUTBOX) {
            prefs.edit { putStringSet(key, reported) }
            return
        }
        if (updateRow(context, type)) prefs.edit { remove(key) }
    }

    private fun updateRow(context: Context, type: Int): Boolean {
        val updated = runCatching {
            context.contentResolver.update(
                Telephony.Sms.CONTENT_URI,
                ContentValues().apply { put(Telephony.Sms.TYPE, type) },
                "${Telephony.Sms._ID}=? AND ${Telephony.Sms.DATE}=? AND ${Telephony.Sms.TYPE}=? AND ${Telephony.Sms.CREATOR}=?",
                arrayOf(rowId.toString(), createdMs.toString(), SmsProviderMappers.MESSAGE_TYPE_OUTBOX.toString(), context.packageName),
            )
        }.getOrNull() ?: return false
        if (updated > 0) SmsStoreChangeBus.notifyChanged()
        return true
    }
}

class SmsPartSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        if (uri.scheme != "alpha-sms" || uri.host != "sent" || uri.pathSegments.size != 4) return
        val (id, timestamp, parts, index) = uri.pathSegments
        val receipt = SmsSendReceipt(
            id.toLongOrNull() ?: return,
            timestamp.toLongOrNull() ?: return,
            parts.toIntOrNull() ?: return,
            uri.getQueryParameter("operation")?.takeIf { it.isNotEmpty() },
        )
        val part = index.toIntOrNull() ?: return
        val success = resultCode == Activity.RESULT_OK
        persistAsync { receipt.record(context.applicationContext, part, success) }
    }
}

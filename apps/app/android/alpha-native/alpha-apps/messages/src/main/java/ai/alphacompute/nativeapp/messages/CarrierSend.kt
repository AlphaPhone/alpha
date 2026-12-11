package ai.alphacompute.nativeapp.messages

import ai.eliza.plugins.messages.MmsPdu
import ai.eliza.plugins.messages.ReviewedCarrierJournal
import ai.eliza.plugins.messages.SmsSendJournal
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telephony.SmsManager
import java.security.MessageDigest
import java.util.UUID

internal class MmsPicture(val mime: String, val bytes: ByteArray) {
    init {
        require(mime in SmsSendJournal.MMS_TYPES && bytes.size in 1..SmsSendJournal.MAX_MMS_BYTES)
    }

    fun descriptor(index: Int) = SmsSendJournal.Attachment(
        mime, "photo$index.${mime.substringAfter('/')}",
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        bytes.size,
    )
}

internal class CarrierSend(
    val recipients: List<String>,
    val text: String,
    val line: SmsLine,
    val selectedId: Int?,
    val pictures: List<MmsPicture> = emptyList(),
    val operation: String = UUID.randomUUID().toString(),
) {
    val mms get() = recipients.size > 1 || pictures.isNotEmpty()
    private val addresses = recipients.toTypedArray()
    val attachments by lazy { pictures.mapIndexed { i, picture -> picture.descriptor(i) }.toTypedArray() }

    fun validate() {
        require(recipients.all { SmsSendGate.destination(it) == it })
        if (mms) SmsSendJournal.validateMms(operation, addresses, text, attachments, line.id)
        else SmsSendJournal.validate(operation, addresses, text, line.id)
    }

    fun parts(): List<MmsPdu.Part> = buildList {
        if (text.isNotEmpty()) add(MmsPdu.Part.text(text, "message.txt"))
        pictures.forEachIndexed { index, picture ->
            val attachment = attachments[index]
            add(MmsPdu.Part(attachment.contentType, null, attachment.name, "<${attachment.name}>", attachment.name, picture.bytes))
        }
    }

    fun encode(maxBytes: Int): ByteArray {
        validate()
        require(mms)
        return MmsPdu.encodeSendRequest(operation, recipients, null, parts()).also {
            require(it.size <= minOf(maxBytes, SmsSendJournal.MAX_MMS_BYTES))
        }
    }

    fun send(context: Context, userConfirmed: Boolean, stillCurrent: () -> Boolean): SmsDispatchOutcome {
        if (!userConfirmed || !stillCurrent()) return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
        if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return SmsDispatchOutcome.BLOCKED_NO_PERMISSION
        }
        if (runCatching { validate() }.isFailure) return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
        return runCatching {
            if (SmsSubscriptions.read(context).selected(selectedId)?.id != line.id) return SmsDispatchOutcome.BLOCKED_SIM
            if (!SmsSubscriptions.callClear(context)) return SmsDispatchOutcome.BLOCKED_CALL
            val manager = SmsSubscriptions.manager(context, line.id)
            val journal = CarrierJournal.open(context)
            if (journal.status(operation) != null) return SmsDispatchOutcome.UNKNOWN
            val now = System.currentTimeMillis()
            val ready = {
                stillCurrent() && SmsSubscriptions.callClear(context) &&
                    SmsSubscriptions.read(context).selected(selectedId)?.id == line.id
            }
            if (mms) {
                if (!isDefaultSmsApp(context)) return SmsDispatchOutcome.BLOCKED_NO_PERMISSION
                val config = manager.carrierConfigValues
                if (!config.getBoolean(SmsManager.MMS_CONFIG_MMS_ENABLED, true) ||
                    recipients.size > config.getInt(SmsManager.MMS_CONFIG_RECIPIENT_LIMIT, SmsSendJournal.MAX_MMS_RECIPIENTS) ||
                    (recipients.size > 1 && !config.getBoolean(SmsManager.MMS_CONFIG_GROUP_MMS_ENABLED, true))
                ) return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
                val pdu = encode(config.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, SmsSendJournal.MAX_MMS_BYTES))
                if (!journal.planMms(operation, addresses, text, attachments, line.id, now)) return SmsDispatchOutcome.UNKNOWN
                MmsTransfer.send(context, manager, this, pdu, journal, now, ready)
            } else {
                val parts = journal.planSms(operation, recipients.single(), text, line.id, now) { manager.divideMessage(text) }
                    ?: return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
                sendSms(context, manager, journal, now, ArrayList(parts), ready)
            }
        }.getOrDefault(SmsDispatchOutcome.FAILED_CARRIER_ERROR)
    }

    private fun sendSms(
        context: Context, manager: SmsManager, journal: ReviewedCarrierJournal, now: Long,
        parts: ArrayList<String>, ready: () -> Boolean,
    ): SmsDispatchOutcome {
        val destination = recipients.single()
        var row = 0L
        var attempted = false
        try {
            val persist = isDefaultSmsApp(context)
            if (persist) {
                val values = requireNotNull(SmsPersistencePlanner.buildSentRecord(destination, text, now))
                    .copy(type = SmsProviderMappers.MESSAGE_TYPE_OUTBOX).toContentValues()
                values.put(Telephony.Sms.SUBSCRIPTION_ID, line.id)
                val uri = checkNotNull(context.contentResolver.insert(Telephony.Sms.Outbox.CONTENT_URI, values))
                row = checkNotNull(uri.lastPathSegment).toLong()
                journal.bind(operation, row)
            }
            val callbacks = SmsSendReceipt(row, now, parts.size, operation).callbacks(context)
            check(ready() && persist == isDefaultSmsApp(context))
            attempted = true
            if (parts.size > 1) manager.sendMultipartTextMessage(destination, null, parts, callbacks, null)
            else manager.sendTextMessage(destination, null, text, callbacks.single(), null)
            journal.returned(operation, true)
            return SmsDispatchOutcome.SUBMITTED_TO_CARRIER
        } catch (error: Exception) {
            if (attempted) {
                runCatching { journal.returned(operation, false) }
                return SmsDispatchOutcome.UNKNOWN
            }
            if (row > 0) runCatching {
                context.contentResolver.delete(
                    Telephony.Sms.CONTENT_URI,
                    "${Telephony.Sms._ID}=? AND ${Telephony.Sms.TYPE}=? AND ${Telephony.Sms.CREATOR}=? AND ${Telephony.Sms.DATE}=?",
                    arrayOf(row.toString(), SmsProviderMappers.MESSAGE_TYPE_OUTBOX.toString(), context.packageName, now.toString()),
                )
            }
            journal.denied(operation)
            return SmsDispatchOutcome.FAILED_CARRIER_ERROR
        }
    }

    companion object {
        fun recipients(value: String): List<String>? {
            if (value.length !in 1..512) return null
            val values = value.split(',', ';').map { SmsSendGate.destination(it) ?: return null }
            return values.takeIf { it.size <= SmsSendJournal.MAX_MMS_RECIPIENTS && it.distinct().size == it.size }
        }
    }
}

package ai.alphacompute.nativeapp.messages

import android.Manifest
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Pure-Kotlin SMS cursor row representation so Telephony.Sms mapping is 100% JVM unit-testable.
 */
data class RawSmsRow(
    val id: String,
    val threadId: String,
    val address: String,
    val body: String,
    val dateEpochMs: Long,
    val type: Int,
    val read: Boolean,
)

data class SmsPermissionsSnapshot(
    val readSms: Boolean = false,
    val sendSms: Boolean = false,
    val readContacts: Boolean = false,
)

enum class SmsSendGateDecision {
    ALLOW_CARRIER_SEND,
    BLOCKED_NON_USER_INITIATED,
    BLOCKED_NO_PERMISSION,
    BLOCKED_INVALID_INPUT,
}

enum class SmsDispatchOutcome {
    SENT_VIA_CARRIER,
    SAVED_LOCAL_ONLY,
    FAILED_CARRIER_ERROR,
    BLOCKED_SAFETY_GATE,
}

/**
 * Non-bypassable safety gate ensuring `SmsManager.sendTextMessage()` NEVER executes automatically
 * and ONLY fires on an explicit user tap with `SEND_SMS` granted and valid recipient/body.
 */
object SmsSendGate {
    fun evaluate(
        userInitiatedTap: Boolean,
        hasSendSmsPermission: Boolean,
        destinationAddress: String,
        body: String,
    ): SmsSendGateDecision {
        if (!userInitiatedTap) return SmsSendGateDecision.BLOCKED_NON_USER_INITIATED
        val dialable = destinationAddress.filter { it.isDigit() || it == '+' }
        if (dialable.length < 3 || body.trim().isEmpty()) {
            return SmsSendGateDecision.BLOCKED_INVALID_INPUT
        }
        if (!hasSendSmsPermission) return SmsSendGateDecision.BLOCKED_NO_PERMISSION
        return SmsSendGateDecision.ALLOW_CARRIER_SEND
    }
}

/**
 * Pure-Kotlin mapper from Android `Telephony.Sms` rows into sorted [MessageThread] models
 * with fail-closed OTP/2FA classification.
 */
object SmsProviderMappers {
    const val MESSAGE_TYPE_INBOX = 1
    const val MESSAGE_TYPE_SENT = 2
    const val MESSAGE_TYPE_OUTBOX = 4

    fun groupRowsIntoThreads(
        rows: List<RawSmsRow>,
        resolveContactName: (String) -> String? = { null },
        nowEpochMs: Long,
    ): List<MessageThread> {
        val todayStart = startOfDayEpochMs(nowEpochMs)
        val yesterdayStart = todayStart - 86_400_000L
        val timeFmt = SimpleDateFormat("h:mm a", Locale.US)
        val dayFmt = SimpleDateFormat("EEE", Locale.US)
        val dateFmt = SimpleDateFormat("MMM d", Locale.US)

        return rows
            .filter { it.address.isNotBlank() || it.body.isNotBlank() }
            .groupBy { it.threadId.ifBlank { it.address.trim() } }
            .map { (threadId, threadRows) ->
                val ordered = threadRows.sortedBy { it.dateEpochMs }
                val latest = ordered.last()
                val address = latest.address.trim().ifBlank { "Unknown" }
                val displayName = resolveContactName(address)?.takeIf { it.isNotBlank() } ?: address
                val unreadCount = ordered.count { it.type == MESSAGE_TYPE_INBOX && !it.read }
                val bubbles = ordered.map { row ->
                    val fromMe = row.type == MESSAGE_TYPE_SENT || row.type == MESSAGE_TYPE_OUTBOX
                    val dateGroup = when {
                        row.dateEpochMs >= todayStart -> "Today"
                        row.dateEpochMs >= yesterdayStart -> "Yesterday"
                        else -> dateFmt.format(Date(row.dateEpochMs))
                    }
                    MessageBubble(
                        id = "sms-${row.id}",
                        fromMe = fromMe,
                        body = row.body,
                        timeLabel = timeFmt.format(Date(row.dateEpochMs)),
                        dateGroup = dateGroup,
                        deliveryLabel = if (fromMe) "Sent · SMS" else null,
                        timestampEpochMs = row.dateEpochMs,
                    )
                }
                val threadTimeLabel = when {
                    latest.dateEpochMs >= todayStart -> timeFmt.format(Date(latest.dateEpochMs))
                    latest.dateEpochMs >= yesterdayStart -> "Yesterday"
                    else -> dayFmt.format(Date(latest.dateEpochMs))
                }
                val provisional = MessageThread(
                    id = "sys-thread-$threadId",
                    senderName = displayName,
                    phoneNumber = address,
                    transport = MessageTransportKind.SMS,
                    lastUpdatedEpochSec = latest.dateEpochMs / 1_000L,
                    timeLabel = threadTimeLabel,
                    unreadCount = unreadCount,
                    isVerificationOtp = false,
                    messages = bubbles,
                )
                provisional.copy(
                    isVerificationOtp = MessagesOrganizer.looksLikeSensitiveOtp(provisional),
                )
            }
            .let { MessagesOrganizer.sortThreads(it) }
    }

    private fun startOfDayEpochMs(epochMs: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = epochMs
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

interface SmsSystemProvider {
    fun permissionsSnapshot(): SmsPermissionsSnapshot
    fun readSystemThreads(): List<MessageThread>?
    fun resolveContactName(address: String): String? = null
    fun markThreadRead(threadId: String): Boolean = false
    fun sendUserInitiatedSms(
        destinationAddress: String,
        body: String,
        userInitiatedTap: Boolean,
    ): SmsDispatchOutcome
}

class NoOpSmsSystemProvider : SmsSystemProvider {
    override fun permissionsSnapshot(): SmsPermissionsSnapshot = SmsPermissionsSnapshot()
    override fun readSystemThreads(): List<MessageThread>? = null
    override fun sendUserInitiatedSms(
        destinationAddress: String,
        body: String,
        userInitiatedTap: Boolean,
    ): SmsDispatchOutcome {
        return if (userInitiatedTap) SmsDispatchOutcome.SAVED_LOCAL_ONLY else SmsDispatchOutcome.BLOCKED_SAFETY_GATE
    }
}

/**
 * Production Android `Telephony.Sms` reader + strictly user-gated `SmsManager.sendTextMessage()` sender.
 */
class AndroidSmsSystemProvider(private val context: Context) : SmsSystemProvider {
    private val appContext = context.applicationContext

    override fun permissionsSnapshot(): SmsPermissionsSnapshot = SmsPermissionsSnapshot(
        readSms = isGranted(Manifest.permission.READ_SMS),
        sendSms = isGranted(Manifest.permission.SEND_SMS),
        readContacts = isGranted(Manifest.permission.READ_CONTACTS),
    )

    override fun readSystemThreads(): List<MessageThread>? {
        if (!isGranted(Manifest.permission.READ_SMS)) return null
        val rows = mutableListOf<RawSmsRow>()
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ,
        )
        runCatching {
            appContext.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val threadIdx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
                val readIdx = cursor.getColumnIndex(Telephony.Sms.READ)
                var count = 0
                while (cursor.moveToNext() && count < 200) {
                    count += 1
                    rows += RawSmsRow(
                        id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else count.toString(),
                        threadId = if (threadIdx >= 0) cursor.getString(threadIdx).orEmpty() else "",
                        address = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else "",
                        body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else "",
                        dateEpochMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis(),
                        type = if (typeIdx >= 0) cursor.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX,
                        read = readIdx >= 0 && cursor.getInt(readIdx) == 1,
                    )
                }
            }
        }
        val nameCache = HashMap<String, String?>()
        return SmsProviderMappers.groupRowsIntoThreads(
            rows = rows,
            resolveContactName = { address ->
                nameCache.getOrPut(address) { resolveContactName(address) }
            },
            nowEpochMs = System.currentTimeMillis(),
        )
    }

    override fun sendUserInitiatedSms(
        destinationAddress: String,
        body: String,
        userInitiatedTap: Boolean,
    ): SmsDispatchOutcome {
        val decision = SmsSendGate.evaluate(
            userInitiatedTap = userInitiatedTap,
            hasSendSmsPermission = isGranted(Manifest.permission.SEND_SMS),
            destinationAddress = destinationAddress,
            body = body,
        )
        return when (decision) {
            SmsSendGateDecision.BLOCKED_NON_USER_INITIATED,
            SmsSendGateDecision.BLOCKED_INVALID_INPUT,
            -> SmsDispatchOutcome.BLOCKED_SAFETY_GATE

            SmsSendGateDecision.BLOCKED_NO_PERMISSION -> SmsDispatchOutcome.SAVED_LOCAL_ONLY

            SmsSendGateDecision.ALLOW_CARRIER_SEND -> {
                val dialable = destinationAddress.filter { it.isDigit() || it == '+' }
                val dispatched = runCatching {
                    val manager = resolveSmsManager() ?: return@runCatching false
                    val parts = manager.divideMessage(body.trim())
                    if (parts.size > 1) {
                        manager.sendMultipartTextMessage(dialable, null, parts, null, null)
                    } else {
                        manager.sendTextMessage(dialable, null, body.trim(), null, null)
                    }
                    true
                }.getOrDefault(false)
                if (dispatched) SmsDispatchOutcome.SENT_VIA_CARRIER else SmsDispatchOutcome.FAILED_CARRIER_ERROR
            }
        }
    }

    override fun markThreadRead(threadId: String): Boolean {
        val rawThreadId = threadId.removePrefix("sys-thread-").takeIf { it.isNotBlank() && it.all(Char::isDigit) }
            ?: return false
        val isDefaultSms = runCatching {
            Telephony.Sms.getDefaultSmsPackage(appContext) == appContext.packageName
        }.getOrDefault(false)
        if (!isDefaultSms) return false
        val values = ContentValues().apply {
            put(Telephony.Sms.READ, 1)
        }
        return runCatching {
            appContext.contentResolver.update(
                Telephony.Sms.CONTENT_URI,
                values,
                "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.READ} = 0",
                arrayOf(rawThreadId),
            ) > 0
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun resolveSmsManager(): SmsManager? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(SmsManager::class.java)
        } else {
            SmsManager.getDefault()
        }
    }

    override fun resolveContactName(address: String): String? {
        if (!isGranted(Manifest.permission.READ_CONTACTS) || address.isBlank()) return null
        return runCatching {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(address),
            )
            appContext.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }
}

data class IncomingSmsPart(
    val address: String,
    val body: String,
    val timestampMs: Long,
)

data class AssembledIncomingSms(
    val address: String,
    val body: String,
    val timestampMs: Long,
)

object IncomingSmsAssembler {
    fun assemble(parts: List<IncomingSmsPart>): List<AssembledIncomingSms> {
        val grouped = LinkedHashMap<String, MutableList<IncomingSmsPart>>()
        for (part in parts) {
            val cleanAddr = part.address.trim()
            if (cleanAddr.isEmpty()) continue
            val key = "$cleanAddr|${part.timestampMs}"
            grouped.getOrPut(key) { mutableListOf() }.add(part)
        }
        return grouped.values.map { bucket ->
            AssembledIncomingSms(
                address = bucket.first().address.trim(),
                body = bucket.joinToString(separator = "") { it.body },
                timestampMs = bucket.first().timestampMs,
            )
        }
    }
}

/**
 * Passive ROLE_SMS `SMS_DELIVER` receiver. Persists incoming SMS PDUs into `Telephony.Sms.Inbox`
 * when Alpha Messages holds `ROLE_SMS`. Never sends SMS automatically.
 */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val appContext = context?.applicationContext ?: return
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val isDefaultSms = runCatching {
            Telephony.Sms.getDefaultSmsPackage(appContext) == appContext.packageName
        }.getOrDefault(false)
        if (!isDefaultSms) return

        val rawParts = runCatching {
            Telephony.Sms.Intents.getMessagesFromIntent(intent).orEmpty().map { sms ->
                IncomingSmsPart(
                    address = (sms.displayOriginatingAddress ?: sms.originatingAddress).orEmpty(),
                    body = (sms.displayMessageBody ?: sms.messageBody).orEmpty(),
                    timestampMs = sms.timestampMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
            }
        }.getOrDefault(emptyList())

        for (message in IncomingSmsAssembler.assemble(rawParts)) {
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, message.address)
                put(Telephony.Sms.BODY, message.body)
                put(Telephony.Sms.DATE, message.timestampMs)
                put(Telephony.Sms.READ, 0)
                put(Telephony.Sms.SEEN, 0)
            }
            runCatching {
                appContext.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
            }
        }
    }
}

/**
 * Passive ROLE_SMS `WAP_PUSH_DELIVER` receiver. Never sends MMS/SMS automatically.
 */
class MmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
    }
}

/**
 * ROLE_SMS `RESPOND_VIA_MESSAGE` service. Honors strict anti-auto-send safety policy:
 * opens MessagesActivity with the reply pre-filled as a draft so the user confirms before sending.
 */
class HeadlessSmsSendService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "android.intent.action.RESPOND_VIA_MESSAGE") {
            val parsed = SmsIntentParser.parse(
                action = intent.action,
                dataUri = intent.dataString,
                smsBodyExtra = intent.getStringExtra("sms_body"),
                extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
            )
            val recipient = parsed?.primaryRecipient
            if (!recipient.isNullOrBlank()) {
                val compose = Intent(this, MessagesActivity::class.java).apply {
                    action = Intent.ACTION_SENDTO
                    data = Uri.fromParts("smsto", recipient, null)
                    if (parsed.body.isNotBlank()) {
                        putExtra("sms_body", parsed.body)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { startActivity(compose) }
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }
}

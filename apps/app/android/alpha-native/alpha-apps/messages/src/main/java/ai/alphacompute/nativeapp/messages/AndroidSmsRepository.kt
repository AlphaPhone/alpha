package ai.alphacompute.nativeapp.messages

import android.Manifest
import android.app.Service
import android.app.role.RoleManager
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
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    val media: MessageMedia? = null,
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
    SUBMITTED_TO_CARRIER,
    BLOCKED_NO_PERMISSION,
    FAILED_CARRIER_ERROR,
    BLOCKED_SAFETY_GATE,
}

/**
 * Non-bypassable safety gate ensuring `SmsManager.sendTextMessage()` NEVER executes automatically
 * and ONLY fires on an explicit user tap with `SEND_SMS` granted and valid recipient/body.
 */
object SmsSendGate {
    private val phone = Regex("[+]?[0-9]{3,15}")
    fun destination(raw: String): String? =
        raw.filterNot { it.isWhitespace() || it in "().-" }.takeIf(phone::matches)

    fun sameRecipient(first: String, second: String): Boolean {
        val a = destination(first) ?: return false
        val b = destination(second) ?: return false
        return a == b
    }

    fun evaluate(
        userInitiatedTap: Boolean,
        hasSendSmsPermission: Boolean,
        destinationAddress: String,
        body: String,
    ): SmsSendGateDecision {
        if (!userInitiatedTap) return SmsSendGateDecision.BLOCKED_NON_USER_INITIATED
        if (destination(destinationAddress) == null || body.isBlank()) {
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
    const val MESSAGE_TYPE_FAILED = 5
    const val MESSAGE_TYPE_QUEUED = 6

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
            .filter { it.type != 3 && (it.address.isNotBlank() || it.body.isNotBlank()) }
            .groupBy { it.threadId.ifBlank { it.address.trim() } }
            .map { (threadId, threadRows) ->
                val ordered = threadRows.sortedBy { it.dateEpochMs }
                val latest = ordered.last()
                val address = ordered.lastOrNull { it.address.isNotBlank() }?.address?.trim() ?: "Unknown"
                val displayName = resolveContactName(address)?.takeIf { it.isNotBlank() } ?: address
                val unreadCount = ordered.count { it.type == MESSAGE_TYPE_INBOX && !it.read }
                val bubbles = ordered.map { row ->
                    val fromMe = row.type != MESSAGE_TYPE_INBOX
                    val dateGroup = when {
                        row.dateEpochMs >= todayStart -> "Today"
                        row.dateEpochMs >= yesterdayStart -> "Yesterday"
                        else -> dateFmt.format(Date(row.dateEpochMs))
                    }
                    val transport = if (row.media == null) "SMS" else "MMS"
                    MessageBubble(
                        id = if (row.media == null) "sms-${row.id}" else row.id,
                        media = row.media,
                        fromMe = fromMe,
                        body = row.body,
                        timeLabel = timeFmt.format(Date(row.dateEpochMs)),
                        dateGroup = dateGroup,
                        deliveryLabel = when (row.type) {
                            MESSAGE_TYPE_SENT -> "Sent · $transport"
                            MESSAGE_TYPE_FAILED -> "Sending failed · $transport"
                            MESSAGE_TYPE_OUTBOX, MESSAGE_TYPE_QUEUED -> "Awaiting confirmation · $transport"
                            else -> null
                        },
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
    fun queryUnreadSmsCount(): Int = 0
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
        return if (userInitiatedTap) SmsDispatchOutcome.BLOCKED_NO_PERMISSION else SmsDispatchOutcome.BLOCKED_SAFETY_GATE
    }
}

object SmsStoreChangeBus {
    private val _events = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val events: SharedFlow<Unit> = _events.asSharedFlow()

    fun notifyChanged() {
        _events.tryEmit(Unit)
    }
}

data class SmsPersistenceRecord(
    val address: String,
    val body: String,
    val dateEpochMs: Long,
    val type: Int,
    val read: Int,
    val seen: Int,
)

object SmsPersistencePlanner {
    fun resolveDefaultSmsApp(
        sdkInt: Int,
        isRoleSmsHeld: () -> Boolean,
        legacyDefaultSmsPackage: () -> String?,
        ownPackageName: String,
    ): Boolean {
        if (sdkInt >= Build.VERSION_CODES.Q) {
            val held = runCatching(isRoleSmsHeld).getOrDefault(false)
            if (held) return true
        }
        return runCatching { legacyDefaultSmsPackage() == ownPackageName }.getOrDefault(false)
    }

    fun buildSentRecord(
        destinationAddress: String,
        body: String,
        nowEpochMs: Long,
    ): SmsPersistenceRecord? {
        val dialable = SmsSendGate.destination(destinationAddress) ?: return null
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty()) return null
        return SmsPersistenceRecord(
            address = dialable,
            body = trimmedBody,
            dateEpochMs = nowEpochMs,
            type = SmsProviderMappers.MESSAGE_TYPE_SENT,
            read = 1,
            seen = 1,
        )
    }

    fun buildInboxRecords(parts: List<IncomingSmsPart>): List<SmsPersistenceRecord> {
        return IncomingSmsAssembler.assemble(parts).map { msg ->
            SmsPersistenceRecord(
                address = msg.address,
                body = msg.body,
                dateEpochMs = msg.timestampMs,
                type = SmsProviderMappers.MESSAGE_TYPE_INBOX,
                read = 0,
                seen = 0,
            )
        }
    }
}

internal fun isDefaultSmsApp(context: Context): Boolean = SmsPersistencePlanner.resolveDefaultSmsApp(
    sdkInt = Build.VERSION.SDK_INT,
    isRoleSmsHeld = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            false
        }
    },
    legacyDefaultSmsPackage = { Telephony.Sms.getDefaultSmsPackage(context) },
    ownPackageName = context.packageName,
)

private fun SmsPersistenceRecord.toContentValues(): ContentValues = ContentValues().apply {
    put(Telephony.Sms.ADDRESS, address)
    put(Telephony.Sms.BODY, body)
    put(Telephony.Sms.DATE, dateEpochMs)
    put(Telephony.Sms.TYPE, type)
    put(Telephony.Sms.READ, read)
    put(Telephony.Sms.SEEN, seen)
}

private const val SMS_REPO_LOG_TAG = "AlphaSmsRepository"
private val providerWrites = Dispatchers.IO.limitedParallelism(1)

internal fun BroadcastReceiver.persistAsync(block: () -> Unit) {
    val pending = goAsync()
    CoroutineScope(providerWrites).launch {
        try {
            runCatching { block() }.onFailure { Log.w(SMS_REPO_LOG_TAG, "Could not finish telephony update") }
        } finally {
            pending.finish()
        }
    }
}

private fun Intent.subscriptionId(): Int = getIntExtra(
    SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
    getIntExtra("subscription", SubscriptionManager.INVALID_SUBSCRIPTION_ID),
)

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
        }.getOrElse { return null }
        rows += runCatching { MmsInbox.notices(appContext) }.getOrDefault(emptyList())
        val nameCache = HashMap<String, String?>()
        return SmsProviderMappers.groupRowsIntoThreads(
            rows = rows,
            resolveContactName = { address ->
                if (address !in nameCache) nameCache[address] = resolveContactName(address)
                nameCache[address]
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

            SmsSendGateDecision.BLOCKED_NO_PERMISSION -> SmsDispatchOutcome.BLOCKED_NO_PERMISSION

            SmsSendGateDecision.ALLOW_CARRIER_SEND -> {
                val dialable = SmsSendGate.destination(destinationAddress) ?: return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
                val manager = resolveSmsManager() ?: return SmsDispatchOutcome.FAILED_CARRIER_ERROR
                val text = body.trim()
                val parts = runCatching { manager.divideMessage(text) }.getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: return SmsDispatchOutcome.FAILED_CARRIER_ERROR
                val record = SmsPersistencePlanner.buildSentRecord(dialable, text, System.currentTimeMillis())
                    ?.copy(type = SmsProviderMappers.MESSAGE_TYPE_OUTBOX) ?: return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
                val receipt = if (isDefaultSmsApp(appContext)) {
                    val uri = runCatching {
                        appContext.contentResolver.insert(Telephony.Sms.Outbox.CONTENT_URI, record.toContentValues())
                    }.getOrNull() ?: return SmsDispatchOutcome.FAILED_CARRIER_ERROR
                    val id = uri.lastPathSegment?.toLongOrNull() ?: return SmsDispatchOutcome.FAILED_CARRIER_ERROR
                    SmsSendReceipt(id, record.dateEpochMs, parts.size)
                } else null
                try {
                    val callbacks = receipt?.callbacks(appContext)
                    if (parts.size > 1) {
                        manager.sendMultipartTextMessage(dialable, null, parts, callbacks, null)
                    } else {
                        manager.sendTextMessage(dialable, null, text, callbacks?.single(), null)
                    }
                    SmsDispatchOutcome.SUBMITTED_TO_CARRIER
                } catch (_: RuntimeException) {
                    receipt?.record(appContext, 0, false)
                    SmsDispatchOutcome.FAILED_CARRIER_ERROR
                }
            }
        }
    }

    override fun markThreadRead(threadId: String): Boolean {
        val rawThreadId = threadId.removePrefix("sys-thread-")
        val noticeId = rawThreadId.takeIf { it.startsWith("mms-") }?.substringAfter("mms-")?.toLongOrNull()
        if (noticeId == null && rawThreadId.toLongOrNull() == null) return false
        if (!isDefaultSmsApp(appContext)) return false
        val values = ContentValues().apply {
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SEEN, 1)
        }
        val sms = noticeId == null && runCatching {
            appContext.contentResolver.update(
                Telephony.Sms.CONTENT_URI,
                values,
                "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.READ} = 0",
                arrayOf(rawThreadId),
            ) > 0
        }.getOrDefault(false)
        val mms = runCatching {
            appContext.contentResolver.update(
                Telephony.Mms.CONTENT_URI,
                values,
                if (noticeId != null) "${Telephony.Mms._ID} = ? AND ${Telephony.Mms.READ} = 0"
                else "${Telephony.Mms.THREAD_ID} = ? AND ${Telephony.Mms.READ} = 0",
                arrayOf(noticeId?.toString() ?: rawThreadId),
            ) > 0
        }.getOrDefault(false)
        return sms || mms
    }

    override fun queryUnreadSmsCount(): Int {
        if (!isGranted(Manifest.permission.READ_SMS)) return 0
        val incomingMms = runCatching {
            appContext.contentResolver.query(
                Telephony.Mms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Mms._ID),
                "${Telephony.Mms.READ} = 0 AND ${Telephony.Mms.MESSAGE_TYPE} IN (?, ?)",
                arrayOf(MmsNotification.TYPE.toString(), MmsNotification.RETRIEVED.toString()),
                null,
            )?.use { it.count } ?: 0
        }.getOrDefault(0)
        return incomingMms + runCatching {
            appContext.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms._ID),
                "${Telephony.Sms.READ} = 0",
                null,
                null,
            )?.use { cursor -> cursor.count } ?: 0
        }.getOrDefault(0)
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
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION || !isDefaultSmsApp(appContext)) return

        persistAsync { persist(appContext, intent) }
    }

    private fun persist(appContext: Context, intent: Intent) {
        if (!isDefaultSmsApp(appContext)) return
        val subscription = intent.subscriptionId()
        val rawParts = runCatching {
            Telephony.Sms.Intents.getMessagesFromIntent(intent).orEmpty().map { sms ->
                IncomingSmsPart(
                    address = (sms.displayOriginatingAddress ?: sms.originatingAddress).orEmpty(),
                    body = (sms.displayMessageBody ?: sms.messageBody).orEmpty(),
                    timestampMs = sms.timestampMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
            }
        }.onFailure { err ->
            Log.w(SMS_REPO_LOG_TAG, "Failed to decode incoming SMS_DELIVER PDUs", err)
        }.getOrDefault(emptyList())

        val persistedRecords = mutableListOf<SmsPersistenceRecord>()
        for (record in SmsPersistencePlanner.buildInboxRecords(rawParts)) {
            val inserted = runCatching {
                val values = record.toContentValues()
                if (SubscriptionManager.isValidSubscriptionId(subscription)) values.put(Telephony.Sms.SUBSCRIPTION_ID, subscription)
                appContext.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
            }.onFailure { err ->
                Log.w(SMS_REPO_LOG_TAG, "Failed to persist incoming SMS into Telephony.Sms.Inbox", err)
            }.getOrNull()
            if (inserted != null) {
                persistedRecords += record
            } else {
                Log.w(SMS_REPO_LOG_TAG, "Telephony.Sms.Inbox insert returned null URI")
            }
        }
        if (persistedRecords.isNotEmpty()) {
            SmsStoreChangeBus.notifyChanged()
            AndroidMessagesNotifications.create(appContext).notifyIncomingMessages(persistedRecords)
        }
    }
}

/**
 * Passive ROLE_SMS `WAP_PUSH_DELIVER` receiver. Never sends MMS/SMS automatically.
 */
class MmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val appContext = context?.applicationContext ?: return
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION ||
            intent.type != "application/vnd.wap.mms-message" || !isDefaultSmsApp(appContext)
        ) return
        val now = System.currentTimeMillis() / 1000L
        persistAsync {
            if (!isDefaultSmsApp(appContext)) return@persistAsync
            val data = intent.getByteArrayExtra("data") ?: return@persistAsync
            val notice = MmsNotification.decode(data, now) ?: return@persistAsync
            if (MmsInbox.insert(appContext, notice, intent.subscriptionId(), now)) {
                SmsStoreChangeBus.notifyChanged()
                AndroidMessagesNotifications.create(appContext).notifyIncomingMedia(notice.sender, now * 1_000L)
            }
        }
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

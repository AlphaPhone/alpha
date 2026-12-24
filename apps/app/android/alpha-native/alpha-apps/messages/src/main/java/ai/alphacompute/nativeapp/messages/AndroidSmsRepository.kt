package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.dialablePhoneNumber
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
    UNKNOWN,
    BLOCKED_SIM,
    BLOCKED_CALL,
    BLOCKED_SAFETY_GATE,
}

/**
 * Non-bypassable safety gate ensuring `SmsManager.sendTextMessage()` NEVER executes automatically
 * and ONLY fires on an explicit user tap with `SEND_SMS` granted and valid recipient/body.
 */
object SmsSendGate {
    fun destination(raw: String): String? = dialablePhoneNumber(raw)

    fun sameRecipient(first: String, second: String): Boolean {
        val a = CarrierSend.recipients(first) ?: return false
        val b = CarrierSend.recipients(second) ?: return false
        return a.toSet() == b.toSet()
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
        val yesterdayStart = startOfDayEpochMs(nowEpochMs, daysAgo = 1)
        val weekStart = startOfDayEpochMs(nowEpochMs, daysAgo = 6)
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
                        unread = row.type == MESSAGE_TYPE_INBOX && !row.read,
                        notice = row.notice,
                    )
                }
                val threadTimeLabel = when {
                    latest.dateEpochMs >= todayStart -> timeFmt.format(Date(latest.dateEpochMs))
                    latest.dateEpochMs >= yesterdayStart -> "Yesterday"
                    latest.dateEpochMs >= weekStart -> dayFmt.format(Date(latest.dateEpochMs))
                    else -> dateFmt.format(Date(latest.dateEpochMs))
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

    private fun startOfDayEpochMs(epochMs: Long, daysAgo: Int = 0): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = epochMs
        cal.add(Calendar.DAY_OF_YEAR, -daysAgo)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

interface SmsSystemProvider {
    fun permissionsSnapshot(): SmsPermissionsSnapshot
    fun resolveContactName(address: String): String? = null
    fun queryUnreadSmsCount(): Int = 0
    fun queryUnreadSmsCountForAddress(address: String): Int = 0
    fun readPage(limit: Int, activeThreadId: String?, target: MessageNotice?): MessagePage?
    fun markShownRead(threadId: String, notice: MessageNotice): Boolean = false
    fun sendUserInitiatedSms(
        destinationAddress: String,
        body: String,
        userInitiatedTap: Boolean,
    ): SmsDispatchOutcome
}

class NoOpSmsSystemProvider : SmsSystemProvider {
    override fun permissionsSnapshot(): SmsPermissionsSnapshot = SmsPermissionsSnapshot()
    override fun readPage(limit: Int, activeThreadId: String?, target: MessageNotice?): MessagePage? = null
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
    val notice: MessageNotice? = null,
)

object SmsPersistencePlanner {
    fun resolveDefaultSmsApp(
        sdkInt: Int,
        isRoleSmsHeld: () -> Boolean,
        fallbackDefaultSmsPackage: () -> String?,
        ownPackageName: String,
    ): Boolean {
        if (sdkInt >= Build.VERSION_CODES.Q) {
            val held = runCatching(isRoleSmsHeld).getOrDefault(false)
            if (held) return true
        }
        return runCatching { fallbackDefaultSmsPackage() == ownPackageName }.getOrDefault(false)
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
        context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true
    },
    fallbackDefaultSmsPackage = { Telephony.Sms.getDefaultSmsPackage(context) },
    ownPackageName = context.packageName,
)

internal fun SmsPersistenceRecord.toContentValues(): ContentValues = ContentValues().apply {
    put(Telephony.Sms.ADDRESS, address)
    put(Telephony.Sms.BODY, body)
    put(Telephony.Sms.DATE, dateEpochMs)
    put(Telephony.Sms.TYPE, type)
    put(Telephony.Sms.READ, read)
    put(Telephony.Sms.SEEN, seen)
}

private const val SMS_REPO_LOG_TAG = "AlphaSmsRepository"
internal val providerWrites = Dispatchers.IO.limitedParallelism(1)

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

    override fun readPage(limit: Int, activeThreadId: String?, target: MessageNotice?): MessagePage? {
        if (!isGranted(Manifest.permission.READ_SMS)) return null
        return runCatching {
            val page = loadMessageRows(limit, activeThreadId, target) { query ->
                if (query.mms) MmsInbox.notices(appContext, query) else smsRows(query)
            }
            val names = HashMap<String, String?>()
            val threads = SmsProviderMappers.groupRowsIntoThreads(
                rows = page.rows,
                resolveContactName = { address ->
                    if (address !in names) names[address] = resolveContactName(address)
                    names[address]
                },
                nowEpochMs = System.currentTimeMillis(),
            )
            MessagePage(threads, page.more, page.earlier, queryUnreadSmsCount().takeIf { it >= 0 })
        }.getOrNull()
    }

    private fun smsRows(query: MessageQuery): List<RawSmsRow> = buildList {
        val projection = arrayOf(
            Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
            Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ,
        )
        checkNotNull(appContext.contentResolver.query(
            Telephony.Sms.CONTENT_URI, projection, "type != 3" + query.clause, query.args,
            "date DESC, _id DESC",
        )).use { cursor ->
            while (size < query.limit && cursor.moveToNext()) {
                add(RawSmsRow(
                    id = cursor.getString(0),
                    threadId = cursor.getString(1).orEmpty(),
                    address = cursor.getString(2).orEmpty(),
                    body = cursor.getString(3).orEmpty(),
                    dateEpochMs = cursor.getLong(4),
                    type = cursor.getInt(5),
                    read = cursor.getInt(6) == 1,
                ))
            }
        }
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
                val line = SmsSubscriptions.read(appContext).selected(null) ?: return SmsDispatchOutcome.BLOCKED_SIM
                CarrierSend(listOf(dialable), body.trim(), line, null)
                    .send(appContext, userConfirmed = userInitiatedTap) { true }
            }
        }
    }

    override fun markShownRead(threadId: String, notice: MessageNotice): Boolean {
        if (!isDefaultSmsApp(appContext) || !isGranted(Manifest.permission.READ_SMS)) return false
        val filter = notice.readFilter(threadId) ?: return false
        return runCatching {
            val values = ContentValues().apply {
                put(Telephony.Sms.READ, 1)
                put(Telephony.Sms.SEEN, 1)
            }
            appContext.contentResolver.update(
                if (notice.mms) Telephony.Mms.CONTENT_URI else Telephony.Sms.CONTENT_URI,
                values, filter.first, filter.second,
            ) == 1
        }.getOrDefault(false)
    }

    override fun queryUnreadSmsCount(): Int = runCatching {
        val resolver = appContext.contentResolver
        val mms = checkNotNull(resolver.query(
            Telephony.Mms.Inbox.CONTENT_URI, arrayOf(Telephony.Mms._ID),
            "read = 0 AND m_type IN (?, ?)",
            arrayOf(MmsNotification.TYPE.toString(), MmsNotification.RETRIEVED.toString()), null,
        )).use { it.count }
        mms + checkNotNull(resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms._ID), "read = 0", null, null,
        )).use { it.count }
    }.getOrDefault(-1)

    override fun queryUnreadSmsCountForAddress(address: String): Int {
        if (!isGranted(Manifest.permission.READ_SMS) || address.isBlank()) return 0
        return runCatching {
            appContext.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS),
                "${Telephony.Sms.READ} = 0",
                null,
                null,
            )?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val addresses = sequence {
                    while (cursor.moveToNext()) cursor.getString(column)?.let { yield(it) }
                }
                MessagesNotificationContract.countUnreadForAddress(addresses.asIterable(), address)
            } ?: 0
        }.getOrDefault(0)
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
            grouped.getOrPut(cleanAddr) { mutableListOf() }.add(part)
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
                val row = inserted.lastPathSegment?.toLongOrNull()?.takeIf { it > 0L } ?: continue
                persistedRecords += record.copy(notice = MessageNotice(false, row, record.dateEpochMs))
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
            val target = MmsInbox.insert(appContext, notice, intent.subscriptionId(), now) ?: return@persistAsync
            SmsStoreChangeBus.notifyChanged()
            AndroidMessagesNotifications.create(appContext).notifyIncomingMedia(notice.sender, target.atMs, target)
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
                extraText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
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

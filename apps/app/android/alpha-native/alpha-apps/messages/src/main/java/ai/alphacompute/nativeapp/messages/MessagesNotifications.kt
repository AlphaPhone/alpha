package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.canonicalPhoneKey
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.util.Locale

private const val MESSAGES_NOTIF_LOG_TAG = "AlphaMessagesNotif"

data class MessagesNotificationChannelSpec(
    val id: String = MessagesNotificationContract.CHANNEL_ID,
    val name: String = MessagesNotificationContract.CHANNEL_NAME,
    val description: String = MessagesNotificationContract.CHANNEL_DESCRIPTION,
    val importance: Int = NotificationManager.IMPORTANCE_HIGH,
    val showBadge: Boolean = true,
)

/** Provider rows are independent across SMS and MMS. Their original timestamp guards ID reuse. */
data class MessageNotice(val mms: Boolean, val row: Long, val atMs: Long) {
    init {
        require(row > 0 && atMs > 0 && (!mms || atMs % 1_000L == 0L))
    }

    val messageId get() = (if (mms) "mms-" else "sms-") + row
    val tag get() = "$messageId-$atMs"
    val route get() = "alpha-message://open/$tag"

    companion object {
        const val ENTRY = "ai.alphacompute.nativeapp.messages.MessageNoticeEntry"
        const val NOTIFICATION_ID = 4100

        fun fromEntry(component: String?, route: String?): MessageNotice? {
            if (component != ENTRY || route == null) return null
            val parts = route.removePrefix("alpha-message://open/").split('-')
            if (parts.size != 3) return null
            return runCatching {
                MessageNotice(parts[0] == "mms", parts[1].toLong(), parts[2].toLong())
            }.getOrNull()?.takeIf { it.route == route }
        }
    }
}

data class IncomingSmsNotificationPayload(
    val notificationId: Int,
    val channelId: String,
    val address: String,
    val title: String,
    val body: String,
    val timestampMs: Long,
    val badgeCount: Int,
    val notice: MessageNotice? = null,
)

object MessagesNotificationContract {
    const val CHANNEL_ID = "alpha_incoming_sms"
    const val CHANNEL_NAME = "Messages"
    const val CHANNEL_DESCRIPTION = "Incoming text messages"
    private const val NOTIFICATION_ID_BASE = 4100
    private const val NOTIFICATION_ID_MASK = 0x0FFFFFFF

    val defaultChannelSpec = MessagesNotificationChannelSpec()

    fun canonicalAddressKey(address: String): String {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.any(Char::isLetter)) {
            return trimmed.lowercase(Locale.ROOT)
        }
        return canonicalPhoneKey(trimmed) ?: trimmed.lowercase(Locale.ROOT)
    }

    fun notificationIdForAddress(address: String): Int {
        val key = canonicalAddressKey(address).ifEmpty { "unknown" }
        return NOTIFICATION_ID_BASE + (key.hashCode() and NOTIFICATION_ID_MASK)
    }

    fun countUnreadForAddress(unreadAddresses: Iterable<String>, targetAddress: String): Int {
        val targetKey = canonicalAddressKey(targetAddress)
        if (targetKey.isEmpty()) return 0
        return unreadAddresses.count { canonicalAddressKey(it) == targetKey }
    }

    fun formatAddressForDisplay(address: String): String {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return CHANNEL_NAME
        if (trimmed.any(Char::isLetter)) return trimmed
        val digits = trimmed.filter(Char::isDigit)
        return when {
            digits.length == 10 -> "(${digits.substring(0, 3)}) ${digits.substring(3, 6)}-${digits.substring(6)}"
            digits.length == 11 && digits.startsWith('1') ->
                "+1 (${digits.substring(1, 4)}) ${digits.substring(4, 7)}-${digits.substring(7)}"
            else -> trimmed
        }
    }

    fun isPostNotificationsRuntimeCheckRequired(sdkInt: Int): Boolean =
        sdkInt >= Build.VERSION_CODES.TIRAMISU
}

interface MessagesNotificationController {
    fun ensureChannel()
    fun cancelShown(notice: MessageNotice)
}

object NoOpMessagesNotificationController : MessagesNotificationController {
    override fun ensureChannel() = Unit
    override fun cancelShown(notice: MessageNotice) = Unit
}

interface MessagesNotificationSink {
    fun ensureChannel(spec: MessagesNotificationChannelSpec)
    fun post(payload: IncomingSmsNotificationPayload)
    fun cancel(notice: MessageNotice)
}

class MessagesNotificationHelper(
    private val sink: MessagesNotificationSink,
    private val hasPostNotificationsPermission: () -> Boolean,
    private val resolveContactName: (String) -> String?,
    private val queryUnreadSmsCountForAddress: (String) -> Int,
) : MessagesNotificationController {

    override fun ensureChannel() {
        sink.ensureChannel(MessagesNotificationContract.defaultChannelSpec)
    }

    fun notifyIncomingMedia(sender: String?, timestampMs: Long, notice: MessageNotice? = null) {
        if (!hasPostNotificationsPermission()) return
        ensureChannel()
        val address = sender.orEmpty().trim()
        sink.post(
            IncomingSmsNotificationPayload(
                notificationId = MessagesNotificationContract.notificationIdForAddress(address.ifBlank { "Unknown" }),
                channelId = MessagesNotificationContract.CHANNEL_ID,
                address = address,
                title = address.takeIf { it.isNotBlank() }?.let(resolveContactName)
                    ?.takeUnless { MessagesOrganizer.containsPrivateText(it) } ?: "New message",
                body = "Multimedia message",
                timestampMs = timestampMs,
                badgeCount = queryUnreadSmsCountForAddress(address).coerceAtLeast(1),
                notice = notice,
            ),
        )
    }

    fun notifyIncomingMessages(records: List<SmsPersistenceRecord>): List<IncomingSmsNotificationPayload> {
        if (records.isEmpty()) return emptyList()
        if (!hasPostNotificationsPermission()) return emptyList()

        val grouped = LinkedHashMap<String, MutableList<SmsPersistenceRecord>>()
        for (record in records) {
            val cleanAddress = record.address.trim()
            if (cleanAddress.isEmpty()) continue
            val key = MessagesNotificationContract.canonicalAddressKey(cleanAddress)
            grouped.getOrPut(key) { mutableListOf() }.add(record)
        }
        if (grouped.isEmpty()) return emptyList()

        ensureChannel()
        val posted = mutableListOf<IncomingSmsNotificationPayload>()
        for (bucket in grouped.values) {
            val latest = bucket.maxByOrNull { it.dateEpochMs } ?: bucket.last()
            val address = latest.address.trim()
            val contactName = resolveContactName(address)?.trim()?.takeIf { it.isNotEmpty() }
            val title = (contactName ?: MessagesNotificationContract.formatAddressForDisplay(address))
                .takeUnless { MessagesOrganizer.containsPrivateText(it) } ?: "New message"
            val lines = bucket
                .map { MessagesOrganizer.redactSensitiveTokens(it.body.trim()) }
                .filter { it.isNotEmpty() }
            val body = lines.joinToString(separator = "\n").ifEmpty { "New text message" }
            val hide = MessagesOrganizer.containsPrivateText(body, heading = title) ||
                (lines.size > 1 && lines.any { MessagesOrganizer.containsPrivateText(it, heading = title) })
            val senderBadgeCount = queryUnreadSmsCountForAddress(address)
                .coerceAtLeast(0)
                .coerceAtLeast(bucket.size)
            val payload = IncomingSmsNotificationPayload(
                notificationId = MessagesNotificationContract.notificationIdForAddress(address),
                channelId = MessagesNotificationContract.CHANNEL_ID,
                address = address,
                title = if (hide) "New message" else title,
                body = if (hide) "Private message" else body,
                timestampMs = latest.dateEpochMs,
                badgeCount = senderBadgeCount,
                notice = latest.notice,
            )
            sink.post(payload)
            posted += payload
        }
        return posted
    }

    override fun cancelShown(notice: MessageNotice) = sink.cancel(notice)
}

internal fun hasAndroidPostNotificationsPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
}

class AndroidMessagesNotificationSink(
    context: Context,
) : MessagesNotificationSink {
    private val appContext = context.applicationContext

    override fun ensureChannel(spec: MessagesNotificationChannelSpec) {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(spec.id) != null) return
        val channel = NotificationChannel(spec.id, spec.name, spec.importance).apply {
            description = spec.description
            setShowBadge(spec.showBadge)
        }
        manager.createNotificationChannel(channel)
    }

    override fun post(payload: IncomingSmsNotificationPayload) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val target = payload.notice ?: return
        val openIntent = Intent().apply {
            setClassName(appContext, MessageNotice.ENTRY)
            data = target.route.toUri()
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            appContext,
            payload.notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(appContext, payload.channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(payload.title)
            .setContentText(payload.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(payload.body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setNumber(payload.badgeCount)
            .setWhen(payload.timestampMs)
            .setShowWhen(true)
            .setAutoCancel(false)
            .setContentIntent(openPendingIntent)
            .build()
        try {
            NotificationManagerCompat.from(appContext).notify(target.tag, MessageNotice.NOTIFICATION_ID, notification)
        } catch (err: SecurityException) {
            Log.w(MESSAGES_NOTIF_LOG_TAG, "Skipping incoming SMS notification without POST_NOTIFICATIONS", err)
        }
    }

    override fun cancel(notice: MessageNotice) {
        try {
            NotificationManagerCompat.from(appContext).cancel(notice.tag, MessageNotice.NOTIFICATION_ID)
        } catch (err: SecurityException) {
            Log.w(MESSAGES_NOTIF_LOG_TAG, "Could not dismiss the displayed message", err)
        }
    }
}

object AndroidMessagesNotifications {
    fun create(
        context: Context,
        smsProvider: AndroidSmsSystemProvider = AndroidSmsSystemProvider(context),
    ): MessagesNotificationHelper {
        val appContext = context.applicationContext
        return MessagesNotificationHelper(
            sink = AndroidMessagesNotificationSink(appContext),
            hasPostNotificationsPermission = { hasAndroidPostNotificationsPermission(appContext) },
            resolveContactName = smsProvider::resolveContactName,
            queryUnreadSmsCountForAddress = smsProvider::queryUnreadSmsCountForAddress,
        )
    }
}

package ai.alphacompute.nativeapp.messages

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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

data class IncomingSmsNotificationPayload(
    val notificationId: Int,
    val channelId: String,
    val address: String,
    val title: String,
    val body: String,
    val timestampMs: Long,
    val badgeCount: Int,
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
        val digits = trimmed.filter(Char::isDigit)
        return when {
            digits.length >= 10 -> digits.takeLast(10)
            digits.length >= 7 -> digits.takeLast(7)
            digits.isNotEmpty() -> digits
            else -> trimmed.lowercase(Locale.ROOT)
        }
    }

    fun notificationIdForAddress(address: String): Int {
        val key = canonicalAddressKey(address).ifEmpty { "unknown" }
        return NOTIFICATION_ID_BASE + (key.hashCode() and NOTIFICATION_ID_MASK)
    }

    fun countUnreadForAddress(unreadAddresses: List<String>, targetAddress: String): Int {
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
    fun cancelForAddress(address: String)
    fun cancelAll()
}

object NoOpMessagesNotificationController : MessagesNotificationController {
    override fun ensureChannel() = Unit
    override fun cancelForAddress(address: String) = Unit
    override fun cancelAll() = Unit
}

interface MessagesNotificationSink {
    fun ensureChannel(spec: MessagesNotificationChannelSpec)
    fun post(payload: IncomingSmsNotificationPayload)
    fun cancel(notificationId: Int)
    fun cancelAll()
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
            val title = contactName ?: MessagesNotificationContract.formatAddressForDisplay(address)
            val body = bucket
                .map { it.body.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(separator = "\n")
                .ifEmpty { "New text message" }
            val senderBadgeCount = queryUnreadSmsCountForAddress(address)
                .coerceAtLeast(0)
                .coerceAtLeast(bucket.size)
            val payload = IncomingSmsNotificationPayload(
                notificationId = MessagesNotificationContract.notificationIdForAddress(address),
                channelId = MessagesNotificationContract.CHANNEL_ID,
                address = address,
                title = title,
                body = body,
                timestampMs = latest.dateEpochMs,
                badgeCount = senderBadgeCount,
            )
            sink.post(payload)
            posted += payload
        }
        return posted
    }

    override fun cancelForAddress(address: String) {
        if (address.isBlank()) return
        sink.cancel(MessagesNotificationContract.notificationIdForAddress(address))
    }

    override fun cancelAll() {
        sink.cancelAll()
    }
}

internal fun hasAndroidPostNotificationsPermission(
    context: Context,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean {
    if (!MessagesNotificationContract.isPostNotificationsRuntimeCheckRequired(sdkInt)) return true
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
        val openIntent = Intent(appContext, MessagesActivity::class.java).apply {
            action = Intent.ACTION_SENDTO
            data = Uri.fromParts("smsto", payload.address, null)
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
            .setAutoCancel(true)
            .setContentIntent(openPendingIntent)
            .build()
        try {
            NotificationManagerCompat.from(appContext).notify(payload.notificationId, notification)
        } catch (err: SecurityException) {
            Log.w(MESSAGES_NOTIF_LOG_TAG, "Skipping incoming SMS notification without POST_NOTIFICATIONS", err)
        }
    }

    override fun cancel(notificationId: Int) {
        try {
            NotificationManagerCompat.from(appContext).cancel(notificationId)
        } catch (err: SecurityException) {
            Log.w(MESSAGES_NOTIF_LOG_TAG, "Failed to cancel SMS notification $notificationId", err)
        }
    }

    override fun cancelAll() {
        try {
            NotificationManagerCompat.from(appContext).cancelAll()
        } catch (err: SecurityException) {
            Log.w(MESSAGES_NOTIF_LOG_TAG, "Failed to cancel all SMS notifications", err)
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

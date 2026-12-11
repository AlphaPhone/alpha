package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import ai.alphacompute.nativeapp.common.ipc.dispatchAlert
import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.time.ZoneId

interface ReminderAlarmScheduler {
    fun schedule(item: ReminderItem, triggerAtMs: Long)
    fun cancel(itemId: String)
    fun sync(item: ReminderItem, nowMs: Long, zone: ZoneId) {
        val trigger = ReminderTimeMath.alertTriggerMs(item, zone)
        when {
            trigger == null -> cancel(item.id)
            item.notifiedAtMs == null -> schedule(item, maxOf(trigger, nowMs))
        }
    }

    fun syncAll(items: List<ReminderItem>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()) {
        for (item in items) sync(item, nowMs, zone)
    }
}

object ReminderAlarmContract {
    const val CHANNEL_ID = "alpha_reminders_due"
    const val CHANNEL_NAME = "Reminders"
    const val ACTION_ALARM_FIRE = "ai.alphacompute.native.reminders.ACTION_ALARM_FIRE"
    const val ACTION_NOTIFICATION_COMPLETE = "ai.alphacompute.native.reminders.ACTION_NOTIFICATION_COMPLETE"
    const val ACTION_NOTIFICATION_SNOOZE = "ai.alphacompute.native.reminders.ACTION_NOTIFICATION_SNOOZE"
    const val EXTRA_REMINDER_ID = "reminder_id"
    const val EXTRA_REVISION = "reminder_revision"
    const val EXTRA_OCCURRENCE = "reminder_occurrence"
    const val DEFAULT_SNOOZE_MINUTES = 15

    fun requestCodeFor(itemId: String): Int = (itemId.hashCode() and 0x0FFFFFFF) + 100

    fun canFire(item: ReminderItem, now: Long, zone: ZoneId): Boolean {
        val trigger = ReminderTimeMath.alertTriggerMs(item, zone) ?: return false
        return item.notifiedAtMs == null && now >= trigger
    }

    fun matchesBanner(item: ReminderItem, revision: Int, occurrence: Long): Boolean =
        !item.completed && item.revision == revision && item.notifiedAtMs == occurrence

    fun complete(item: ReminderItem, now: Long): ReminderItem {
        val nextDate = item.dueDate?.let { ReminderTimeMath.advanceRecurrenceDate(it, item.recurrence) }
        return item.copy(
            dueDate = nextDate ?: item.dueDate,
            completed = nextDate == null,
            completedAtMs = if (nextDate == null) now else null,
            snoozedUntilMs = null,
            notifiedAtMs = null,
            revision = item.revision + 1,
            updatedAtMs = now,
        )
    }

    fun snooze(item: ReminderItem, now: Long, minutes: Int): ReminderItem = item.copy(
        completed = false,
        completedAtMs = null,
        snoozedUntilMs = now + minutes * 60_000L,
        notifiedAtMs = null,
        revision = item.revision + 1,
        updatedAtMs = now,
    )
}

class AndroidReminderAlarmScheduler(
    private val context: Context,
    private val ownerScope: String? = null,
) : ReminderAlarmScheduler {

    override fun schedule(item: ReminderItem, triggerAtMs: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val id = AlertAddress(ownerScope, item.id).wireId
        val pending = buildAlarmPendingIntent(context, id, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        clearNotification(context, id)
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
        if (canExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
                return
            } catch (_: SecurityException) {
                Unit
            } catch (_: IllegalStateException) {
                return
            }
        }
        try {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
        } catch (_: IllegalStateException) {
            Unit
        } catch (_: SecurityException) {
            Unit
        }
    }

    override fun cancel(itemId: String) {
        val id = AlertAddress(ownerScope, itemId).wireId
        buildAlarmPendingIntent(context, id, PendingIntent.FLAG_NO_CREATE)?.let { pending ->
            context.getSystemService(AlarmManager::class.java)?.cancel(pending)
            pending.cancel()
        }
        clearNotification(context, id)
    }

    companion object {
        fun ensureNotificationChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(ReminderAlarmContract.CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                ReminderAlarmContract.CHANNEL_ID,
                ReminderAlarmContract.CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Alerts for scheduled Alpha reminders"
            }
            manager.createNotificationChannel(channel)
        }

        private fun clearNotification(context: Context, id: String) {
            context.getSystemService(NotificationManager::class.java)?.cancel(id, ReminderAlarmContract.requestCodeFor(id))
        }

        private fun buildAlarmPendingIntent(context: Context, itemId: String, flags: Int): PendingIntent? {
            val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
                action = ReminderAlarmContract.ACTION_ALARM_FIRE
                data = Uri.fromParts("alpha-reminder", itemId, null)
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_ID, itemId)
            }
            return PendingIntent.getBroadcast(
                context,
                ReminderAlarmContract.requestCodeFor(itemId),
                intent,
                flags or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val reschedule = action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED || action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        dispatchAlert(context, intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_ID), reschedule) { owner, id ->
            handle(context.applicationContext, intent, action, owner, id)
        }
    }

    private fun handle(appContext: Context, intent: Intent, action: String, owner: String?, itemId: String?) {
        val database = AlphaRemindersDatabase(appContext, owner)
        val persistence = SqliteRemindersPersistence(database)
        val scheduler = AndroidReminderAlarmScheduler(appContext, owner)
        try {
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            when (action) {
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_MY_PACKAGE_REPLACED,
                AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
                -> scheduler.syncAll(persistence.loadItems(), now, zone)
                else -> {
                    val id = itemId ?: return
                    val saved = persistence.loadItems().firstOrNull { it.id == id } ?: return
                    if (action == ReminderAlarmContract.ACTION_ALARM_FIRE) {
                        if (!ReminderAlarmContract.canFire(saved, now, zone)) return
                        val ringing = saved.copy(notifiedAtMs = now)
                        val notification = if (owner == null) ringing else ringing.copy(
                            id = AlertAddress(owner, ringing.id).wireId,
                            title = "Alpha reminder",
                            notes = "Open Reminders to view",
                        )
                        if (postDueNotification(appContext, notification)) persistence.upsertItem(ringing)
                        return
                    }
                    val revision = intent.getIntExtra(ReminderAlarmContract.EXTRA_REVISION, -1)
                    val occurrence = intent.getLongExtra(ReminderAlarmContract.EXTRA_OCCURRENCE, -1L)
                    if (!ReminderAlarmContract.matchesBanner(saved, revision, occurrence)) return
                    val updated = when (action) {
                        ReminderAlarmContract.ACTION_NOTIFICATION_COMPLETE -> ReminderAlarmContract.complete(saved, now)
                        ReminderAlarmContract.ACTION_NOTIFICATION_SNOOZE -> ReminderAlarmContract.snooze(
                            saved, maxOf(now, occurrence), ReminderAlarmContract.DEFAULT_SNOOZE_MINUTES,
                        )
                        else -> return
                    }
                    persistence.upsertItem(updated)
                    scheduler.sync(updated, now, zone)
                }
            }
        } finally {
            database.close()
        }
    }

    private fun postDueNotification(context: Context, item: ReminderItem): Boolean {
        val occurrence = item.notifiedAtMs ?: return false
        val itemId = item.id
        val identity = Uri.fromParts("alpha-reminder", itemId, "${item.revision}-$occurrence")
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        AndroidReminderAlarmScheduler.ensureNotificationChannel(context)
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(ReminderAlarmContract.CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return false
        }
        val notificationId = ReminderAlarmContract.requestCodeFor(itemId)
        val openIntent = Intent(context, RemindersActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            data = identity
            putExtra(ReminderAlarmContract.EXTRA_REMINDER_ID, itemId)
        }
        val openPending = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val completePending = PendingIntent.getBroadcast(
            context,
            notificationId + 1,
            Intent(context, ReminderAlarmReceiver::class.java).apply {
                action = ReminderAlarmContract.ACTION_NOTIFICATION_COMPLETE
                data = identity
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_ID, itemId)
                putExtra(ReminderAlarmContract.EXTRA_REVISION, item.revision)
                putExtra(ReminderAlarmContract.EXTRA_OCCURRENCE, occurrence)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snoozePending = PendingIntent.getBroadcast(
            context,
            notificationId + 2,
            Intent(context, ReminderAlarmReceiver::class.java).apply {
                action = ReminderAlarmContract.ACTION_NOTIFICATION_SNOOZE
                data = identity
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_ID, itemId)
                putExtra(ReminderAlarmContract.EXTRA_REVISION, item.revision)
                putExtra(ReminderAlarmContract.EXTRA_OCCURRENCE, occurrence)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, ReminderAlarmContract.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(item.title)
            .setContentText(item.notes.ifBlank { "Reminder due now" })
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, "Complete", completePending)
            .addAction(0, "Snooze 15m", snoozePending)
            .build()
        return try {
            manager.notify(itemId, notificationId, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }
}

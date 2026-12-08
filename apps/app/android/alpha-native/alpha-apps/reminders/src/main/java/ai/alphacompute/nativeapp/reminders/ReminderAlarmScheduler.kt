package ai.alphacompute.nativeapp.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.time.ZoneId

interface ReminderAlarmScheduler {
    fun schedule(item: ReminderItem, triggerAtMs: Long)
    fun cancel(itemId: String)
    fun syncAll(items: List<ReminderItem>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault())
}

object ReminderAlarmContract {
    const val CHANNEL_ID = "alpha_reminders_due"
    const val CHANNEL_NAME = "Reminders"
    const val ACTION_ALARM_FIRE = "ai.alphacompute.native.reminders.ACTION_ALARM_FIRE"
    const val ACTION_NOTIFICATION_COMPLETE = "ai.alphacompute.native.reminders.ACTION_NOTIFICATION_COMPLETE"
    const val ACTION_NOTIFICATION_SNOOZE = "ai.alphacompute.native.reminders.ACTION_NOTIFICATION_SNOOZE"
    const val EXTRA_REMINDER_ID = "reminder_id"
    const val EXTRA_REMINDER_TITLE = "reminder_title"
    const val EXTRA_REMINDER_NOTES = "reminder_notes"
    const val DEFAULT_SNOOZE_MINUTES = 15

    fun requestCodeFor(itemId: String): Int = (itemId.hashCode() and 0x0FFFFFFF) + 100
}

class AndroidReminderAlarmScheduler(
    private val context: Context,
) : ReminderAlarmScheduler {

    override fun schedule(item: ReminderItem, triggerAtMs: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = buildAlarmPendingIntent(context, item.id, item.title, item.notes)
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
        runCatching {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
            }
        }
    }

    override fun cancel(itemId: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = buildAlarmPendingIntent(context, itemId, "", "")
        runCatching { alarmManager.cancel(pending) }
        val notifications = context.getSystemService(NotificationManager::class.java)
        runCatching { notifications?.cancel(ReminderAlarmContract.requestCodeFor(itemId)) }
    }

    override fun syncAll(items: List<ReminderItem>, nowMs: Long, zone: ZoneId) {
        for (item in items) {
            val triggerAt = ReminderTimeMath.alertTriggerMs(item, zone)
            if (triggerAt != null && triggerAt > nowMs && !item.completed) {
                schedule(item, triggerAt)
            } else {
                cancel(item.id)
            }
        }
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

        fun buildAlarmPendingIntent(
            context: Context,
            itemId: String,
            title: String,
            notes: String,
        ): PendingIntent {
            val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
                action = ReminderAlarmContract.ACTION_ALARM_FIRE
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_ID, itemId)
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_TITLE, title)
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_NOTES, notes)
            }
            return PendingIntent.getBroadcast(
                context,
                ReminderAlarmContract.requestCodeFor(itemId),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appContext = context.applicationContext
        val database = AlphaRemindersDatabase(appContext)
        val persistence = SqliteRemindersPersistence(database)
        val scheduler = AndroidReminderAlarmScheduler(appContext)
        try {
            when (action) {
                Intent.ACTION_BOOT_COMPLETED -> {
                    val items = persistence.loadItems()
                    scheduler.syncAll(items, System.currentTimeMillis())
                }
                ReminderAlarmContract.ACTION_ALARM_FIRE -> {
                    val itemId = intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_ID) ?: return
                    val saved = persistence.loadItems().firstOrNull { it.id == itemId }
                    if (saved != null && saved.completed) return
                    val title = saved?.title ?: intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_TITLE)
                        ?: "Reminder"
                    val notes = saved?.notes ?: intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_NOTES).orEmpty()
                    postDueNotification(appContext, itemId, title, notes)
                    if (saved != null) {
                        persistence.upsertItem(saved.copy(notifiedAtMs = System.currentTimeMillis()))
                    }
                }
                ReminderAlarmContract.ACTION_NOTIFICATION_COMPLETE -> {
                    val itemId = intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_ID) ?: return
                    val saved = persistence.loadItems().firstOrNull { it.id == itemId }
                    if (saved != null) {
                        val now = System.currentTimeMillis()
                        val nextDate = saved.dueDate?.let { ReminderTimeMath.advanceRecurrenceDate(it, saved.recurrence) }
                        if (nextDate != null) {
                            val rolled = saved.copy(
                                dueDate = nextDate,
                                snoozedUntilMs = null,
                                notifiedAtMs = null,
                                revision = saved.revision + 1,
                                updatedAtMs = now,
                            )
                            persistence.upsertItem(rolled)
                            ReminderTimeMath.alertTriggerMs(rolled)?.let { scheduler.schedule(rolled, it) }
                        } else {
                            persistence.upsertItem(
                                saved.copy(
                                    completed = true,
                                    completedAtMs = now,
                                    snoozedUntilMs = null,
                                    revision = saved.revision + 1,
                                    updatedAtMs = now,
                                ),
                            )
                            scheduler.cancel(itemId)
                        }
                    } else {
                        scheduler.cancel(itemId)
                    }
                }
                ReminderAlarmContract.ACTION_NOTIFICATION_SNOOZE -> {
                    val itemId = intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_ID) ?: return
                    val now = System.currentTimeMillis()
                    val snoozeUntil = now + ReminderAlarmContract.DEFAULT_SNOOZE_MINUTES * 60_000L
                    val saved = persistence.loadItems().firstOrNull { it.id == itemId }
                    if (saved != null) {
                        val snoozed = saved.copy(
                            snoozedUntilMs = snoozeUntil,
                            notifiedAtMs = null,
                            revision = saved.revision + 1,
                            updatedAtMs = now,
                        )
                        persistence.upsertItem(snoozed)
                        scheduler.cancel(itemId)
                        scheduler.schedule(snoozed, snoozeUntil)
                    }
                }
            }
        } finally {
            database.close()
        }
    }

    private fun postDueNotification(context: Context, itemId: String, title: String, notes: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        AndroidReminderAlarmScheduler.ensureNotificationChannel(context)
        val notificationId = ReminderAlarmContract.requestCodeFor(itemId)
        val openIntent = Intent(context, RemindersActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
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
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_ID, itemId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snoozePending = PendingIntent.getBroadcast(
            context,
            notificationId + 2,
            Intent(context, ReminderAlarmReceiver::class.java).apply {
                action = ReminderAlarmContract.ACTION_NOTIFICATION_SNOOZE
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_ID, itemId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, ReminderAlarmContract.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(notes.ifBlank { "Reminder due now" })
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, "Complete", completePending)
            .addAction(0, "Snooze 15m", snoozePending)
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(notificationId, notification)
    }
}

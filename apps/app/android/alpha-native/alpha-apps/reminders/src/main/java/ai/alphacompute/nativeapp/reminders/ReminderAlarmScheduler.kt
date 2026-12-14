package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import ai.alphacompute.nativeapp.common.ipc.dispatchAlertWithAgent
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
    fun cancel(item: ReminderItem) = cancel(item.id)
    fun rearm(item: ReminderItem, triggerAtMs: Long) = schedule(item, triggerAtMs)

    fun sync(item: ReminderItem, nowMs: Long, zone: ZoneId, restoring: Boolean = false) {
        val trigger = ReminderTimeMath.alertTriggerMs(item, zone) ?: return cancel(item)
        if (item.notifiedAtMs != null) return
        val at = maxOf(trigger, nowMs)
        if (restoring) rearm(item, at) else schedule(item, at)
    }

    fun syncAll(items: List<ReminderItem>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()) {
        for (item in items) sync(item, nowMs, zone, restoring = true)
    }
}

internal enum class ReminderBannerAction(val broadcast: String) {
    COMPLETE(ReminderAlarmContract.ACTION_NOTIFICATION_COMPLETE),
    SNOOZE(ReminderAlarmContract.ACTION_NOTIFICATION_SNOOZE),
    DISMISS(ReminderAlarmContract.ACTION_NOTIFICATION_DISMISS),
}

object ReminderAlarmContract {
    const val CHANNEL_ID = "alpha_reminders_due"
    const val CHANNEL_NAME = "Reminders"
    const val ACTION_ALARM_FIRE = "ai.alphacompute.native.reminders.ACTION_ALARM_FIRE"
    const val ACTION_NOTIFICATION_COMPLETE = "ai.alphacompute.native.reminders.ACTION_NOTIFICATION_COMPLETE"
    const val ACTION_NOTIFICATION_SNOOZE = "ai.alphacompute.native.reminders.ACTION_NOTIFICATION_SNOOZE"
    const val ACTION_NOTIFICATION_DISMISS = "ai.alphacompute.native.reminders.ACTION_NOTIFICATION_DISMISS"
    const val EXTRA_REMINDER_ID = "reminder_id"
    const val EXTRA_REVISION = "reminder_revision"
    const val EXTRA_OCCURRENCE = "reminder_occurrence"
    const val DEFAULT_SNOOZE_MINUTES = 15

    fun requestCodeFor(itemId: String): Int = (itemId.hashCode() and 0x0FFFFFFF) + 100

    private fun waitingAt(item: ReminderItem, zone: ZoneId): Long? =
        if (item.notifiedAtMs == null) ReminderTimeMath.alertTriggerMs(item, zone) else null

    fun canFire(item: ReminderItem, now: Long, zone: ZoneId): Boolean =
        waitingAt(item, zone)?.let { it <= now } == true

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    internal fun dueOrRearm(item: ReminderItem, now: Long, zone: ZoneId, scheduler: ReminderAlarmScheduler): Boolean {
        val trigger = waitingAt(item, zone) ?: return false
        if (trigger <= now) return true
        scheduler.rearm(item, trigger)
        return false
    }

    fun matchesBanner(item: ReminderItem, revision: Int, occurrence: Long): Boolean =
        !item.completed && revision in 1 until Int.MAX_VALUE && occurrence > 0L &&
            item.revision == revision && item.notifiedAtMs == occurrence

    internal fun identity(wireId: String, revision: Int, occurrence: Long): Uri =
        Uri.fromParts("alpha-reminder", wireId, "$revision-$occurrence")

    internal fun matchesOpen(address: AlertAddress, item: ReminderItem, uri: Uri): Boolean {
        val occurrence = item.notifiedAtMs ?: return false
        return item.id == address.itemId && matchesBanner(item, item.revision, occurrence) &&
            uri == identity(address.wireId, item.revision, occurrence)
    }

    internal suspend fun applyBanner(
        action: ReminderBannerAction,
        saved: ReminderItem,
        revision: Int,
        occurrence: Long,
        now: Long,
        zone: ZoneId,
        persistence: RemindersPersistence,
        scheduler: ReminderAlarmScheduler,
        agent: RemindersAgentClient?,
    ) {
        if (!matchesBanner(saved, revision, occurrence) || agent?.isLive == false) return
        val updated = when (action) {
            ReminderBannerAction.COMPLETE -> complete(saved, now, zone)
            ReminderBannerAction.SNOOZE -> snooze(saved, maxOf(now, occurrence), DEFAULT_SNOOZE_MINUTES)
            ReminderBannerAction.DISMISS -> saved.copy(
                notifiedAtMs = maxOf(now, occurrence),
                updatedAtMs = now,
                revision = revision + 1,
            )
        }
        if (action == ReminderBannerAction.SNOOZE &&
            updated.snoozedUntilMs?.let(ReminderTimeMath::isValidSnooze) != true
        ) return
        val committed = persistence.atomic {
            if (!persistence.replaceCurrentItem(saved, updated)) return@atomic false
            persistence.saveUndo(null)
            true
        }
        if (!committed) return
        if (action == ReminderBannerAction.DISMISS) scheduler.cancel(saved.id) else scheduler.sync(updated, now, zone)
        if (agent == null || persistence.loadRevisions().items[saved.id] != revision) return
        val receipt = agent.syncBanner(action, saved, updated) ?: return
        if (!agent.isLive || !persistence.replaceCurrentItem(updated, receipt.item, receipt.version)) return
        if (ReminderTimeMath.alertTriggerMs(receipt.item, zone) != ReminderTimeMath.alertTriggerMs(updated, zone)) {
            scheduler.sync(receipt.item, now, zone)
        }
    }

    fun complete(item: ReminderItem, now: Long, zone: ZoneId = ZoneId.systemDefault()): ReminderItem {
        val next = ReminderTimeMath.nextOccurrence(item, now, zone)
        val nextDate = next?.first
        val due = ReminderTimeMath.dueEpochMs(item.copy(snoozedUntilMs = null), zone)
        val history = if (due == null) item.history else
            (item.history + ReminderCompletion(item.revision, due, now, next?.second ?: 0)).takeLast(32)
        return item.copy(
            dueDate = nextDate ?: item.dueDate,
            history = history,
            subtasks = if (nextDate == null) item.subtasks else item.subtasks.map { it.copy(done = false) },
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
    private val loadItem: (String) -> ReminderItem?,
) : ReminderAlarmScheduler {

    override fun schedule(item: ReminderItem, triggerAtMs: Long) {
        arm(item, triggerAtMs, retireBanner = true)
    }

    override fun rearm(item: ReminderItem, triggerAtMs: Long) {
        arm(item, triggerAtMs, retireBanner = false)
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    private fun arm(item: ReminderItem, triggerAtMs: Long, retireBanner: Boolean) = synchronized(gate(item.id)) {
        val saved = loadItem(item.id) ?: return@synchronized
        if (saved.notifiedAtMs != null) return@synchronized
        val trigger = ReminderTimeMath.alertTriggerMs(saved) ?: return@synchronized
        if (trigger != ReminderTimeMath.alertTriggerMs(item) || triggerAtMs < trigger) return@synchronized
        setAlarm(item.id, triggerAtMs, retireBanner)
    }

    private fun setAlarm(itemId: String, triggerAtMs: Long, retireBanner: Boolean) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val id = AlertAddress(ownerScope, itemId).wireId
        val pending = buildAlarmPendingIntent(context, id, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        if (retireBanner) clearNotification(context, id)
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

    override fun cancel(itemId: String) = disarm(itemId, null)

    override fun cancel(item: ReminderItem) = disarm(item.id, item)

    private fun disarm(itemId: String, expected: ReminderItem?) = synchronized(gate(itemId)) {
        val saved = loadItem(itemId)
        if (expected != null && saved != expected) return@synchronized
        if (saved != null && saved.notifiedAtMs == null && ReminderTimeMath.alertTriggerMs(saved) != null) return@synchronized
        val id = AlertAddress(ownerScope, itemId).wireId
        buildAlarmPendingIntent(context, id, PendingIntent.FLAG_NO_CREATE)?.let { pending ->
            context.getSystemService(AlarmManager::class.java)?.cancel(pending)
            pending.cancel()
        }
        clearNotification(context, id)
    }

    companion object {
        private val gates = Array(32) { Any() }
        private fun gate(id: String) = gates[ReminderAlarmContract.requestCodeFor(id) % gates.size]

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

        internal fun clearNotification(context: Context, id: String) {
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
        val wireId = intent.getStringExtra(ReminderAlarmContract.EXTRA_REMINDER_ID)
        dispatchAlertWithAgent(context, wireId, action) { owner, id, probe ->
            handle(context.applicationContext, intent, action, owner, id, probe?.let(::RemindersAgentClient))
        }
    }

    private suspend fun handle(
        appContext: Context,
        intent: Intent,
        action: String,
        owner: String?,
        itemId: String?,
        agent: RemindersAgentClient?,
    ) {
        val database = AlphaRemindersDatabase(appContext, owner)
        val persistence = SqliteRemindersPersistence(database)
        val scheduler = AndroidReminderAlarmScheduler(appContext, owner, persistence::loadItem)
        try {
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            if (itemId == null) {
                scheduler.syncAll(persistence.loadItems(), now, zone)
                return
            }
            val saved = persistence.loadItem(itemId) ?: return
            if (action == ReminderAlarmContract.ACTION_ALARM_FIRE) {
                if (!ReminderAlarmContract.dueOrRearm(saved, now, zone, scheduler)) return
                val ringing = saved.copy(notifiedAtMs = now)
                val notification = if (owner == null) ringing else ringing.copy(
                    id = AlertAddress(owner, ringing.id).wireId,
                    title = "Alpha reminder",
                    notes = "Open Reminders to view",
                )
                if (postDueNotification(appContext, notification) && !persistence.replaceCurrentItem(saved, ringing)) {
                    AndroidReminderAlarmScheduler.clearNotification(appContext, notification.id)
                }
                return
            }
            val control = ReminderBannerAction.entries.firstOrNull { it.broadcast == action } ?: return
            ReminderAlarmContract.applyBanner(
                control, saved,
                intent.getIntExtra(ReminderAlarmContract.EXTRA_REVISION, -1),
                intent.getLongExtra(ReminderAlarmContract.EXTRA_OCCURRENCE, -1L),
                now, zone, persistence, scheduler, agent,
            )
        } finally {
            database.close()
        }
    }

    private fun postDueNotification(context: Context, item: ReminderItem): Boolean {
        val occurrence = item.notifiedAtMs ?: return false
        val itemId = item.id
        val identity = ReminderAlarmContract.identity(itemId, item.revision, occurrence)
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
        fun control(button: ReminderBannerAction) = PendingIntent.getBroadcast(
            context,
            notificationId,
            Intent(context, ReminderAlarmReceiver::class.java).apply {
                action = button.broadcast
                data = identity
                putExtra(ReminderAlarmContract.EXTRA_REMINDER_ID, itemId)
                putExtra(ReminderAlarmContract.EXTRA_REVISION, item.revision)
                putExtra(ReminderAlarmContract.EXTRA_OCCURRENCE, occurrence)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismiss = control(ReminderBannerAction.DISMISS)
        val notification = NotificationCompat.Builder(context, ReminderAlarmContract.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(item.title)
            .setContentText(item.notes.ifBlank { "Reminder due now" })
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .setDeleteIntent(dismiss)
            .addAction(0, "Complete", control(ReminderBannerAction.COMPLETE))
            .addAction(0, "Snooze 15m", control(ReminderBannerAction.SNOOZE))
            .addAction(0, "Dismiss", dismiss)
            .build()
        return try {
            manager.notify(itemId, notificationId, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }
}

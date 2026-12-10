package ai.alphacompute.nativeapp.clock

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.time.ZoneId
import kotlin.math.abs

object ClockAlertContract {
    const val ACTION_ALARM_FIRE = "ai.alphacompute.native.clock.ACTION_ALARM_FIRE"
    const val ACTION_TIMER_FIRE = "ai.alphacompute.native.clock.ACTION_TIMER_FIRE"
    const val ACTION_NOTIFICATION_DISMISS = "ai.alphacompute.native.clock.ACTION_NOTIFICATION_DISMISS"
    const val ACTION_NOTIFICATION_SNOOZE = "ai.alphacompute.native.clock.ACTION_NOTIFICATION_SNOOZE"

    const val EXTRA_ALERT_ID = "alert_id"
    const val EXTRA_ALERT_KIND = "alert_kind"
    const val EXTRA_ALERT_TITLE = "alert_title"
    const val EXTRA_ALERT_VIBRATE = "alert_vibrate"

    const val CHANNEL_ALARM = "alpha_native_clock_alarm"
    const val CHANNEL_ALARM_VIBRATE = "alpha_native_clock_alarm_vibrate"
}

class AndroidClockAlertScheduler(context: Context) : ClockAlertScheduler {
    private val appContext = context.applicationContext
    private val alarmManager = appContext.getSystemService(AlarmManager::class.java)

    override fun canScheduleExactAlarms(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return alarmManager?.canScheduleExactAlarms() ?: false
    }

    override fun scheduleAlarm(alarm: AlarmRecord) {
        val manager = alarmManager ?: return
        if (!alarm.enabled || alarm.nextTriggerEpochMs <= 0L) {
            cancelAlarm(alarm.id)
            return
        }
        val pending = buildAlarmPendingIntent(
            action = ClockAlertContract.ACTION_ALARM_FIRE,
            id = alarm.id,
            title = alarm.label.ifBlank { AlarmScheduleCalculator.formatAlarmTime(alarm.hour, alarm.minute) },
            vibrate = alarm.vibrate,
            flags = PendingIntent.FLAG_UPDATE_CURRENT,
        ) ?: return

        val showIntent = PendingIntent.getActivity(
            appContext,
            requestCodeFor("show:${alarm.id}"),
            Intent(appContext, ClockActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        scheduleExactOrFallback(manager, alarm.nextTriggerEpochMs, showIntent, pending)
    }

    override fun cancelAlarm(alarmId: String) {
        val manager = alarmManager
        if (manager != null) {
            buildAlarmPendingIntent(
                action = ClockAlertContract.ACTION_ALARM_FIRE,
                id = alarmId,
                title = "",
                vibrate = false,
                flags = PendingIntent.FLAG_NO_CREATE,
            )?.let { existing ->
                manager.cancel(existing)
                existing.cancel()
            }
        }
        cancelNotification(appContext, alarmId)
        ClockRingerController.stopAlertInProcess(alarmId, appContext)
    }

    override fun scheduleTimer(timer: TimerRecord) {
        val manager = alarmManager ?: return
        if (timer.status != TimerStatus.RUNNING || timer.endEpochMs <= 0L) {
            cancelTimer(timer.id)
            return
        }
        val pending = buildAlarmPendingIntent(
            action = ClockAlertContract.ACTION_TIMER_FIRE,
            id = timer.id,
            title = timer.label.ifBlank { "Timer finished" },
            vibrate = true,
            flags = PendingIntent.FLAG_UPDATE_CURRENT,
        ) ?: return
        scheduleExactOrFallback(manager, timer.endEpochMs, null, pending)
    }

    override fun cancelTimer(timerId: String) {
        val manager = alarmManager
        if (manager != null) {
            buildAlarmPendingIntent(
                action = ClockAlertContract.ACTION_TIMER_FIRE,
                id = timerId,
                title = "",
                vibrate = false,
                flags = PendingIntent.FLAG_NO_CREATE,
            )?.let { existing ->
                manager.cancel(existing)
                existing.cancel()
            }
        }
        cancelNotification(appContext, timerId)
        ClockRingerController.stopAlertInProcess(timerId, appContext)
    }

    private fun scheduleExactOrFallback(
        manager: AlarmManager,
        triggerAtMs: Long,
        showIntent: PendingIntent?,
        operation: PendingIntent,
    ) {
        if (canScheduleExactAlarms()) {
            val exactOk = runCatching {
                if (showIntent != null) {
                    manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMs, showIntent), operation)
                } else {
                    manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
                }
                true
            }.getOrDefault(false)
            if (exactOk) return
        }
        runCatching {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
        }
    }

    private fun buildAlarmPendingIntent(
        action: String,
        id: String,
        title: String,
        vibrate: Boolean,
        flags: Int,
    ): PendingIntent? {
        val intent = Intent(appContext, ClockAlarmReceiver::class.java).apply {
            this.action = action
            data = Uri.parse("alpha-clock://$action/$id")
            putExtra(ClockAlertContract.EXTRA_ALERT_ID, id)
            putExtra(ClockAlertContract.EXTRA_ALERT_TITLE, title)
            putExtra(ClockAlertContract.EXTRA_ALERT_VIBRATE, vibrate)
        }
        return PendingIntent.getBroadcast(
            appContext,
            requestCodeFor("$action:$id"),
            intent,
            flags or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        fun requestCodeFor(key: String): Int = abs(key.hashCode()) and 0x7FFFFFFF

        fun notificationIdFor(id: String): Int = (abs(id.hashCode()) % 100_000) + 1000

        fun cancelNotification(context: Context, id: String) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.cancel(notificationIdFor(id))
        }

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val alarmAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val defaultSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            for (vibrate in listOf(false, true)) {
                val id = if (vibrate) ClockAlertContract.CHANNEL_ALARM_VIBRATE else ClockAlertContract.CHANNEL_ALARM
                if (nm.getNotificationChannel(id) != null) continue
                val channel = NotificationChannel(
                    id,
                    if (vibrate) "Alarms and timers (vibrate)" else "Alarms and timers",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    setSound(defaultSound, alarmAttrs)
                    enableVibration(vibrate)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(channel)
            }
        }
    }
}

enum class ClockVibrationUsage {
    ALARM,
}

interface ClockRingerBackend {
    fun startSound(ringtoneUri: String?)
    fun stopSound()
    fun startVibration(pattern: LongArray, repeatIndex: Int, usage: ClockVibrationUsage)
    fun stopVibration()
}

private class AndroidClockRingerBackend(context: Context) : ClockRingerBackend {
    private val appContext = context.applicationContext
    private var activeRingtone: Ringtone? = null

    override fun startSound(ringtoneUri: String?) {
        if (ringtoneUri == "silent") return
        val uri = ringtoneUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: return
        runCatching {
            val ringtone = RingtoneManager.getRingtone(appContext, uri) ?: return
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone.isLooping = true
            }
            ringtone.play()
            activeRingtone = ringtone
        }
    }

    override fun stopSound() {
        runCatching { activeRingtone?.stop() }
        activeRingtone = null
    }

    @Suppress("DEPRECATION")
    override fun startVibration(pattern: LongArray, repeatIndex: Int, usage: ClockVibrationUsage) {
        runCatching {
            val vibrator = ClockRingerController.resolveVibrator(appContext) ?: return
            if (!vibrator.hasVibrator()) return
            val effect = VibrationEffect.createWaveform(pattern, repeatIndex)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val vibrationAttrs = VibrationAttributes.Builder()
                    .setUsage(
                        when (usage) {
                            ClockVibrationUsage.ALARM -> VibrationAttributes.USAGE_ALARM
                        },
                    )
                    .build()
                vibrator.vibrate(effect, vibrationAttrs)
            } else {
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(
                        when (usage) {
                            ClockVibrationUsage.ALARM -> AudioAttributes.USAGE_ALARM
                        },
                    )
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                vibrator.vibrate(effect, audioAttrs)
            }
        }
    }

    override fun stopVibration() {
        ClockRingerController.cancelSystemVibrator(appContext)
    }
}

class ClockRingerController(
    private val backend: ClockRingerBackend,
) {
    constructor(context: Context) : this(AndroidClockRingerBackend(context))

    private var activeAlertId: String? = null
    private var activeVibrating: Boolean = false

    init {
        registerController(this)
    }

    val currentAlertId: String?
        @Synchronized get() = activeAlertId

    val isVibrating: Boolean
        @Synchronized get() = activeVibrating

    @Synchronized
    fun syncRinging(alert: RingingAlert?) {
        if (alert == null) {
            stop()
            return
        }
        if (activeAlertId == alert.id) return
        stop()
        activeAlertId = alert.id
        backend.startSound(alert.ringtoneUri)
        if (alert.vibrate) {
            activeVibrating = true
            backend.startVibration(ALARM_VIBRATION_PATTERN, 0, ClockVibrationUsage.ALARM)
        }
    }

    @Synchronized
    fun stop() {
        activeAlertId = null
        activeVibrating = false
        backend.stopSound()
        backend.stopVibration()
    }

    fun release() {
        stop()
        unregisterController(this)
    }

    companion object {
        val ALARM_VIBRATION_PATTERN: LongArray = longArrayOf(0L, 450L, 350L, 450L, 700L)
        private val registryLock = Any()
        private val activeControllers = LinkedHashSet<ClockRingerController>()

        private fun registerController(controller: ClockRingerController) {
            synchronized(registryLock) {
                activeControllers.add(controller)
            }
        }

        private fun unregisterController(controller: ClockRingerController) {
            synchronized(registryLock) {
                activeControllers.remove(controller)
            }
        }

        fun stopAlertInProcess(alertId: String, context: Context? = null) {
            val snapshot = synchronized(registryLock) { activeControllers.toList() }
            var otherActive = false
            for (controller in snapshot) {
                when (controller.currentAlertId) {
                    alertId -> controller.stop()
                    null -> Unit
                    else -> otherActive = true
                }
            }
            if (!otherActive && context != null) {
                cancelSystemVibrator(context)
            }
        }

        fun stopAllInProcess(context: Context? = null) {
            val snapshot = synchronized(registryLock) { activeControllers.toList() }
            for (controller in snapshot) {
                controller.stop()
            }
            if (context != null) {
                cancelSystemVibrator(context)
            }
        }

        internal fun cancelSystemVibrator(context: Context) {
            runCatching { resolveVibrator(context)?.cancel() }
        }

        @Suppress("DEPRECATION")
        internal fun resolveVibrator(context: Context): Vibrator? {
            val appContext = context.applicationContext
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                appContext.getSystemService(Vibrator::class.java)
            }
        }
    }
}

class ClockAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        val db = AlphaClockDatabase(context)
        val persistence = SqliteClockPersistence(db)
        val scheduler = AndroidClockAlertScheduler(context)
        try {
            when (action) {
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_MY_PACKAGE_REPLACED,
                AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
                -> rescheduleAll(persistence, scheduler)

                ClockAlertContract.ACTION_ALARM_FIRE -> {
                    val id = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID) ?: return
                    val alarm = persistence.loadAlarms().firstOrNull { it.id == id } ?: return
                    if (!shouldFireAlarm(alarm)) {
                        AndroidClockAlertScheduler.cancelNotification(context, id)
                        ClockRingerController.stopAlertInProcess(id, context)
                        return
                    }
                    persistence.upsertAlarm(alarm.copy(isRinging = true))
                    postRingingNotification(
                        context = context,
                        id = alarm.id,
                        kind = RingingAlert.Kind.ALARM,
                        title = alarm.label.ifBlank { "Alarm" },
                        subtitle = AlarmScheduleCalculator.formatAlarmTime(alarm.hour, alarm.minute),
                        vibrate = alarm.vibrate,
                    )
                }

                ClockAlertContract.ACTION_TIMER_FIRE -> {
                    val id = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID) ?: return
                    val timer = persistence.loadTimers().firstOrNull { it.id == id } ?: return
                    if (!shouldFireTimer(timer)) {
                        AndroidClockAlertScheduler.cancelNotification(context, id)
                        ClockRingerController.stopAlertInProcess(id, context)
                        return
                    }
                    persistence.upsertTimer(
                        timer.copy(
                            remainingMs = 0L,
                            endEpochMs = System.currentTimeMillis(),
                            status = TimerStatus.RINGING,
                        ),
                    )
                    postRingingNotification(
                        context = context,
                        id = timer.id,
                        kind = RingingAlert.Kind.TIMER,
                        title = timer.label.ifBlank { "Timer finished" },
                        subtitle = AlarmScheduleCalculator.formatTimerDuration(timer.durationMs),
                        vibrate = true,
                    )
                }

                ClockAlertContract.ACTION_NOTIFICATION_DISMISS -> {
                    val id = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID) ?: return
                    val kind = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_KIND)
                    val store = ClockStore(persistence = persistence, scheduler = scheduler)
                    if (kind == RingingAlert.Kind.TIMER.name) {
                        store.dismissTimer(id)
                    } else {
                        store.dismissAlarm(id)
                    }
                    ClockRingerController.stopAlertInProcess(id, context)
                    AndroidClockAlertScheduler.cancelNotification(context, id)
                }

                ClockAlertContract.ACTION_NOTIFICATION_SNOOZE -> {
                    val id = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID) ?: return
                    val store = ClockStore(persistence = persistence, scheduler = scheduler)
                    store.snoozeAlarm(id)
                    ClockRingerController.stopAlertInProcess(id, context)
                    AndroidClockAlertScheduler.cancelNotification(context, id)
                }
            }
        } finally {
            db.close()
        }
    }

    private fun rescheduleAll(
        persistence: ClockPersistence,
        scheduler: ClockAlertScheduler,
    ) {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        for (alarm in persistence.loadAlarms()) {
            if (!alarm.enabled) continue
            val next = AlarmScheduleCalculator.computeNextTriggerEpochMs(
                hour = alarm.hour,
                minute = alarm.minute,
                daysMask = alarm.daysMask,
                afterEpochMs = now,
                zone = zone,
            )
            val updated = alarm.copy(nextTriggerEpochMs = next)
            persistence.upsertAlarm(updated)
            scheduler.scheduleAlarm(updated)
        }
        for (timer in persistence.loadTimers()) {
            if (timer.status == TimerStatus.RUNNING && timer.endEpochMs > now) {
                scheduler.scheduleTimer(timer)
            }
        }
    }

    private fun postRingingNotification(
        context: Context,
        id: String,
        kind: RingingAlert.Kind,
        title: String,
        subtitle: String,
        vibrate: Boolean,
    ) {
        AndroidClockAlertScheduler.ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channelId = if (vibrate) {
            ClockAlertContract.CHANNEL_ALARM_VIBRATE
        } else {
            ClockAlertContract.CHANNEL_ALARM
        }
        val openIntent = Intent(context, ClockActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(ClockAlertContract.EXTRA_ALERT_ID, id)
            putExtra(ClockAlertContract.EXTRA_ALERT_KIND, kind.name)
        }
        val fullScreenPending = PendingIntent.getActivity(
            context,
            AndroidClockAlertScheduler.requestCodeFor("fs:$id"),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissIntent = Intent(context, ClockAlarmReceiver::class.java).apply {
            action = ClockAlertContract.ACTION_NOTIFICATION_DISMISS
            putExtra(ClockAlertContract.EXTRA_ALERT_ID, id)
            putExtra(ClockAlertContract.EXTRA_ALERT_KIND, kind.name)
        }
        val dismissPending = PendingIntent.getBroadcast(
            context,
            AndroidClockAlertScheduler.requestCodeFor("dismiss:$id"),
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenPending, true)
            .setContentIntent(fullScreenPending)
            .addAction(
                Notification.Action.Builder(null, "Dismiss", dismissPending).build(),
            )

        if (kind == RingingAlert.Kind.ALARM) {
            val snoozeIntent = Intent(context, ClockAlarmReceiver::class.java).apply {
                action = ClockAlertContract.ACTION_NOTIFICATION_SNOOZE
                putExtra(ClockAlertContract.EXTRA_ALERT_ID, id)
            }
            val snoozePending = PendingIntent.getBroadcast(
                context,
                AndroidClockAlertScheduler.requestCodeFor("snooze:$id"),
                snoozeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                Notification.Action.Builder(null, "Snooze", snoozePending).build(),
            )
        }

        runCatching {
            nm.notify(AndroidClockAlertScheduler.notificationIdFor(id), builder.build())
        }
    }

    companion object {
        internal fun shouldFireAlarm(alarm: AlarmRecord?): Boolean = alarm != null && alarm.enabled

        internal fun shouldFireTimer(timer: TimerRecord?): Boolean = timer != null && timer.status == TimerStatus.RUNNING
    }
}

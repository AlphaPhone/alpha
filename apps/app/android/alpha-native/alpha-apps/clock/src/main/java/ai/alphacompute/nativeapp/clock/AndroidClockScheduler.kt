package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import ai.alphacompute.nativeapp.common.ipc.dispatchAlertWithAgent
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
import androidx.core.content.edit
import androidx.core.net.toUri
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

object ClockAlertContract {
    const val ACTION_ALARM_FIRE = "ai.alphacompute.native.clock.ACTION_ALARM_FIRE"
    const val ACTION_TIMER_FIRE = "ai.alphacompute.native.clock.ACTION_TIMER_FIRE"
    const val ACTION_NOTIFICATION_DISMISS = "ai.alphacompute.native.clock.ACTION_NOTIFICATION_DISMISS"
    const val ACTION_NOTIFICATION_SNOOZE = "ai.alphacompute.native.clock.ACTION_NOTIFICATION_SNOOZE"

    const val EXTRA_ALERT_ID = "alert_id"
    const val EXTRA_OCCURRENCE = "alert_occurrence"
    const val EXTRA_ALERT_KIND = "alert_kind"
    const val EXTRA_ALERT_TITLE = "alert_title"
    const val EXTRA_ALERT_VIBRATE = "alert_vibrate"

    const val CHANNEL_ALARM = "alpha_native_clock_alarm"
    const val CHANNEL_ALARM_VIBRATE = "alpha_native_clock_alarm_vibrate"
    const val CHANNEL_ALARM_RINGING = "alpha_native_clock_alarm_ringing"
}

class AndroidClockAlertScheduler(context: Context, private val ownerScope: String? = null) : ClockAlertScheduler {
    fun wireId(id: String) = AlertAddress(ownerScope, id).wireId
    private val appContext = context.applicationContext
    private val alarmManager = appContext.getSystemService(AlarmManager::class.java)

    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    private val zoneChange get() = appContext.getSharedPreferences("clock_zone_change", Context.MODE_PRIVATE)

    internal fun noteZoneChange(zone: ZoneId, now: Long) {
        if (zoneChangedAt(zone) == null) {
            zoneChange.edit { putString("zone", zone.id).putLong("since", now) }
        }
    }

    override fun zoneChangedAt(zone: ZoneId): Long? {
        val recorded = zoneChange.all
        return if (recorded["zone"] == zone.id) recorded["since"] as? Long else null
    }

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
            id = wireId(alarm.id),
            title = if (ownerScope != null) "Alarm" else alarm.label,
            vibrate = alarm.vibrate,
            flags = PendingIntent.FLAG_UPDATE_CURRENT,
        ) ?: return

        if (alarm.isRinging) {
            scheduleExactOrFallback(manager, alarm.nextTriggerEpochMs + ClockStore.MAX_RINGING_AGE_MS, null, pending)
            return
        }

        scheduleExactOrFallback(manager, alarm.nextTriggerEpochMs, alarmShortcut(alarm.id), pending)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    internal fun alarmShortcut(alarmId: String): PendingIntent? {
        val id = wireId(alarmId)
        return PendingIntent.getActivity(
            appContext,
            requestCodeFor("show:$id"),
            Intent(appContext, ClockActivity::class.java).apply {
                data = Uri.fromParts("alpha-clock", id, "show")
                putExtra(ClockAlertContract.EXTRA_ALERT_ID, id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    override fun cancelAlarm(alarmId: String) {
        val manager = alarmManager
        if (manager != null) {
            buildAlarmPendingIntent(
                action = ClockAlertContract.ACTION_ALARM_FIRE,
                id = wireId(alarmId),
                title = "",
                vibrate = false,
                flags = PendingIntent.FLAG_NO_CREATE,
            )?.let { existing ->
                manager.cancel(existing)
                existing.cancel()
            }
        }
        stopAlert(wireId(alarmId), RingingAlert.Kind.ALARM)
    }

    override fun scheduleTimer(timer: TimerRecord) {
        val manager = alarmManager ?: return
        if (!ClockAlarmReceiver.shouldScheduleTimer(timer, restoreRinging = true)) {
            cancelTimer(timer.id)
            return
        }
        val pending = buildAlarmPendingIntent(
            action = ClockAlertContract.ACTION_TIMER_FIRE,
            id = wireId(timer.id),
            title = if (ownerScope != null) "Timer" else timer.label,
            vibrate = true,
            flags = PendingIntent.FLAG_UPDATE_CURRENT,
            restoredOccurrence = if (timer.status == TimerStatus.RINGING) timer.endEpochMs else 0L,
        ) ?: return
        val trigger = if (timer.status == TimerStatus.RINGING) System.currentTimeMillis() else timer.endEpochMs
        scheduleExactOrFallback(manager, trigger, null, pending)
    }

    override fun cancelTimer(timerId: String) {
        val manager = alarmManager
        if (manager != null) {
            buildAlarmPendingIntent(
                action = ClockAlertContract.ACTION_TIMER_FIRE,
                id = wireId(timerId),
                title = "",
                vibrate = false,
                flags = PendingIntent.FLAG_NO_CREATE,
            )?.let { existing ->
                manager.cancel(existing)
                existing.cancel()
            }
        }
        stopAlert(wireId(timerId), RingingAlert.Kind.TIMER)
    }

    private fun stopAlert(id: String, kind: RingingAlert.Kind) {
        val notificationId = prepareNotificationId(appContext, id, kind)
        appContext.getSystemService(NotificationManager::class.java)?.cancel(fallbackTag(id, kind), notificationId)
        ClockAlarmForegroundService.stopRinging(appContext, id, kind)
        ClockRingerController.stopAlertInProcess(id, appContext, kind)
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
        restoredOccurrence: Long = 0L,
    ): PendingIntent? {
        val intent = Intent(appContext, ClockAlarmReceiver::class.java).apply {
            this.action = action
            data = "alpha-clock://$action/$id".toUri()
            putExtra(ClockAlertContract.EXTRA_ALERT_ID, id)
            putExtra(ClockAlertContract.EXTRA_ALERT_TITLE, title)
            putExtra(ClockAlertContract.EXTRA_ALERT_VIBRATE, vibrate)
            if (restoredOccurrence > 0L) putExtra(ClockAlertContract.EXTRA_OCCURRENCE, restoredOccurrence)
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

        // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
        internal fun fallbackTag(id: String, kind: RingingAlert.Kind) = "clock:$kind:$id"

        internal fun prepareNotificationId(context: Context, id: String, kind: RingingAlert.Kind): Int {
            val legacyId = notificationIdFor(id)
            val alarm = kind == RingingAlert.Kind.ALARM
            val currentId = if (alarm) legacyId else (abs(id.hashCode().toLong()) % 100_000L).toInt() + 101_000
            val nm = context.getSystemService(NotificationManager::class.java) ?: return currentId
            runCatching {
                val actions = if (alarm) 2 else 1
                for (row in nm.activeNotifications) {
                    if (row.tag != null || (row.id != legacyId && row.id != currentId)) continue
                    val legacy = row.notification
                    if (legacy.category == Notification.CATEGORY_ALARM && legacy.actions?.size == actions &&
                        legacy.flags and Notification.FLAG_FOREGROUND_SERVICE == 0
                    ) nm.cancel(row.id)
                }
            }
            return currentId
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
            if (nm.getNotificationChannel(ClockAlertContract.CHANNEL_ALARM_RINGING) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        ClockAlertContract.CHANNEL_ALARM_RINGING,
                        "Ringing alarms and timers",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    },
                )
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
        val uri = ringtoneUri?.let { runCatching { it.toUri() }.getOrNull() }
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: return
        runCatching {
            val ringtone = RingtoneManager.getRingtone(appContext, uri) ?: return
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            ringtone.isLooping = true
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

    private var activeAlert: ClockAlertIdentity? = null
    private var activeVibrating: Boolean = false

    init {
        registerController(this)
    }

    val currentAlertId: String?
        @Synchronized get() = activeAlert?.wireId

    val isVibrating: Boolean
        @Synchronized get() = activeVibrating

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Synchronized
    fun syncRinging(alert: RingingAlert?): Boolean {
        if (alert == null) {
            stop()
            return false
        }
        val identity = ClockAlertIdentity(alert.id, alert.kind, alert.occurrenceMs)
        if (identity == activeAlert || identity == muted.value) return false
        muted.value = null
        stop()
        activeAlert = identity
        backend.startSound(alert.ringtoneUri)
        if (alert.vibrate) {
            activeVibrating = true
            backend.startVibration(ALARM_VIBRATION_PATTERN, 0, ClockVibrationUsage.ALARM)
        }
        return true
    }

    @Synchronized
    fun stop() {
        if (activeAlert == null) return
        activeAlert = null
        backend.stopSound()
        if (activeVibrating) backend.stopVibration()
        activeVibrating = false
    }

    fun release() {
        stop()
        unregisterController(this)
    }

    companion object {
        val ALARM_VIBRATION_PATTERN: LongArray = longArrayOf(0L, 450L, 350L, 450L, 700L)
        private val registryLock = Any()
        private val activeControllers = LinkedHashSet<ClockRingerController>()

        private val muted = MutableStateFlow<ClockAlertIdentity?>(null)
        internal val mutedAlert = muted.asStateFlow()

        internal fun mute(identity: ClockAlertIdentity) {
            muted.value = identity
            val snapshot = synchronized(registryLock) { activeControllers.toList() }
            for (controller in snapshot) {
                synchronized(controller) {
                    if (controller.activeAlert == identity) controller.stop()
                }
            }
        }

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

        fun stopAlertInProcess(alertId: String, context: Context? = null, kind: RingingAlert.Kind? = null) {
            fun matches(alert: ClockAlertIdentity) = alert.wireId == alertId && (kind == null || alert.kind == kind)
            muted.update { it?.takeUnless(::matches) }
            val snapshot = synchronized(registryLock) { activeControllers.toList() }
            var otherActive = false
            for (controller in snapshot) {
                synchronized(controller) {
                    val active = controller.activeAlert ?: return@synchronized
                    if (matches(active)) controller.stop() else otherActive = true
                }
            }
            if (!otherActive && context != null) {
                cancelSystemVibrator(context)
            }
        }

        fun stopAllInProcess(context: Context? = null) {
            muted.value = null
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
        val change = if (action == Intent.ACTION_TIMEZONE_CHANGED) ZoneId.systemDefault() to System.currentTimeMillis() else null
        dispatchAlertWithAgent(context, intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID), action) { owner, id, _ ->
            if (change != null && owner == null) AndroidClockAlertScheduler(context).noteZoneChange(change.first, change.second)
            handle(context.applicationContext, intent, action, owner, id)
        }
    }

    private suspend fun handle(context: Context, intent: Intent, action: String, owner: String?, itemId: String?) {
        val db = AlphaClockDatabase(context, owner)
        val persistence = SqliteClockPersistence(db)
        val scheduler = AndroidClockAlertScheduler(context, owner)
        try {
            if (itemId == null) {
                rescheduleAll(persistence, scheduler, action)
                return
            }
            val id = itemId
            when (action) {
                ClockAlertContract.ACTION_ALARM_FIRE -> {
                    val now = System.currentTimeMillis()
                    val zone = ZoneId.systemDefault()
                    val alarm = alarmForDelivery(persistence, scheduler, id, now, zone) ?: return
                    if (alarm.timedOutAt(now)) {
                        val settled = alarm.finishOccurrence(now, zone, missed = true)
                        persistence.upsertAlarm(settled)
                        scheduler.cancelAlarm(id)
                        if (settled.enabled) scheduler.scheduleAlarm(settled)
                        return
                    }
                    if (!shouldFireAlarm(alarm, now)) return
                    val ringing = alarm.copy(isRinging = true, missed = false)
                    persistence.upsertAlarm(ringing)
                    scheduler.scheduleAlarm(ringing)
                    startRingingOrNotify(
                        context = context,
                        request = ClockAlarmAudioRequest(
                            id = scheduler.wireId(alarm.id),
                            occurrenceMs = alarm.nextTriggerEpochMs,
                            kind = RingingAlert.Kind.ALARM,
                            title = if (owner == null) alarm.label.ifBlank { "Alarm" } else "Alpha alarm",
                            subtitle = AlarmScheduleCalculator.formatAlarmTime(alarm.hour, alarm.minute),
                            ringtoneUri = alarm.ringtoneUri,
                            vibrate = alarm.vibrate,
                        ),
                    )
                }

                ClockAlertContract.ACTION_TIMER_FIRE -> {
                    val timer = persistence.loadTimers().firstOrNull { it.id == id } ?: return
                    val now = System.currentTimeMillis()
                    val restored = intent.getLongExtra(ClockAlertContract.EXTRA_OCCURRENCE, 0L)
                    if (!shouldFireTimer(timer, now, restored)) return
                    if (timer.status == TimerStatus.RUNNING) persistence.upsertTimer(timer.at(now))
                    startRingingOrNotify(
                        context = context,
                        request = ClockAlarmAudioRequest(
                            id = scheduler.wireId(timer.id),
                            occurrenceMs = timer.endEpochMs,
                            kind = RingingAlert.Kind.TIMER,
                            title = if (owner == null) timer.label.ifBlank { "Timer finished" } else "Alpha timer",
                            subtitle = AlarmScheduleCalculator.formatTimerDuration(timer.durationMs),
                            ringtoneUri = null,
                            vibrate = true,
                        ),
                    )
                }

                ClockAlertContract.ACTION_NOTIFICATION_DISMISS,
                ClockAlertContract.ACTION_NOTIFICATION_SNOOZE,
                -> {
                    val kind = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_KIND) ?: return
                    val occurrence = intent.getLongExtra(ClockAlertContract.EXTRA_OCCURRENCE, 0L)
                    val snooze = action == ClockAlertContract.ACTION_NOTIFICATION_SNOOZE
                    if (runCatching { db.writableDatabase }.isFailure) return
                    withContext(Dispatchers.Main.immediate) {
                        commitControl(persistence, scheduler, id, kind, occurrence, snooze)
                    }
                }
            }
        } finally {
            db.close()
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    internal fun rescheduleAll(
        persistence: ClockPersistence,
        scheduler: ClockAlertScheduler,
        action: String,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        val clockChanged = action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED
        val restoreRinging = action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED
        for (alarm in persistence.loadAlarmsInZone(now, zone, scheduler)) {
            if (!alarm.enabled) continue
            val snooze = if (clockChanged) persistence.loadMeta(snoozeKey(alarm.id))?.toLongOrNull() else null
            val updated = restoreAlarm(alarm, now, zone, clockChanged, snooze, restoreRinging)
            if (updated != alarm) persistence.upsertAlarm(updated)
            if (!updated.enabled || (alarm.isRinging && !updated.isRinging)) scheduler.cancelAlarm(updated.id)
            if (updated.enabled) scheduler.scheduleAlarm(updated)
        }
        for (timer in persistence.loadTimers()) {
            val current = if (restoreRinging && timer.status == TimerStatus.RINGING) timer.at(now) else timer
            if (current != timer) persistence.upsertTimer(current)
            if (shouldScheduleTimer(current, restoreRinging)) scheduler.scheduleTimer(current)
        }
    }

    private fun startRingingOrNotify(
        context: Context,
        request: ClockAlarmAudioRequest,
    ) {
        if (!ClockAlarmForegroundService.startRinging(context, request)) {
            ClockAlarmNotificationFactory.postFallbackNotification(context, request)
        }
    }

    companion object {
        // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
        internal fun alarmForDelivery(
            persistence: ClockPersistence, scheduler: ClockAlertScheduler, id: String, now: Long, zone: ZoneId,
        ): AlarmRecord? = persistence.loadAlarmsInZone(now, zone, scheduler) { moved ->
            if (moved.id != id || moved.nextTriggerEpochMs > now) scheduler.scheduleAlarm(moved)
        }.firstOrNull { it.id == id }

        internal fun shouldFireAlarm(alarm: AlarmRecord?, now: Long): Boolean =
            alarm != null && alarm.enabled && !alarm.isRinging && alarm.nextTriggerEpochMs in 1L..now &&
                !alarm.timedOutAt(now)

        internal fun shouldScheduleTimer(timer: TimerRecord, restoreRinging: Boolean): Boolean =
            timer.endEpochMs > 0L && (timer.status == TimerStatus.RUNNING ||
                (restoreRinging && timer.status == TimerStatus.RINGING))

        internal fun shouldFireTimer(timer: TimerRecord?, now: Long, restoredOccurrence: Long = 0L): Boolean {
            if (timer == null) return false
            if (restoredOccurrence > 0L) {
                return timer.status == TimerStatus.RINGING && timer.endEpochMs == restoredOccurrence
            }
            return timer.status == TimerStatus.RUNNING && timer.endEpochMs in 1L..now
        }

        internal fun commitControl(
            persistence: SqliteClockPersistence, scheduler: ClockAlertScheduler,
            id: String, kind: String, occurrence: Long, snooze: Boolean,
        ): Boolean {
            val target = RingingAlert.Kind.entries.firstOrNull { it.name == kind } ?: return false
            val store = persistence.commitNotification(id, target) {
                applyControl(it, id, kind, occurrence, snooze, publish = false)
            } ?: return false
            store.publishNotificationEdit()
            if (target == RingingAlert.Kind.TIMER) {
                scheduler.cancelTimer(id)
            } else {
                scheduler.cancelAlarm(id)
                store.uiState.value.alarms.singleOrNull { it.id == id && it.enabled }?.let(scheduler::scheduleAlarm)
            }
            return true
        }

        internal fun applyControl(
            store: ClockStore, id: String, kind: String, occurrence: Long, snooze: Boolean, publish: Boolean = true,
        ): Boolean {
            if (occurrence <= 0L) return false
            val state = store.uiState.value
            val accepted = when (kind) {
                RingingAlert.Kind.TIMER.name -> !snooze && state.timers.any {
                    it.id == id && it.status == TimerStatus.RINGING && it.endEpochMs == occurrence
                } && store.dismissTimer(id)
                RingingAlert.Kind.ALARM.name -> state.alarms.any {
                    it.id == id && it.isRinging && it.nextTriggerEpochMs == occurrence
                } && if (snooze) store.snoozeAlarm(id) else store.dismissAlarm(id)
                else -> false
            }
            if (accepted) {
                store.noteNotificationEdit()
                if (publish) store.publishNotificationEdit()
            }
            return accepted
        }

        internal fun restoreAlarm(
            alarm: AlarmRecord,
            now: Long,
            zone: ZoneId,
            clockChanged: Boolean,
            snooze: Long?,
            restoreRinging: Boolean = false,
        ): AlarmRecord {
            if (!alarm.enabled) return alarm
            if (alarm.timedOutAt(now)) return alarm.finishOccurrence(now, zone, missed = true)
            if (alarm.isRinging && !restoreRinging) return alarm
            if (alarm.nextTriggerEpochMs in 1L..now) return alarm.copy(isRinging = false)
            if (alarm.isRinging) return alarm.finishOccurrence(now, zone, missed = true)
            if (alarm.nextTriggerEpochMs > now && (!clockChanged || alarm.nextTriggerEpochMs == snooze)) return alarm
            val next = AlarmScheduleCalculator.computeNextTriggerEpochMs(
                hour = alarm.hour,
                minute = alarm.minute,
                daysMask = alarm.daysMask,
                afterEpochMs = now,
                zone = zone,
            )
            return alarm.copy(isRinging = false, nextTriggerEpochMs = next)
        }
    }
}

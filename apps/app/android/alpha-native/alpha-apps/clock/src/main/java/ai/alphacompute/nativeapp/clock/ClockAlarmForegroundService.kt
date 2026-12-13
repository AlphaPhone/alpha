package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class ClockAlertIdentity(val wireId: String, val kind: RingingAlert.Kind, val occurrenceMs: Long)

data class ClockAlarmAudioRequest(
    val id: String,
    val kind: RingingAlert.Kind,
    val title: String,
    val subtitle: String,
    val ringtoneUri: String?,
    val vibrate: Boolean,
    val occurrenceMs: Long = 0L,
) {
    internal val identity = ClockAlertIdentity(id, kind, occurrenceMs)

    internal fun silenceAfter(now: Long): Long? {
        if (kind != RingingAlert.Kind.ALARM) return null
        val limit = ClockStore.MAX_RINGING_AGE_MS
        return if (occurrenceMs <= 0L) limit else (limit - (now - occurrenceMs).coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    fun toRingingAlert(): RingingAlert = RingingAlert(
        id = id,
        kind = kind,
        title = title,
        subtitle = subtitle,
        ringtoneUri = ringtoneUri,
        vibrate = vibrate,
        occurrenceMs = occurrenceMs,
    )
}

class ClockAlarmPlaybackCoordinator(
    private val ringer: ClockRingerController,
) {
    private var foregroundServiceAlertId: String? = null

    @Synchronized
    fun onForegroundServicePromoted(request: ClockAlarmAudioRequest): Boolean {
        val alreadyRinging = foregroundServiceAlertId == request.id && ringer.currentAlertId == request.id
        foregroundServiceAlertId = request.id
        if (alreadyRinging) return false
        ringer.syncRinging(request.toRingingAlert())
        return true
    }

    @Synchronized
    fun stopAlert(alertId: String? = null) {
        val matchesFgs = alertId == null || foregroundServiceAlertId == alertId
        if (matchesFgs) {
            foregroundServiceAlertId = null
        }
        if (alertId == null || ringer.currentAlertId == alertId) {
            ringer.stop()
        }
    }
}

object ClockAlarmNotificationFactory {
    fun build(
        context: Context,
        request: ClockAlarmAudioRequest,
        channelId: String,
    ): Notification {
        AndroidClockAlertScheduler.ensureChannels(context)
        val id = request.id
        val kind = request.kind
        fun alertIntent(target: Class<*>) = Intent(context, target).apply {
            data = Uri.fromParts("alpha-clock", id, "${kind.name}-${request.occurrenceMs}")
            putExtra(ClockAlertContract.EXTRA_ALERT_ID, id)
            putExtra(ClockAlertContract.EXTRA_ALERT_KIND, kind.name)
            putExtra(ClockAlertContract.EXTRA_OCCURRENCE, request.occurrenceMs)
        }

        val openIntent = alertIntent(ClockActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val fullScreenPending = PendingIntent.getActivity(
            context,
            AndroidClockAlertScheduler.requestCodeFor("fs:$id"),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissIntent = alertIntent(ClockAlarmReceiver::class.java).apply {
            action = ClockAlertContract.ACTION_NOTIFICATION_DISMISS
        }
        val dismissPending = PendingIntent.getBroadcast(
            context,
            AndroidClockAlertScheduler.requestCodeFor("dismiss:$id"),
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(request.title)
            .setContentText(request.subtitle)
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenPending, true)
            .setContentIntent(fullScreenPending)
            .addAction(
                Notification.Action.Builder(null, "Dismiss", dismissPending).build(),
            )

        if (kind == RingingAlert.Kind.ALARM) {
            val snoozeIntent = alertIntent(ClockAlarmReceiver::class.java).apply {
                action = ClockAlertContract.ACTION_NOTIFICATION_SNOOZE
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
        return builder.build()
    }

    fun postFallbackNotification(
        context: Context,
        request: ClockAlarmAudioRequest,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channelId = if (request.vibrate) {
            ClockAlertContract.CHANNEL_ALARM_VIBRATE
        } else {
            ClockAlertContract.CHANNEL_ALARM
        }
        val notification = build(context, request, channelId)
        runCatching {
            nm.notify(AndroidClockAlertScheduler.notificationIdFor(request.id), notification)
        }
    }
}

class ClockAlarmForegroundService : Service() {
    private lateinit var ringer: ClockRingerController
    private lateinit var coordinator: ClockAlarmPlaybackCoordinator
    private val scope = MainScope()
    private var ownerWatch: Job? = null
    private var silenceAlarm: Job? = null

    override fun onCreate() {
        super.onCreate()
        ringer = ClockRingerController(applicationContext)
        coordinator = ClockAlarmPlaybackCoordinator(ringer)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_RINGING) {
            val stopId = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID)
            val ringingId = activeAlert?.wireId
            if (stopId == null || ringingId == null || stopId == ringingId) {
                ownerWatch?.cancel()
                silenceAlarm?.cancel()
                coordinator.stopAlert(null)
                activeAlert = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }

        val id = intent?.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID).orEmpty()
        val kindName = intent?.getStringExtra(ClockAlertContract.EXTRA_ALERT_KIND)
        val kind = RingingAlert.Kind.entries.firstOrNull { it.name == kindName } ?: RingingAlert.Kind.ALARM
        val request = ClockAlarmAudioRequest(
            id = id,
            kind = kind,
            occurrenceMs = intent?.getLongExtra(ClockAlertContract.EXTRA_OCCURRENCE, 0L) ?: 0L,
            title = intent?.getStringExtra(ClockAlertContract.EXTRA_ALERT_TITLE).orEmpty()
                .ifBlank { if (kind == RingingAlert.Kind.TIMER) "Timer finished" else "Alarm" },
            subtitle = intent?.getStringExtra(EXTRA_ALERT_SUBTITLE).orEmpty(),
            ringtoneUri = intent?.getStringExtra(EXTRA_RINGTONE_URI),
            vibrate = intent?.getBooleanExtra(ClockAlertContract.EXTRA_ALERT_VIBRATE, true) ?: true,
        )
        ServiceCompat.startForeground(
            this,
            AndroidClockAlertScheduler.notificationIdFor(request.id),
            ClockAlarmNotificationFactory.build(this, request, ClockAlertContract.CHANNEL_ALARM_RINGING),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        if (id.isBlank()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        activeAlert = request.identity
        ownerWatch?.cancel()
        silenceAlarm?.cancel()
        request.silenceAfter(System.currentTimeMillis())?.let { remaining ->
            if (remaining == 0L) {
                silence(request.identity)
                return START_NOT_STICKY
            }
            silenceAlarm = scope.launch {
                delay(remaining)
                silence(request.identity)
            }
        }
        coordinator.onForegroundServicePromoted(request)
        AlertAddress.parse(request.id)?.ownerScope?.let { owner ->
            ownerWatch = scope.launch {
                val probe = AndroidBinderBrokerProbe(applicationContext)
                try {
                    if (probe.tryBind({}, {})) {
                        val first = withTimeoutOrNull(3_000L) { probe.alertSession.first { it != null } }
                        if (first?.ownerScope == owner) probe.alertSession.first { it?.ownerScope != owner }
                    }
                    silence(request.identity)
                } finally {
                    probe.unbind()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun silence(identity: ClockAlertIdentity) {
        if (activeAlert != identity) return
        coordinator.stopAlert(identity.wireId)
        activeAlert = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        coordinator.stopAlert(null)
        ringer.release()
        activeAlert = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_RINGING = "ai.alphacompute.native.clock.ACTION_START_RINGING"
        const val ACTION_STOP_RINGING = "ai.alphacompute.native.clock.ACTION_STOP_RINGING"
        const val EXTRA_ALERT_SUBTITLE = "alert_subtitle"
        const val EXTRA_RINGTONE_URI = "alert_ringtone_uri"

        @Volatile
        private var activeAlert: ClockAlertIdentity? = null

        fun isRingingAlert(wireId: String, alert: RingingAlert): Boolean =
            activeAlert == ClockAlertIdentity(wireId, alert.kind, alert.occurrenceMs)

        fun buildStartIntent(context: Context, request: ClockAlarmAudioRequest): Intent {
            return Intent(context, ClockAlarmForegroundService::class.java).apply {
                action = ACTION_START_RINGING
                putExtra(ClockAlertContract.EXTRA_ALERT_ID, request.id)
                putExtra(ClockAlertContract.EXTRA_ALERT_KIND, request.kind.name)
                putExtra(ClockAlertContract.EXTRA_OCCURRENCE, request.occurrenceMs)
                putExtra(ClockAlertContract.EXTRA_ALERT_TITLE, request.title)
                putExtra(EXTRA_ALERT_SUBTITLE, request.subtitle)
                putExtra(EXTRA_RINGTONE_URI, request.ringtoneUri)
                putExtra(ClockAlertContract.EXTRA_ALERT_VIBRATE, request.vibrate)
            }
        }

        fun startRinging(context: Context, request: ClockAlarmAudioRequest): Boolean {
            val intent = buildStartIntent(context.applicationContext, request)
            return runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
                true
            }.getOrDefault(false)
        }

        fun stopRinging(context: Context, alertId: String? = null) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, ClockAlarmForegroundService::class.java).apply {
                action = ACTION_STOP_RINGING
                putExtra(ClockAlertContract.EXTRA_ALERT_ID, alertId)
            }
            runCatching { appContext.startService(intent) }
        }
    }
}

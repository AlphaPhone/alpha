package ai.alphacompute.nativeapp.clock

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

data class ClockAlarmAudioRequest(
    val id: String,
    val kind: RingingAlert.Kind,
    val title: String,
    val subtitle: String,
    val ringtoneUri: String?,
    val vibrate: Boolean,
) {
    fun toRingingAlert(): RingingAlert = RingingAlert(
        id = id,
        kind = kind,
        title = title,
        subtitle = subtitle,
        ringtoneUri = ringtoneUri,
        vibrate = vibrate,
    )
}

class ClockAlarmPlaybackCoordinator(
    private val ringer: ClockRingerController,
) {
    private var foregroundServiceAlertId: String? = null

    @Synchronized
    fun isForegroundServiceRinging(alertId: String): Boolean = foregroundServiceAlertId == alertId

    @Synchronized
    fun canPlayAudio(activityVisible: Boolean): Boolean {
        return foregroundServiceAlertId != null || activityVisible
    }

    @Synchronized
    fun onForegroundServicePromoted(request: ClockAlarmAudioRequest): Boolean {
        val alreadyRinging = foregroundServiceAlertId == request.id && ringer.currentAlertId == request.id
        foregroundServiceAlertId = request.id
        if (alreadyRinging) return false
        ringer.syncRinging(request.toRingingAlert())
        return true
    }

    @Synchronized
    fun onForegroundServicePromotionFailed(alertId: String) {
        if (foregroundServiceAlertId == alertId) {
            foregroundServiceAlertId = null
        }
        if (ringer.currentAlertId == alertId) {
            ringer.stop()
        }
    }

    @Synchronized
    fun syncFromActivity(alert: RingingAlert?, activityVisible: Boolean): Boolean {
        if (alert == null) {
            if (foregroundServiceAlertId == null) {
                ringer.stop()
            }
            return false
        }
        if (foregroundServiceAlertId == alert.id) {
            return false
        }
        if (!activityVisible) {
            ringer.stop()
            return false
        }
        ringer.syncRinging(alert)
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
        id: String,
        kind: RingingAlert.Kind,
        title: String,
        subtitle: String,
        vibrate: Boolean,
    ): Notification {
        AndroidClockAlertScheduler.ensureChannels(context)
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
        return builder.build()
    }

    fun postFallbackNotification(
        context: Context,
        request: ClockAlarmAudioRequest,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = build(
            context = context,
            id = request.id,
            kind = request.kind,
            title = request.title,
            subtitle = request.subtitle,
            vibrate = request.vibrate,
        )
        runCatching {
            nm.notify(AndroidClockAlertScheduler.notificationIdFor(request.id), notification)
        }
    }
}

class ClockAlarmForegroundService : Service() {
    private lateinit var ringer: ClockRingerController
    private lateinit var coordinator: ClockAlarmPlaybackCoordinator

    override fun onCreate() {
        super.onCreate()
        ringer = ClockRingerController(applicationContext)
        coordinator = ClockAlarmPlaybackCoordinator(ringer)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP_RINGING) {
            val stopId = intent.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID)
            if (stopId == null || stopId == activeAlertId) {
                coordinator.stopAlert(stopId)
                activeAlertId = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val id = intent?.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID).orEmpty()
        if (id.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val kindName = intent?.getStringExtra(ClockAlertContract.EXTRA_ALERT_KIND)
        val kind = RingingAlert.Kind.entries.firstOrNull { it.name == kindName } ?: RingingAlert.Kind.ALARM
        val title = intent?.getStringExtra(ClockAlertContract.EXTRA_ALERT_TITLE).orEmpty()
            .ifBlank { if (kind == RingingAlert.Kind.TIMER) "Timer finished" else "Alarm" }
        val subtitle = intent?.getStringExtra(EXTRA_ALERT_SUBTITLE).orEmpty()
        val ringtoneUri = intent?.getStringExtra(EXTRA_RINGTONE_URI)
        val vibrate = intent?.getBooleanExtra(ClockAlertContract.EXTRA_ALERT_VIBRATE, true) ?: true

        val request = ClockAlarmAudioRequest(
            id = id,
            kind = kind,
            title = title,
            subtitle = subtitle,
            ringtoneUri = ringtoneUri,
            vibrate = vibrate,
        )
        val notification = ClockAlarmNotificationFactory.build(
            context = this,
            id = request.id,
            kind = request.kind,
            title = request.title,
            subtitle = request.subtitle,
            vibrate = request.vibrate,
        )
        val notificationId = AndroidClockAlertScheduler.notificationIdFor(request.id)
        val promoted = runCatching {
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            ServiceCompat.startForeground(this, notificationId, notification, serviceType)
            true
        }.getOrDefault(false)

        if (!promoted) {
            coordinator.onForegroundServicePromotionFailed(request.id)
            if (activeAlertId == request.id) {
                activeAlertId = null
            }
            ClockAlarmNotificationFactory.postFallbackNotification(applicationContext, request)
            stopSelf()
            return START_NOT_STICKY
        }

        activeAlertId = request.id
        coordinator.onForegroundServicePromoted(request)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        coordinator.stopAlert(null)
        ringer.release()
        activeAlertId = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_RINGING = "ai.alphacompute.native.clock.ACTION_START_RINGING"
        const val ACTION_STOP_RINGING = "ai.alphacompute.native.clock.ACTION_STOP_RINGING"
        const val EXTRA_ALERT_SUBTITLE = "alert_subtitle"
        const val EXTRA_RINGTONE_URI = "alert_ringtone_uri"

        @Volatile
        private var activeAlertId: String? = null

        fun isRingingAlert(alertId: String): Boolean = activeAlertId == alertId

        fun buildStartIntent(context: Context, request: ClockAlarmAudioRequest): Intent {
            return Intent(context, ClockAlarmForegroundService::class.java).apply {
                action = ACTION_START_RINGING
                putExtra(ClockAlertContract.EXTRA_ALERT_ID, request.id)
                putExtra(ClockAlertContract.EXTRA_ALERT_KIND, request.kind.name)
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
            if (alertId == null || activeAlertId == alertId) {
                activeAlertId = null
                runCatching {
                    appContext.stopService(Intent(appContext, ClockAlarmForegroundService::class.java))
                }
            }
        }
    }
}

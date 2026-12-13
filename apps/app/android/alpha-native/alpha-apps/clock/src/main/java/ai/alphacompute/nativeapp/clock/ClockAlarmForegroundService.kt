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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

internal fun RingingAlert.audioRequest(owner: String?) = ClockAlarmAudioRequest(
    id = AlertAddress(owner, id).wireId,
    kind = kind,
    title = if (owner == null) title else if (kind == RingingAlert.Kind.ALARM) "Alpha alarm" else "Alpha timer",
    subtitle = subtitle,
    ringtoneUri = ringtoneUri,
    vibrate = vibrate,
    occurrenceMs = occurrenceMs,
)

class ClockAlarmPlaybackCoordinator(
    private val ringer: ClockRingerController,
) {
    @Synchronized
    fun onForegroundServicePromoted(request: ClockAlarmAudioRequest): Boolean =
        ringer.syncRinging(request.toRingingAlert())

    @Synchronized
    fun stopAlert(alertId: String? = null) {
        if (alertId == null || ringer.currentAlertId == alertId) ringer.stop()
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
        val channelId = if (request.identity == ClockRingerController.mutedAlert.value) {
            ClockAlertContract.CHANNEL_ALARM_RINGING
        } else if (request.vibrate) {
            ClockAlertContract.CHANNEL_ALARM_VIBRATE
        } else {
            ClockAlertContract.CHANNEL_ALARM
        }
        val notice = if (AlertAddress.parse(request.id)?.ownerScope == null) request else request.copy(subtitle = "")
        val notification = build(context, notice, channelId)
        runCatching {
            val id = AndroidClockAlertScheduler.prepareNotificationId(context, request.id, request.kind)
            nm.notify(AndroidClockAlertScheduler.fallbackTag(request.id, request.kind), id, notification)
        }
    }
}

class ClockAlarmForegroundService : Service() {
    private lateinit var ringer: ClockRingerController
    private lateinit var coordinator: ClockAlarmPlaybackCoordinator
    private val scope = MainScope()
    private val waiting = linkedMapOf<ClockAlertIdentity, AlertAddress>()
    private var selected: ClockAlertIdentity? = null
    private var latestStartId = 0
    private var ownerProbe: AndroidBinderBrokerProbe? = null
    private var ownerWatch: Job? = null
    private var readJob: Job? = null
    private var silenceAlarm: Job? = null

    override fun onCreate() {
        super.onCreate()
        ringer = ClockRingerController(applicationContext)
        coordinator = ClockAlarmPlaybackCoordinator(ringer)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val id = intent?.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID)
        val kindName = intent?.getStringExtra(ClockAlertContract.EXTRA_ALERT_KIND)
        val kind = RingingAlert.Kind.entries.firstOrNull { it.name == kindName }
        val occurrence = intent?.getLongExtra(ClockAlertContract.EXTRA_OCCURRENCE, 0L) ?: 0L
        if (intent?.action == ACTION_STOP_RINGING) {
            val removed = waiting.keys.removeAll {
                (id == null || it.wireId == id) && (kindName == null || kind == it.kind) &&
                    (occurrence == 0L || it.occurrenceMs == occurrence)
            }
            if (!removed && waiting.isNotEmpty()) return START_NOT_STICKY
        } else {
            if (activeAlert == null) showPending()
            val address = AlertAddress.parse(id)
            if (address != null && kind != null && occurrence > 0L && intent?.action == ACTION_START_RINGING) {
                val identity = ClockAlertIdentity(address.wireId, kind, occurrence)
                waiting[identity] = address
                if (intent.getBooleanExtra(EXTRA_SELECTED, false)) selected = identity
                if (address.ownerScope != null && ownerProbe == null) watchOwner()
            }
        }
        refresh(restore = intent?.action == ACTION_START_RINGING && activeAlert == null)
        return START_NOT_STICKY
    }

    private fun showPending() {
        AndroidClockAlertScheduler.ensureChannels(this)
        val notice = Notification.Builder(this, ClockAlertContract.CHANNEL_ALARM_RINGING)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Clock")
            .setOnlyAlertOnce(true)
            .build()
        ServiceCompat.startForeground(this, 999, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun watchOwner() {
        val probe = AndroidBinderBrokerProbe(applicationContext)
        ownerProbe = probe
        ownerWatch = scope.launch {
            try {
                if (probe.tryBind({}, {})) {
                    val first = withTimeoutOrNull(3_000L) { probe.alertSession.first { it != null } }
                    if (first != null) {
                        probe.alertSession.takeWhile { it != null && probe.isConnected }.collect { refresh() }
                    }
                }
                waiting.values.removeAll { it.ownerScope != null }
                refresh()
            } finally {
                probe.unbind()
            }
        }
    }

    private fun AndroidBinderBrokerProbe?.verifiedSession() = this?.takeIf { it.isConnected }?.alertSession?.value

    private fun releaseIdleProbe() {
        if (waiting.values.none { it.ownerScope != null }) {
            ownerWatch?.cancel()
            ownerProbe = null
        }
    }

    private fun refresh(restore: Boolean = activeAlert == null) {
        readJob?.cancel()
        val probe = ownerProbe
        val session = probe.verifiedSession()
        if (session != null) waiting.values.removeAll { it.ownerScope != null && it.ownerScope != session.ownerScope }
        releaseIdleProbe()
        val eligible = waiting.filterValues { it.ownerScope == null || it.ownerScope == session?.ownerScope }
        if (waiting.isEmpty() || activeAlert?.let { it !in eligible } == true) present(null)
        if (eligible.isEmpty()) return

        val groups = eligible.keys.groupBy { eligible.getValue(it).ownerScope }
        val app = applicationContext
        readJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val saved = withContext(storageReads) {
                groups.keys.associateWith { owner ->
                    ensureActive()
                    if (owner != null && probe.verifiedSession() !== session) null
                    else runCatching { loadRings(app, owner) }.getOrNull()
                }
            }
            if (groups.keys.any { it != null } && ownerProbe.verifiedSession() !== session) {
                refresh()
                return@launch
            }
            val choices = groups.mapNotNull { (owner, keys) ->
                val rings = saved[owner]
                if (rings == null) {
                    waiting.keys.removeAll(keys.toSet())
                    null
                } else currentRequest(owner, keys, rings, restore)
            }
            releaseIdleProbe()
            selected = selected?.takeIf(waiting::containsKey)
            present(choices.minWithOrNull(compareBy<ClockAlarmAudioRequest>(
                { it.kind != RingingAlert.Kind.ALARM }, { it.identity != selected }, { it.identity != activeAlert },
            )))
        }
    }

    private fun present(next: ClockAlarmAudioRequest?) {
        if (next != null && activeAlert == next.identity) return
        silenceAlarm?.cancel()
        coordinator.stopAlert()
        val wasActive = activeAlert != null
        activeAlert = next?.identity
        if (next == null) {
            if (waiting.isEmpty()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(latestStartId)
            } else if (wasActive) showPending()
            return
        }
        val notificationId = AndroidClockAlertScheduler.prepareNotificationId(this, next.id, next.kind)
        ServiceCompat.startForeground(
            this,
            notificationId,
            ClockAlarmNotificationFactory.build(this, next, ClockAlertContract.CHANNEL_ALARM_RINGING),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        getSystemService(NotificationManager::class.java)?.cancel(
            AndroidClockAlertScheduler.fallbackTag(next.id, next.kind), notificationId,
        )
        next.silenceAfter(System.currentTimeMillis())?.let { remaining ->
            silenceAlarm = scope.launch {
                delay(remaining)
                waiting.remove(next.identity)
                refresh()
            }
        }
        coordinator.onForegroundServicePromoted(next)
    }

    private fun currentRequest(
        owner: String?,
        keys: List<ClockAlertIdentity>,
        rows: ClockUiState,
        restore: Boolean,
    ): ClockAlarmAudioRequest? {
        val now = System.currentTimeMillis()
        val saved = rows.copy(alarms = rows.alarms.filter { !it.timedOutAt(now) })
        val valid = keys.filter { key ->
            val occurrence = RingingAlert.Occurrence(waiting.getValue(key).itemId, key.occurrenceMs)
            when (key.kind) {
                RingingAlert.Kind.ALARM -> saved.alarms.any(occurrence::matchesAlarm)
                RingingAlert.Kind.TIMER -> saved.timers.any(occurrence::matchesTimer)
            }
        }
        waiting.keys.removeAll(keys - valid.toSet())
        if (valid.isEmpty()) return null
        if (restore) {
            fun restoreRing(id: String, kind: RingingAlert.Kind, occurrenceMs: Long) {
                val address = AlertAddress(owner, id)
                waiting[ClockAlertIdentity(address.wireId, kind, occurrenceMs)] = address
            }
            saved.alarms.forEach { restoreRing(it.id, RingingAlert.Kind.ALARM, it.nextTriggerEpochMs) }
            saved.timers.forEach { restoreRing(it.id, RingingAlert.Kind.TIMER, it.endEpochMs) }
        }
        val preferred = valid.firstOrNull { it == selected } ?: valid.firstOrNull { it == activeAlert } ?: valid.first()
        val occurrence = RingingAlert.Occurrence(waiting.getValue(preferred).itemId, preferred.occurrenceMs)
        val alert = saved.copy(
            alarms = saved.alarms.filter {
                ClockAlertIdentity(AlertAddress(owner, it.id).wireId, RingingAlert.Kind.ALARM, it.nextTriggerEpochMs) in waiting
            },
            timers = saved.timers.filter {
                ClockAlertIdentity(AlertAddress(owner, it.id).wireId, RingingAlert.Kind.TIMER, it.endEpochMs) in waiting
            },
            selectedAlarm = occurrence.takeIf { preferred.kind == RingingAlert.Kind.ALARM },
            selectedTimer = occurrence.takeIf { preferred.kind == RingingAlert.Kind.TIMER },
        ).ringingAlert ?: return null
        return alert.audioRequest(owner).also { waiting[it.identity] = AlertAddress(owner, alert.id) }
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
        internal val storageReads = Dispatchers.IO.limitedParallelism(1)

        private fun loadRings(app: Context, owner: String?): ClockUiState =
            AlphaClockDatabase(app, owner).use { database ->
                val disk = SqliteClockPersistence(database)
                ClockUiState(
                    alarms = disk.loadAlarms().filter { it.enabled && it.isRinging && it.nextTriggerEpochMs > 0L },
                    timers = disk.loadTimers().filter { it.status == TimerStatus.RINGING && it.endEpochMs > 0L },
                )
            }

        const val ACTION_START_RINGING = "ai.alphacompute.native.clock.ACTION_START_RINGING"
        const val ACTION_STOP_RINGING = "ai.alphacompute.native.clock.ACTION_STOP_RINGING"
        private const val EXTRA_SELECTED = "selected_occurrence"
        const val EXTRA_ALERT_SUBTITLE = "alert_subtitle"
        const val EXTRA_RINGTONE_URI = "alert_ringtone_uri"

        @Volatile
        private var activeAlert: ClockAlertIdentity? = null

        internal fun isRingingAlert(identity: ClockAlertIdentity): Boolean = activeAlert == identity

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

        fun startRinging(context: Context, request: ClockAlarmAudioRequest, selected: Boolean = false): Boolean {
            val intent = buildStartIntent(context.applicationContext, request).putExtra(EXTRA_SELECTED, selected)
            return runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
                true
            }.getOrDefault(false)
        }

        fun stopRinging(context: Context, alertId: String? = null, kind: RingingAlert.Kind? = null) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, ClockAlarmForegroundService::class.java).apply {
                action = ACTION_STOP_RINGING
                putExtra(ClockAlertContract.EXTRA_ALERT_ID, alertId)
                if (kind != null) putExtra(ClockAlertContract.EXTRA_ALERT_KIND, kind.name)
                activeAlert?.takeIf { it.wireId == alertId && it.kind == kind }?.let {
                    putExtra(ClockAlertContract.EXTRA_OCCURRENCE, it.occurrenceMs)
                }
            }
            runCatching { appContext.startService(intent) }
        }
    }
}

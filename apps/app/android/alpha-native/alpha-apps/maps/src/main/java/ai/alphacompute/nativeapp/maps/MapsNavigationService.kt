package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference
import java.util.UUID

// spec/app/maps/index.md, "The phone guides with the screen off only for the journey that just started"
internal class MapsGuidanceWindow(private val interactive: () -> Boolean) {
    var resumed = false
    val showing: Boolean get() = resumed && interactive()
}

// spec/app/maps/index.md, "Story: Keep guiding away from Maps"
internal class MapsJourney(
    context: Context,
    val taskId: Int,
    private val window: MapsGuidanceWindow,
    private val current: () -> Boolean,
    private val refreshLocation: () -> Unit = {},
    private val stopped: (fromNotice: Boolean) -> Unit,
) {
    private val app = context.applicationContext
    private val notices = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private val token = UUID.randomUUID().toString()
    private var turn = ""
    internal var service: MapsNavigationService? = null
    private val address = Uri.fromParts("alpha-guidance", token, null)

    fun start(instruction: String): Boolean {
        if (!window.showing || active != null || !current() || !permitted(app)) return false
        try {
            val channel = NotificationChannel(CHANNEL, "Maps navigation", NotificationManager.IMPORTANCE_LOW)
            channel.setShowBadge(false)
            channel.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            notices.createNotificationChannel(channel)
            if (!visible()) return false
            turn = instruction
            live = WeakReference(this)
            app.startService(command(START)) ?: run {
                live = null
                return false
            }
            return true
        } catch (_: RuntimeException) {
            if (active === this) live = null
            return false
        }
    }

    private fun visible() = notices.areNotificationsEnabled() &&
        (notices.getNotificationChannel(CHANNEL)?.importance ?: 0) > NotificationManager.IMPORTANCE_NONE

    fun check(locationChanged: Boolean = false): Boolean {
        if (locationChanged) refreshLocation()
        if (active !== this) return false
        if (current() && permitted(app) && runCatching { visible() }.getOrDefault(false)) return true
        end(false)
        return false
    }

    fun update(instruction: String) {
        if (turn == instruction || !check()) return
        turn = instruction
        if (service != null && !publish(ONGOING, ongoing())) end(false)
    }

    // spec/app/maps/index.md, "Arriving with Maps away is told once on the phone"
    fun arrive(place: String): Boolean {
        if (window.showing || !check()) return false
        try {
            return publish(ARRIVAL, notice("Arrived at ${place.take(160)}.", "Navigation complete")
                .setAutoCancel(true).setTimeoutAfter(120_000L).build())
        } finally {
            end()
        }
    }

    private fun publish(id: Int, notice: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) false
        else {
            notices.notify(if (id == ARRIVAL) token else null, id, notice)
            true
        }
    } catch (_: RuntimeException) {
        false
    }

    fun clearArrival() {
        runCatching { notices.cancel(token, ARRIVAL) }
    }

    fun end(fromNotice: Boolean? = null) {
        if (active !== this) return
        live = null
        service?.release()
        service = null
        if (fromNotice != null) stopped(fromNotice)
    }

    private fun command(action: String) =
        Intent(app, MapsNavigationService::class.java).setAction(action).setData(address)

    private fun notice(text: String, publicText: String): Notification.Builder {
        fun base(message: String) = Notification.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle("Maps")
            .setContentText(message.take(200))
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
        return base(text).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(base(publicText).setVisibility(Notification.VISIBILITY_PUBLIC).build())
    }

    fun ongoing(): Notification {
        val open = Intent(app, OpenMapsJourneyActivity::class.java).setAction(OPEN).setData(address)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        val stop = PendingIntent.getService(app, 0, command(STOP), PendingIntent.FLAG_IMMUTABLE)
        val builder = notice(turn, "Navigation in progress")
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(app, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setDeleteIntent(PendingIntent.getService(app, 0, command(HIDDEN), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    companion object {
        const val CHANNEL = "maps_navigation"
        const val ONGOING = 1
        const val ARRIVAL = 2
        const val START = "ai.alphacompute.native.maps.GUIDE"
        const val OPEN = "ai.alphacompute.native.maps.OPEN_GUIDANCE"
        const val STOP = "ai.alphacompute.native.maps.STOP_GUIDANCE"
        const val HIDDEN = "ai.alphacompute.native.maps.HIDDEN_GUIDANCE"
        private var live: WeakReference<MapsJourney>? = null
        val active: MapsJourney? get() = live?.get()

        fun permitted(context: Context) = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun matching(intent: Intent?) = active?.takeIf { it.address == intent?.data }
    }
}

// spec/app/maps/navigation.md, "Android confirms or loses the service of this journey"
class MapsNavigationService : Service() {
    private var owned: MapsJourney? = null
    private val permissions = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            owned?.check(locationChanged = intent?.action == LocationManager.MODE_CHANGED_ACTION)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(LocationManager.MODE_CHANGED_ACTION).apply {
            addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(this, permissions, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val journey = MapsJourney.matching(intent)
        if (journey != null && journey.check()) {
            when (intent?.action) {
                MapsJourney.START -> {
                    try {
                        startForeground(MapsJourney.ONGOING, journey.ongoing(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                        journey.service = this
                        owned = journey
                    } catch (_: RuntimeException) {
                        journey.end(false)
                    }
                }
                MapsJourney.STOP -> journey.end(true)
                MapsJourney.HIDDEN -> journey.end(false)
            }
        }
        if (MapsJourney.active == null) stopSelfResult(startId)
        return START_NOT_STICKY
    }

    internal fun release() {
        owned = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val journey = owned ?: return
        val retained = runCatching {
            getSystemService(ActivityManager::class.java)?.appTasks?.any { it.taskInfo.taskId == journey.taskId }
        }
        if (retained.getOrNull() != true) journey.end(false)
    }

    override fun onDestroy() {
        unregisterReceiver(permissions)
        owned?.let {
            if (it.service === this) {
                it.service = null
                it.end(false)
            }
        }
        owned = null
        super.onDestroy()
    }
}

// spec/app/maps/index.md, "The notification of this journey opens Maps on its guidance, or stops it"
class OpenMapsJourneyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val journey = MapsJourney.matching(intent) ?: return
            if (intent.action != MapsJourney.OPEN || !AlphaCrossAppIntents.isUnlocked(this) ||
                journey.service == null || !journey.check()
            ) return
            runCatching {
                getSystemService(ActivityManager::class.java)?.appTasks?.firstOrNull { task ->
                    val info = task.taskInfo
                    info.taskId == journey.taskId && info.topActivity?.className == MapsActivity::class.java.name
                }?.moveToFront()
            }
        } finally {
            finish()
        }
    }
}

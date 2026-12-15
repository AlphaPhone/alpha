package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.Manifest
import android.app.Application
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
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

private const val CHANNEL = "alpha.notes.recording"
private const val NOTICE = 0x4e524543
private const val MARKER = "alpha.notes.recording.receipt"
private const val START = "notes.record.START"
private const val OPEN = "notes.record.OPEN"
private const val RESUME = "notes.record.RESUME"
private const val PAUSE = "notes.record.PAUSE"
private const val STOP = "notes.record.STOP"

internal class RecordingWindow {
    var front = false
}

// spec/app/notes/recording.md, "A native recording stays under its own notification when Notes leaves the foreground"
internal class NotesRecording(
    private val app: Application,
    val take: NoteTake,
    val session: ResidentSession?,
    val probe: AndroidBinderBrokerProbe,
    val transport: AlphaAgentTransport,
    val database: AlphaNotesDatabase,
    var window: RecordingWindow?,
) {
    companion object {
        var live: NotesRecording? = null
            private set

        fun isNotice(intent: Intent?) = intent?.action == OPEN || intent?.action == RESUME
        fun resumeReceipt(intent: Intent): String? =
            live?.take?.receipt?.takeIf { intent.action == RESUME && intent.data == address(it) }

        fun address(receipt: String): Uri = Uri.fromParts("alpha-note-take", receipt, null)
    }

    private val main = Handler(Looper.getMainLooper())
    private var service: NotesRecordingService? = null
    private var observed = session ?: transport.ownerSession.value
    private var posted: String? = null
    private var checks = 0

    private fun room(): TakeRoom {
        val current = transport.ownerSession.value
        if (observed == null && current != null) observed = current
        return TakeRoom(
            current = live === this && current === observed,
            allowed = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            front = window?.front == true && AlphaCrossAppIntents.isUnlocked(app),
            busy = runCatching { app.getSystemService(AudioManager::class.java)?.mode != AudioManager.MODE_NORMAL }.getOrDefault(true),
        )
    }

    private fun notifications(create: Boolean = false, requirePosted: Boolean = false): Boolean = runCatching {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        if (create) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Notes recording", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
        }
        val channel = manager.getNotificationChannel(CHANNEL) ?: return false
        if (requirePosted && manager.activeNotifications.none { entry ->
                val notice = entry.notification
                entry.id == NOTICE && notice.channelId == CHANNEL &&
                    (notice.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0 &&
                    notice.extras.getString(MARKER) == take.noticeMarker
            }
        ) return false
        channel.importance > NotificationManager.IMPORTANCE_NONE &&
            (channel.group == null || manager.getNotificationChannelGroup(channel.group)?.isBlocked == false)
    }.getOrDefault(false)

    fun start() {
        if (live != null) return
        live = this
        if (!room().mayOpen) return unavailable()
        val requested = notifications(create = true) && runCatching {
            app.startService(Intent(app, NotesRecordingService::class.java).setAction(START).setData(address(take.receipt))) != null
        }.getOrDefault(false)
        if (requested) {
            main.postDelayed({ if (live === this && take.active == null) unavailable() }, 5_000L)
        } else {
            begin(null)
        }
    }

    private fun unavailable() {
        if (take.store.uiState.value.voiceRecording?.recoveredClip == null) {
            take.store.cancelVoiceRecording("Microphone is unavailable right now.")
            take.store.offerInterrupted(take.recorder)
        }
        finish()
    }

    /** Start the foreground service before acquiring the mic. A delayed request never opens it behind another app. */
    private fun begin(host: NotesRecordingService?) {
        if (live !== this || take.active != null) return
        service = host
        if (!room().mayOpen || (host != null && (!notifications() || !host.show(take)))) return unavailable()
        if (!take.begin(room(), foregroundOnly = host == null)) return unavailable()
        posted = take.receipt
        poll()
    }

    private fun poll() {
        if (live !== this) return
        val host = service
        val room = room()
        if (host != null && checks++ % 4 == 0 && !notifications(requirePosted = !room.front)) return finish()
        if (!take.update(room, host != null, host != null)) return finish()
        if (host != null && posted != take.receipt) {
            if (!host.show(take)) return finish()
            posted = take.receipt
        }
        main.postDelayed(::poll, 250L)
    }

    fun control(action: RecordingAction, receipt: String) {
        if (live !== this || take.active == null) return
        take.control(action, receipt, room())
        if (take.active == null) finish()
    }

    fun leave() {
        take.leave()
        if (take.active == null || service == null || !notifications(requirePosted = true)) finish()
    }

    fun serviceCommand(host: NotesRecordingService, intent: Intent?) {
        if (intent == null || intent.data != address(take.receipt)) return
        when (intent.action) {
            START -> begin(host)
            PAUSE -> control(RecordingAction.PAUSE, take.receipt)
            STOP -> finish()
        }
    }

    fun uses(host: NotesRecordingService) = host === service

    fun finish(discarded: Boolean = false) {
        if (live !== this) return
        val interrupted = !room().current
        live = null
        main.removeCallbacksAndMessages(null)
        try {
            take.finish(discarded, interrupted)
        } finally {
            service?.retire()
            service = null
            if (window == null) {
                take.recorder.release()
                database.close()
                transport.disconnect()
            }
        }
    }
}

/** Private, non-sticky host. A pending intent can control an existing take but never creates a recorder. */
class NotesRecordingService : Service() {
    private val background = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            NotesRecording.live?.takeIf { it.uses(this@NotesRecordingService) }?.finish()
        }
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this, background, IntentFilter(Intent.ACTION_USER_BACKGROUND), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotesRecording.live?.serviceCommand(this, intent)
        if (NotesRecording.live?.uses(this) != true) stopSelfResult(startId)
        return START_NOT_STICKY
    }

    internal fun show(take: NoteTake): Boolean = runCatching {
        val data = NotesRecording.address(take.receipt)
        val immutable = PendingIntent.FLAG_IMMUTABLE
        fun open(action: String) = PendingIntent.getActivity(
            this, 0, Intent(this, NotesActivity::class.java).setAction(action).setData(data)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), immutable,
        )
        fun command(action: String) = PendingIntent.getService(
            this, 0, Intent(this, NotesRecordingService::class.java).setAction(action).setData(data), immutable,
        )
        fun action(label: String, target: PendingIntent) = Notification.Action.Builder(null, label, target).build()
        val shown = take.active
        val paused = shown?.paused == true
        val elapsed = take.recorder.elapsedMs()
        val note = Notification.Builder(this, CHANNEL)
            .addExtras(android.os.Bundle().apply { putString(MARKER, take.noticeMarker) })
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (paused) "Notes recording paused" else "Recording in Notes")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setLocalOnly(true)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open(OPEN))
            .setDeleteIntent(command(STOP))
        if (paused) {
            note.setContentText(NotesTranscriptionCodec.formatDuration(elapsed))
            if (shown?.resumeBlocked == false) note.addAction(action("Resume", open(RESUME)))
        } else {
            note.setWhen(System.currentTimeMillis() - elapsed).setUsesChronometer(true).setShowWhen(true)
            note.addAction(action("Pause", command(PAUSE)))
        }
        note.addAction(action("Stop", command(STOP)))
        if (Build.VERSION.SDK_INT >= 31) note.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (Build.VERSION.SDK_INT >= 30) startForeground(NOTICE, note.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTICE, note.build())
        true
    }.getOrDefault(false)

    internal fun retire() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        unregisterReceiver(background)
        NotesRecording.live?.takeIf { it.uses(this) }?.finish()
        super.onDestroy()
    }
}

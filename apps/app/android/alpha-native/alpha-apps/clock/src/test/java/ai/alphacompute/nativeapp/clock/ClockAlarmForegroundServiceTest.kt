package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.alertDatabaseName
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ClockAlarmForegroundServiceTest {
    private var startId = 0
    private val now = System.currentTimeMillis()
    private val wake = AlarmRecord("shared", 8, 30, label = "Wake", nextTriggerEpochMs = now, isRinging = true)
    private val tea = TimerRecord("shared", "Tea", 30_000L, 0L, now, TimerStatus.RINGING)

    private fun drainReads() {
        runBlocking(ClockAlarmForegroundService.storageReads) {}
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun ClockAlarmForegroundService.queueResult(request: ClockAlarmAudioRequest) {
        val ready = CountDownLatch(1)
        ClockAlarmForegroundService.storageReads.dispatch(EmptyCoroutineContext) { ready.await(10, TimeUnit.SECONDS) }
        try {
            start(request)
        } finally {
            ready.countDown()
        }
        runBlocking(ClockAlarmForegroundService.storageReads) {}
        assertFalse(ClockAlarmForegroundService.isRingingAlert(request.identity))
    }

    private fun withService(block: ClockAlarmForegroundService.() -> Unit) {
        val controller = Robolectric.buildService(ClockAlarmForegroundService::class.java).create()
        try {
            controller.get().block()
        } finally {
            controller.destroy()
            drainReads()
        }
    }

    private fun ClockAlarmForegroundService.start(request: ClockAlarmAudioRequest) {
        onStartCommand(ClockAlarmForegroundService.buildStartIntent(this, request), 0, ++startId)
    }

    private fun ClockAlarmForegroundService.stop(request: ClockAlarmAudioRequest) {
        val intent = Intent(ClockAlarmForegroundService.ACTION_STOP_RINGING)
            .putExtra(ClockAlertContract.EXTRA_ALERT_ID, request.id)
            .putExtra(ClockAlertContract.EXTRA_ALERT_KIND, request.kind.name)
            .putExtra(ClockAlertContract.EXTRA_OCCURRENCE, request.occurrenceMs)
        onStartCommand(intent, 0, ++startId)
    }

    private fun ClockAlarmForegroundService.assertShowing(request: ClockAlarmAudioRequest) {
        drainReads()
        assertTrue(ClockAlarmForegroundService.isRingingAlert(request.identity))
        val notice = requireNotNull(shadowOf(this).lastForegroundNotification)
        assertEquals(request.title, notice.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertNotNull(notice.contentIntent)
        assertEquals(if (request.kind == RingingAlert.Kind.ALARM) 2 else 1, notice.actions?.size)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun theAlarmKeepsPriorityAndHandsOffOnlyToAStillRingingTimer() {
        val alarm = requireNotNull(ClockUiState(alarms = listOf(wake)).ringingAlert).audioRequest(null)
        val timer = requireNotNull(ClockUiState(timers = listOf(tea)).ringingAlert).audioRequest(null)
        withService {
            AlphaClockDatabase(this).use { database ->
                val disk = SqliteClockPersistence(database)
                disk.upsertAlarm(wake)
                start(alarm.copy(title = "Outdated"))
                assertShowing(alarm)
                disk.upsertTimer(tea)
                start(timer)
                assertShowing(alarm)
                ClockRingerController.mute(alarm.identity)
                try {
                    AndroidClockAlertScheduler(this).cancelTimer(tea.id)
                    assertEquals(alarm.identity, ClockRingerController.mutedAlert.value)
                    stop(timer)
                    assertShowing(alarm)
                    start(timer)
                    assertShowing(alarm)
                    assertTrue(ClockAlarmReceiver.commitControl(disk, NoOpClockAlertScheduler, wake.id, "ALARM", now, false))
                    stop(alarm)
                    assertFalse(ClockAlarmForegroundService.isRingingAlert(alarm.identity))
                    assertShowing(timer)
                    assertNull(ClockRingerController.mutedAlert.value)
                    start(alarm)
                    assertShowing(timer)
                    assertTrue(ClockAlarmReceiver.commitControl(disk, NoOpClockAlertScheduler, tea.id, "TIMER", now, false))
                    stop(timer)
                    assertFalse(ClockAlarmForegroundService.isRingingAlert(timer.identity))
                    assertTrue(shadowOf(this).isStoppedBySelf)
                } finally {
                    ClockRingerController.stopAlertInProcess(alarm.id)
                    disk.deleteTimer(tea.id)
                    disk.deleteAlarm(wake.id)
                }
            }
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun aQueuedReadCannotReviveAStoppedOrDestroyedAlert() {
        val alarm = requireNotNull(ClockUiState(alarms = listOf(wake)).ringingAlert).audioRequest(null)
        val timer = requireNotNull(ClockUiState(timers = listOf(tea)).ringingAlert).audioRequest(null)
        withService {
            AlphaClockDatabase(this).use { database ->
                val disk = SqliteClockPersistence(database)
                disk.upsertAlarm(wake)
                queueResult(alarm)
                stop(timer)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(ClockAlarmForegroundService.isRingingAlert(alarm.identity))
                stop(alarm)
                assertFalse(ClockAlarmForegroundService.isRingingAlert(alarm.identity))
            }
        }
        withService {
            queueResult(alarm)
            stop(alarm)
            assertTrue(shadowOf(this).isStoppedBySelf)
            drainReads()
            assertFalse(ClockAlarmForegroundService.isRingingAlert(alarm.identity))
        }
        withService {
            queueResult(alarm)
            AlphaClockDatabase(this).use { database -> SqliteClockPersistence(database).deleteAlarm(wake.id) }
        }
        assertFalse(ClockAlarmForegroundService.isRingingAlert(alarm.identity))
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun aRecreatedServiceChecksTheOccurrenceAndRecoversAlarmPriorityFromDisk() {
        val alarm = requireNotNull(ClockUiState(alarms = listOf(wake)).ringingAlert).audioRequest(null)
        val timer = requireNotNull(ClockUiState(timers = listOf(tea)).ringingAlert).audioRequest(null)
        withService {
            AlphaClockDatabase(this).use { database ->
                SqliteClockPersistence(database).upsertAlarm(wake)
            }
            start(alarm)
            assertShowing(alarm)
        }
        withService {
            AlphaClockDatabase(this).use { database ->
                val disk = SqliteClockPersistence(database)
                disk.upsertTimer(tea)
                try {
                    start(timer)
                    assertShowing(alarm)
                    disk.deleteTimer(tea.id)
                    disk.deleteAlarm(wake.id)
                    stop(alarm)
                    drainReads()
                    assertFalse(ClockAlarmForegroundService.isRingingAlert(timer.identity))
                    assertTrue(shadowOf(this).isStoppedBySelf)
                } finally {
                    disk.deleteTimer(tea.id)
                    disk.deleteAlarm(wake.id)
                }
            }
        }
    }

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    @Test
    fun anUnverifiedAccountCannotShowDetailsOrDisplaceADeviceAlert() {
        val owner = "b".repeat(64)
        val alarm = requireNotNull(ClockUiState(alarms = listOf(wake)).ringingAlert).audioRequest(owner)
        val timer = requireNotNull(ClockUiState(timers = listOf(tea)).ringingAlert).audioRequest(null)
        withService {
            val accountName = alertDatabaseName(ClockDbSchema.DB_NAME, owner)
            assertFalse(getDatabasePath(accountName).exists())
            start(alarm)
            val pending = requireNotNull(shadowOf(this).lastForegroundNotification)
            assertNull(pending.contentIntent)
            assertNull(pending.fullScreenIntent)
            assertNull(pending.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertFalse(ClockAlarmForegroundService.isRingingAlert(alarm.identity))
            AlphaClockDatabase(this).use { database ->
                val disk = SqliteClockPersistence(database)
                disk.upsertTimer(tea)
                try {
                    start(timer)
                    start(alarm)
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
                    assertShowing(timer)
                    assertFalse(getDatabasePath(accountName).exists())
                } finally {
                    disk.deleteTimer(tea.id)
                }
            }
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun fallbackNoticesWithCollidingIdsStayIndependentWithinAndAcrossKinds() {
        val alarm = requireNotNull(ClockUiState(alarms = listOf(wake)).ringingAlert).audioRequest(null)
        val timer = requireNotNull(ClockUiState(timers = listOf(tea)).ringingAlert).audioRequest(null)
        withService {
            val manager = requireNotNull(getSystemService(NotificationManager::class.java))
            val scheduler = AndroidClockAlertScheduler(this)
            fun titles() = manager.activeNotifications.map {
                it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
            }.sorted()
            assertEquals("Aa".hashCode(), "BB".hashCode())
            try {
                for (id in listOf("Aa", "BB")) {
                    ClockAlarmNotificationFactory.postFallbackNotification(this, alarm.copy(id = id, title = "Alarm $id"))
                    ClockAlarmNotificationFactory.postFallbackNotification(this, timer.copy(id = id, title = "Timer $id"))
                }
                assertEquals(listOf("Alarm Aa", "Alarm BB", "Timer Aa", "Timer BB"), titles())
                scheduler.cancelTimer("Aa")
                scheduler.cancelAlarm("BB")
                assertEquals(listOf("Alarm Aa", "Timer BB"), titles())
            } finally {
                manager.cancelAll()
            }
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun promotingAnAlarmRemovesOnlyItsOwnFallback() {
        val alarm = requireNotNull(ClockUiState(alarms = listOf(wake)).ringingAlert).audioRequest(null)
        withService {
            val manager = requireNotNull(getSystemService(NotificationManager::class.java))
            AlphaClockDatabase(this).use { database ->
                val disk = SqliteClockPersistence(database)
                disk.upsertAlarm(wake)
                try {
                    ClockAlarmNotificationFactory.postFallbackNotification(this, alarm)
                    ClockAlarmNotificationFactory.postFallbackNotification(this, alarm.copy(id = "second", title = "Later"))
                    assertEquals(2, manager.activeNotifications.count { it.tag != null })
                    start(alarm)
                    assertShowing(alarm)
                    val remaining = manager.activeNotifications.single { it.tag != null }.notification
                    assertEquals("Later", remaining.extras.getCharSequence(Notification.EXTRA_TITLE))
                } finally {
                    stop(alarm)
                    disk.deleteAlarm(wake.id)
                    manager.cancelAll()
                }
            }
        }
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun anUntaggedTimerNoticeCanBeRemovedWithoutRemovingAnAlarmWithItsId() {
        val alarm = requireNotNull(ClockUiState(alarms = listOf(wake)).ringingAlert).audioRequest(null)
        val timer = requireNotNull(ClockUiState(timers = listOf(tea)).ringingAlert).audioRequest(null)
        withService {
            val manager = requireNotNull(getSystemService(NotificationManager::class.java))
            val scheduler = AndroidClockAlertScheduler(this)
            val sharedId = AndroidClockAlertScheduler.notificationIdFor(timer.id)
            fun post(request: ClockAlarmAudioRequest) {
                manager.notify(sharedId, ClockAlarmNotificationFactory.build(this, request, ClockAlertContract.CHANNEL_ALARM_RINGING))
            }
            post(timer)
            scheduler.cancelAlarm(wake.id)
            assertTrue(manager.activeNotifications.any { it.id == sharedId })
            scheduler.cancelTimer(tea.id)
            assertFalse(manager.activeNotifications.any { it.id == sharedId })
            post(alarm)
            scheduler.cancelTimer(tea.id)
            assertTrue(manager.activeNotifications.any { it.id == sharedId })
            scheduler.cancelAlarm(wake.id)
            assertFalse(manager.activeNotifications.any { it.id == sharedId })

            val timerId = AndroidClockAlertScheduler.prepareNotificationId(this, timer.id, timer.kind)
            manager.notify(timerId, ClockAlarmNotificationFactory.build(this, timer, ClockAlertContract.CHANNEL_ALARM_RINGING))
            assertTrue(manager.activeNotifications.any { it.id == timerId })
            scheduler.cancelTimer(tea.id)
            assertFalse(manager.activeNotifications.any { it.id == timerId })
        }
    }
}

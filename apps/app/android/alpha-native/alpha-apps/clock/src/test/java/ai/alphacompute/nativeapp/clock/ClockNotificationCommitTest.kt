package ai.alphacompute.nativeapp.clock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ClockNotificationCommitTest {
    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun timerDismissalDoesNotTouchAnAlarmSharingItsId() {
        AlphaClockDatabase(RuntimeEnvironment.getApplication()).use { helper ->
            val persistence = SqliteClockPersistence(helper)
            val now = System.currentTimeMillis()
            val alarm = AlarmRecord("a", 9, 20, nextTriggerEpochMs = now - 900_000L, isRinging = true)
            persistence.upsertAlarm(alarm)
            persistence.upsertTimer(TimerRecord("a", durationMs = 60_000, remainingMs = 0, endEpochMs = now, status = TimerStatus.RINGING))
            assertTrue(ClockAlarmReceiver.commitControl(persistence, NoOpClockAlertScheduler, "a", "TIMER", now, false))
            assertEquals(TimerStatus.IDLE, persistence.loadTimers().single().status)
            assertEquals(alarm, persistence.loadAlarms().single())
            assertNull(persistence.loadMeta("clock_dirty_alarms"))
        }
    }

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    @Test
    fun aFailedNotificationWriteKeepsTheAlertAndRollsBackTheSnooze() {
        val context = RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis()
        val alarm = AlarmRecord("wake", 7, 15, nextTriggerEpochMs = now, isRinging = true)
        val cancelled = mutableListOf<String>()
        val scheduled = mutableListOf<AlarmRecord>()
        val scheduler = object : ClockAlertScheduler by NoOpClockAlertScheduler {
            override fun scheduleAlarm(alarm: AlarmRecord) { scheduled += alarm }
            override fun cancelAlarm(alarmId: String) { cancelled += alarmId }
        }
        AlphaClockDatabase(context).use { helper ->
            val db = helper.writableDatabase
            val persistence = SqliteClockPersistence(helper)
            persistence.upsertAlarm(alarm)
            val activity = ClockStore(persistence)
            fun snooze() = ClockAlarmReceiver.commitControl(persistence, scheduler, alarm.id, "ALARM", now, true)
            for (key in listOf("clock_dirty_alarms", "clock_notification_edit")) {
                db.execSQL("CREATE TEMP TRIGGER fail_write BEFORE INSERT ON clock_sync_meta " +
                    "WHEN NEW.key = '$key' BEGIN SELECT RAISE(ABORT, 'write failed'); END")
                assertFalse(snooze())
                db.execSQL("DROP TRIGGER fail_write")
                assertEquals(listOf(alarm), persistence.loadAlarms())
                assertNull(persistence.loadMeta(snoozeKey(alarm.id)))
                assertNull(persistence.loadMeta("clock_dirty_alarms"))
                assertNull(persistence.loadMeta("clock_notification_edit"))
                assertTrue(cancelled.isEmpty())
                assertTrue(scheduled.isEmpty())
            }
            assertTrue(snooze())
            assertFalse(snooze())
            assertEquals(listOf(alarm.id), cancelled)
            assertEquals(scheduled.single(), persistence.loadAlarms().single())
            assertEquals(scheduled.single().nextTriggerEpochMs.toString(), persistence.loadMeta(snoozeKey(alarm.id)))
            assertEquals(setOf(alarm.id), ClockJsonCodec.decodeStringSet(persistence.loadMeta("clock_dirty_alarms")))
            activity.tick()
            assertEquals(scheduled, activity.uiState.value.alarms)
        }
    }
}

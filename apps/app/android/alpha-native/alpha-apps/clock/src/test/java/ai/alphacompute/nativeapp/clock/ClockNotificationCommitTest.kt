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
    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    @Test
    fun duplicateZoneNoticeDoesNotMoveTheCutoffForAnUnavailableOwner() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clock_zone_change", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val phone = AndroidClockAlertScheduler(context)
        val owner = AndroidClockAlertScheduler(context, "a".repeat(64))
        val west = java.time.ZoneId.of("America/Los_Angeles")
        try {
            phone.noteZoneChange(west, 10_000L)
            phone.noteZoneChange(west, 20_000L)
            assertEquals(10_000L, owner.zoneChangedAt(west))
            assertNull(owner.zoneChangedAt(java.time.ZoneOffset.UTC))
            phone.noteZoneChange(java.time.ZoneOffset.UTC, 30_000L)
            assertNull(owner.zoneChangedAt(west))
            assertEquals(30_000L, owner.zoneChangedAt(java.time.ZoneOffset.UTC))
        } finally {
            prefs.edit().clear().apply()
        }
    }

    // spec/app/clock/alarms.md, "Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision"
    @Test
    fun failedAlarmEditsRollBackTheAlarmAndItsSnoozeAndKeepTheDraft() {
        AlphaClockDatabase(RuntimeEnvironment.getApplication()).use { helper ->
            val db = helper.writableDatabase
            val disk = SqliteClockPersistence(helper)
            val until = System.currentTimeMillis() + 300_000L
            val alarm = AlarmRecord("wake", 7, 15, nextTriggerEpochMs = until)
            disk.upsertAlarm(alarm)
            disk.putMeta(snoozeKey(alarm.id), until.toString())
            val store = ClockStore(disk)
            val visit = requireNotNull(store.openEditAlarmDraft(alarm.id))
            assertTrue(store.updateAlarmDraftTime(visit, 8, 30))
            val draft = store.uiState.value.alarmDraft
            for (operation in listOf("INSERT ON alarms", "DELETE ON clock_sync_meta")) {
                db.execSQL("CREATE TEMP TRIGGER fail_edit BEFORE $operation BEGIN SELECT RAISE(ABORT, 'failed'); END")
                if (operation.startsWith("INSERT")) assertNull(store.saveAlarmDraft(visit))
                else assertFalse(store.deleteAlarm(AlarmDeletion(alarm, visit)))
                db.execSQL("DROP TRIGGER fail_edit")
                assertEquals(alarm, disk.loadAlarms().single())
                assertEquals(until.toString(), disk.loadMeta(snoozeKey(alarm.id)))
                assertNull(disk.loadMeta("clock_dirty_alarms"))
                assertEquals(draft, store.uiState.value.alarmDraft)
            }
            val saved = requireNotNull(store.saveAlarmDraft(visit))
            assertEquals(saved, disk.loadAlarms().single())
            assertTrue(disk.loadMeta(snoozeKey(alarm.id)).isNullOrEmpty())
        }
    }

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

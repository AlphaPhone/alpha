package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockLogicTest {
    @Test
    fun sourceMenuRetiresClockControlsUntilAllMenusAreGone() {
        var changes = 0
        val mounts = ClockScreenMounts { changes++ }
        val source = Any()
        val alarm = Any()
        mounts.cover(source, true)
        assertTrue(mounts.covered)
        mounts.cover(alarm, true)
        mounts.cover(source, false)
        assertTrue(mounts.covered)
        mounts.cover(alarm, false)
        assertFalse(mounts.covered)
        assertEquals(4, changes)
    }

    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    @Test
    fun fullOpenAndBootMoveOnlyFutureWallAlarmsAfterARecordedZoneChange() {
        val now = java.time.Instant.parse("2026-07-01T05:00:00Z").toEpochMilli()
        val west = ZoneId.of("America/Los_Angeles")
        val base = AlarmRecord("wake", 7, 0, nextTriggerEpochMs = now + 3_600_000L)
        val snoozed = base.copy(id = "later", nextTriggerEpochMs = now + 120_000L)
        val due = base.copy(id = "due", nextTriggerEpochMs = now)
        val ringing = due.copy(id = "ring", isRinging = true)
        for (boot in listOf(false, true)) {
            val disk = InMemoryClockPersistence()
            val original = listOf(base, snoozed, due, ringing)
            original.forEach(disk::upsertAlarm)
            disk.putMeta(snoozeKey(snoozed.id), snoozed.nextTriggerEpochMs.toString())
            ClockStore(disk, wallClockMs = { now }, zoneProvider = { ZoneOffset.UTC })
            ClockStore(disk, wallClockMs = { now }, zoneProvider = { west }, advanceTimersOnOpen = false)
            assertEquals(original, disk.loadAlarms())
            val moved = base.copy(nextTriggerEpochMs = now + 9 * 3_600_000L)
            if (boot) {
                disk.loadAlarmsInZone(now, west)
            } else {
                val armed = mutableListOf<AlarmRecord>()
                val scheduler = object : ClockAlertScheduler by NoOpClockAlertScheduler {
                    override fun scheduleAlarm(alarm: AlarmRecord) { armed += alarm }
                }
                ClockStore(disk, scheduler, wallClockMs = { now }, zoneProvider = { west })
                assertEquals(listOf(moved), armed)
            }
            assertEquals(listOf(moved, snoozed, due, ringing), disk.loadAlarms())
        }
    }

    private class MovedZoneScheduler(private val changedAt: Long) : ClockAlertScheduler by NoOpClockAlertScheduler {
        val armed = mutableListOf<AlarmRecord>()
        override fun zoneChangedAt(zone: ZoneId) = changedAt
        override fun scheduleAlarm(alarm: AlarmRecord) { armed += alarm }
        override fun cancelAlarm(alarmId: String) { armed.removeAll { it.id == alarmId } }
    }

    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    @Test
    fun ownerUnavailableAtTheChangeRearmsOnceInsteadOfRingingInTheOldZone() {
        val old = java.time.Instant.parse("2026-07-01T07:00:00Z").toEpochMilli()
        val west = ZoneId.of("America/Los_Angeles")
        val change = old - 3_600_000L
        val scheduler = MovedZoneScheduler(change)
        val wake = AlarmRecord("wake", 7, 0, nextTriggerEpochMs = old)
        val alreadyDue = wake.copy(id = "due", nextTriggerEpochMs = change)
        val snoozed = wake.copy(id = "snoozed")
        val disk = InMemoryClockPersistence()
        listOf(wake, alreadyDue, snoozed).forEach(disk::upsertAlarm)
        disk.putMeta(snoozeKey(snoozed.id), old.toString())
        disk.loadAlarmsInZone(change - 1, ZoneOffset.UTC)
        val other = InMemoryClockPersistence()
        other.upsertAlarm(wake)
        other.loadAlarmsInZone(change, west, scheduler)
        assertTrue(scheduler.armed.isEmpty())
        val moved = wake.copy(nextTriggerEpochMs = old + 7 * 3_600_000L)
        fun delivery(id: String, now: Long) = ClockAlarmReceiver.alarmForDelivery(disk, scheduler, id, now, west)
        repeat(2) {
            assertEquals(moved, delivery("wake", old))
            assertFalse(ClockAlarmReceiver.shouldFireAlarm(moved, old))
        }
        assertEquals(alreadyDue, delivery("due", old))
        assertEquals(snoozed, delivery("snoozed", old))
        assertTrue(ClockAlarmReceiver.shouldFireAlarm(delivery("wake", moved.nextTriggerEpochMs), moved.nextTriggerEpochMs))
        assertEquals(listOf(moved), scheduler.armed)
        val fresh = InMemoryClockPersistence()
        fresh.upsertAlarm(wake)
        fresh.loadAlarmsInZone(change + 1, ZoneOffset.UTC)
        assertEquals(wake, ClockAlarmReceiver.alarmForDelivery(fresh, scheduler, "wake", old, west))
        assertEquals(listOf(moved), scheduler.armed)
    }

    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    @Test
    fun verifiedOpenKeepsTheMovedOccurrenceIfDueAndSettlesItIfMissed() {
        val due = java.time.Instant.parse("2026-07-01T07:00:00Z").toEpochMilli()
        val change = due - 3_600_000L
        val west = ZoneId.of("America/Los_Angeles")
        val wake = AlarmRecord("wake", 7, 0, nextTriggerEpochMs = due + 7 * 3_600_000L)
        for (delay in listOf(60_000L, ClockStore.MAX_RINGING_AGE_MS)) {
            val disk = InMemoryClockPersistence()
            val scheduler = MovedZoneScheduler(change)
            disk.upsertAlarm(wake)
            disk.loadAlarmsInZone(change - 1, west)
            val now = due + delay
            val store = ClockStore(disk, scheduler, wallClockMs = { now }, zoneProvider = { ZoneOffset.UTC })
            val alarm = store.uiState.value.alarms.single()
            if (delay < ClockStore.MAX_RINGING_AGE_MS) {
                assertEquals(due, alarm.nextTriggerEpochMs)
                assertTrue(ClockAlarmReceiver.shouldFireAlarm(alarm, now))
                assertEquals(listOf(alarm), scheduler.armed)
            } else {
                assertTrue(alarm.missed)
                assertFalse(alarm.enabled)
                assertTrue(scheduler.armed.isEmpty())
            }
        }
    }

    @Test
    fun rebootRearmsRecentInterruptionsWithoutReplayingStaleOneShots() {
        val now = 1_800_000_000_000L
        val alarm = AlarmRecord("wake", 8, 15, isRinging = true, nextTriggerEpochMs = now - 30_000L)
        fun reboot(value: AlarmRecord) = ClockAlarmReceiver.restoreAlarm(value, now, ZoneOffset.UTC, false, null, true)
        assertTrue(ClockAlarmReceiver.shouldFireAlarm(reboot(alarm), now))
        assertEquals(alarm, ClockAlarmReceiver.restoreAlarm(alarm, now, ZoneOffset.UTC, true, null))
        val stale = alarm.copy(nextTriggerEpochMs = now - ClockStore.MAX_RINGING_AGE_MS - 1)
        assertEquals(stale.copy(enabled = false, isRinging = false, nextTriggerEpochMs = 0L, missed = true), reboot(stale))
        val repeating = reboot(stale.copy(daysMask = 127))
        assertTrue(repeating.enabled && !repeating.isRinging && repeating.nextTriggerEpochMs > now)
        assertEquals(alarm.nextTriggerEpochMs, reboot(alarm.copy(isRinging = false)).nextTriggerEpochMs)
    }

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    @Test
    fun restoreDoesNotSkipDueAlarmsOrResurrectMissedOneShots() {
        val now = 1_800_000_000_000L
        val due = AlarmRecord("morning", 7, 30, nextTriggerEpochMs = now - ClockStore.MAX_RINGING_AGE_MS + 1)
        val stale = due.copy(nextTriggerEpochMs = due.nextTriggerEpochMs - 1)
        for (reboot in listOf(true, false)) {
            for (clockChanged in listOf(true, false)) {
                fun restore(value: AlarmRecord, snooze: Long? = null) =
                    ClockAlarmReceiver.restoreAlarm(value, now, ZoneOffset.UTC, clockChanged, snooze, reboot)
                assertEquals(due, restore(due))
                assertEquals(due, restore(due, due.nextTriggerEpochMs))
                assertTrue(ClockAlarmReceiver.shouldFireAlarm(restore(due), now))
                assertFalse(ClockAlarmReceiver.shouldFireAlarm(stale, now))
                assertEquals(stale.copy(enabled = false, nextTriggerEpochMs = 0L, missed = true), restore(stale))
                val next = restore(stale.copy(daysMask = 127))
                assertTrue(next.enabled && !next.isRinging && next.nextTriggerEpochMs > now)
                assertEquals(next, restore(next))
            }
        }
    }

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    @Test
    fun gapPreservesWallMinutesAndFallOverlapCanUseTheSecondOccurrence() {
        val zone = ZoneId.of("America/New_York")
        val spring = LocalDateTime.of(2026, 3, 8, 0, 0).atZone(zone)
        val fall = LocalDateTime.of(2026, 11, 1, 1, 30).atZone(zone)
        fun trigger(hour: Int, from: Long) = AlarmScheduleCalculator.computeNextTriggerEpochMs(hour, 30, 0, from, zone)
        assertEquals(spring.withHour(3).withMinute(30).toInstant().toEpochMilli(), trigger(2, spring.toInstant().toEpochMilli()))
        assertEquals(fall.withLaterOffsetAtOverlap().toInstant().toEpochMilli(), trigger(1, fall.toInstant().toEpochMilli()))
        val gap = trigger(2, spring.toInstant().toEpochMilli())
        assertTrue(AlarmScheduleCalculator.matchesWall(2, 30, 1, gap, zone))
        assertFalse(AlarmScheduleCalculator.matchesWall(2, 30, 2, gap, zone))
        assertTrue(AlarmScheduleCalculator.matchesWall(1, 30, 1, fall.withLaterOffsetAtOverlap().toInstant().toEpochMilli(), zone))
    }

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    @Test
    fun missedAlarmSurvivesReopeningAndOnlyItsOwnNoticeCanBeCleared() {
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val start = 1_800_000_000_000L
        var now = start
        val alarm = AlarmRecord("wake", 8, 15, isRinging = true, nextTriggerEpochMs = start)
        val request = ClockAlarmAudioRequest("wake", RingingAlert.Kind.ALARM, "Alarm", "", null, true, start)
        persistence.upsertAlarm(alarm)
        fun open() = ClockStore(persistence, scheduler, wallClockMs = { now }, zoneProvider = { ZoneOffset.UTC })
        val initial = open()
        assertEquals(ClockStore.MAX_RINGING_AGE_MS, request.silenceAfter(start - 1))
        assertNull(request.copy(kind = RingingAlert.Kind.TIMER).silenceAfter(start))
        now += ClockStore.MAX_RINGING_AGE_MS - 1
        initial.tick()
        assertEquals("wake", initial.uiState.value.ringingAlert?.id)
        assertEquals(1L, request.silenceAfter(now))
        now++
        initial.tick()
        assertNull(initial.uiState.value.ringingAlert)
        assertEquals(0L, request.silenceAfter(now))
        assertTrue("wake" in scheduler.canceledAlarmIds)
        val reopened = open()
        val missed = reopened.uiState.value.alarms.single()
        assertTrue(missed.missed)
        assertFalse(missed.enabled)
        val body = ClockJsonCodec.encodeSyncSnapshotBody(1, listOf(missed), emptyList(), null,
            emptyList(), emptyList(), emptyMap(), emptyMap(), now)
        assertTrue(body.contains(""""missed":true"""))
        assertFalse(reopened.acknowledgeMissedAlarm(missed.copy(label = "different")))
        assertTrue(reopened.acknowledgeMissedAlarm(missed))
        assertFalse(reopened.acknowledgeMissedAlarm(missed))
        assertEquals(missed.copy(missed = false), open().uiState.value.alarms.single())
    }

    private class RecordingScheduler : ClockAlertScheduler {
        val scheduledAlarms = mutableListOf<AlarmRecord>()
        val canceledAlarmIds = mutableListOf<String>()
        val scheduledTimers = mutableListOf<TimerRecord>()
        val canceledTimerIds = mutableListOf<String>()

        override fun scheduleAlarm(alarm: AlarmRecord) {
            scheduledAlarms += alarm
        }

        override fun cancelAlarm(alarmId: String) {
            canceledAlarmIds += alarmId
        }

        override fun scheduleTimer(timer: TimerRecord) {
            scheduledTimers += timer
        }

        override fun cancelTimer(timerId: String) {
            canceledTimerIds += timerId
        }
    }

    @Test
    fun nextAlarmCalculationHandlesOneShotRepeatingAndNextDayRollover() {
        val utc = ZoneOffset.UTC
        val tuesdayMorning = LocalDateTime.of(2026, 12, 8, 8, 0).atZone(utc).toInstant().toEpochMilli()

        val laterToday = AlarmScheduleCalculator.computeNextTriggerEpochMs(9, 30, 0, tuesdayMorning, utc)
        val expectedLater = LocalDateTime.of(2026, 12, 8, 9, 30).atZone(utc).toInstant().toEpochMilli()
        assertEquals(expectedLater, laterToday)

        val tomorrowMorning = AlarmScheduleCalculator.computeNextTriggerEpochMs(7, 0, 0, tuesdayMorning, utc)
        val expectedTomorrow = LocalDateTime.of(2026, 12, 9, 7, 0).atZone(utc).toInstant().toEpochMilli()
        assertEquals(expectedTomorrow, tomorrowMorning)

        val fridayOnly = AlarmScheduleCalculator.computeNextTriggerEpochMs(
            hour = 6,
            minute = 45,
            daysMask = AlarmScheduleCalculator.MASK_FRI,
            afterEpochMs = tuesdayMorning,
            zone = utc,
        )
        val expectedFriday = LocalDateTime.of(2026, 12, 11, 6, 45).atZone(utc).toInstant().toEpochMilli()
        assertEquals(expectedFriday, fridayOnly)

        assertEquals("Weekdays", AlarmScheduleCalculator.formatRepeatSummary(AlarmScheduleCalculator.MASK_WEEKDAYS))
        assertEquals("Every day", AlarmScheduleCalculator.formatRepeatSummary(AlarmScheduleCalculator.MASK_EVERY_DAY))
        assertEquals("Once", AlarmScheduleCalculator.formatRepeatSummary(0))
    }

    @Test
    fun alarmLifecycleSchedulesCancelsSnoozesAndDismissesCorrectly() {
        var nowMs = LocalDateTime.of(2026, 12, 8, 6, 0).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val store = ClockStore(
            persistence = persistence,
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
        )

        val visit = store.openNewAlarmDraft(hour = 7, minute = 15)
        assertTrue(store.updateAlarmDraftLabel(visit, "Morning Run"))
        assertTrue(store.toggleAlarmDraftDay(visit, AlarmScheduleCalculator.MASK_MON))
        assertTrue(store.toggleAlarmDraftDay(visit, AlarmScheduleCalculator.MASK_WED))
        assertTrue(store.openSnooze(visit))
        assertTrue(store.finishSnooze(requireNotNull(store.uiState.value.alarmDraft?.snoozeVisit), 15))
        val saved = requireNotNull(store.saveAlarmDraft(visit))

        assertEquals("Morning Run", saved.label)
        assertTrue(saved.enabled)
        assertEquals(1, scheduler.scheduledAlarms.size)
        assertEquals(1, persistence.loadAlarms().size)

        assertTrue(store.toggleAlarm(saved.id))
        assertFalse(store.uiState.value.alarms.single().enabled)
        assertEquals(listOf(saved.id), scheduler.canceledAlarmIds)

        assertTrue(store.toggleAlarm(saved.id))
        assertTrue(store.uiState.value.alarms.single().enabled)

        assertTrue(store.triggerAlarmRinging(saved.id))
        assertNotNull(store.uiState.value.ringingAlert)

        assertTrue(store.snoozeAlarm(saved.id))
        assertNull(store.uiState.value.ringingAlert)
        assertEquals(nowMs + 15 * 60_000L, store.uiState.value.alarms.single().nextTriggerEpochMs)

        assertTrue(store.triggerAlarmRinging(saved.id))
        assertTrue(store.dismissAlarm(saved.id))
        assertNull(store.uiState.value.ringingAlert)
        assertTrue(store.uiState.value.alarms.single().enabled)

        assertTrue(store.deleteAlarm(saved.id))
        assertTrue(store.uiState.value.alarms.isEmpty())
        assertTrue(persistence.loadAlarms().isEmpty())
    }

    // spec/app/clock/alarms.md, "Creating an alarm assigns the next id and schedules it enabled when under the limit"
    // spec/app/clock/alarms.md, "Snoozing a ringing alarm schedules it for its snooze duration in the future"
    // spec/app/clock/alarms.md, "Dismissing disables a one-off alarm and advances a repeating alarm to its next occurrence"
    @Test
    fun alarmCommandsRequireOneMatchingOccurrenceAndNeverConsumeAnIdleAlarm() {
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(persistence, RecordingScheduler())
        val a = requireNotNull(store.createAlarmDirectly(7, 30, "Breakfast"))
        val b = requireNotNull(store.createAlarmDirectly(8, 30, "Train"))
        assertFalse(store.dismissAlarm())
        assertFalse(store.snoozeAlarm())
        assertFalse(store.snoozeAlarm(a.id))
        assertTrue(store.triggerAlarmRinging(a.id))
        assertFalse(store.dismissAlarm(matchHour = 8))
        assertFalse(store.dismissAlarm(matchLabel = "Train"))
        store.applyParsedIntent(requireNotNull(ClockIntentParser.parse(
            ClockIntentParser.ACTION_SNOOZE_ALARM, message = "Train", snoozeMinutes = 5,
        )))
        assertTrue(store.triggerAlarmRinging(b.id))
        assertFalse(store.dismissAlarm())
        assertFalse(store.snoozeAlarm())
        assertTrue(store.dismissAlarm(matchHour = 8, matchLabel = "TRAIN"))
        assertFalse(store.triggerAlarmRinging(b.id))
        assertFalse(store.snoozeAlarm(a.id, 61))
        assertTrue(store.snoozeAlarm(a.id, 5))
        assertFalse(store.snoozeAlarm(a.id))
        assertTrue(store.dismissAlarm(matchLabel = "breakfast"))
        assertTrue(persistence.loadMeta(snoozeKey(a.id)).isNullOrEmpty())
        assertFalse(store.dismissAlarm(a.id))
    }

    // spec/app/clock/alarms.md, "Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision"
    // spec/app/clock/alarms.md, "Ask Alpha can review a saved alarm only while it is idle and its settings are loaded"
    @Test
    fun editingAnAlarmRetiresItsSnooze() {
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(persistence, RecordingScheduler())
        val alarm = requireNotNull(store.createAlarmDirectly(6, 30))
        requireNotNull(store.createAlarmDirectly(10, 30))
        val first = setOf("Edit alarm in row 1", "Alarm options in row 1")
        val second = setOf("Edit alarm in row 2", "Alarm options in row 2")
        val rows = first + second
        fun offered(clock: ClockStore, labels: Set<String> = rows): Set<String>? {
            val frames = ClockScreenFrames { labels.associateWith { it } }
            val state = clock.uiState.value
            frames.rendered(state)
            val actions = ScreenActions<Any, ClockScreenFrame> { clock.clockScreenSurface(it, frames) }
            return actions.offer(Any(), frames.current(state))?.targets?.map { it.label }?.toSet()
        }
        assertEquals(rows, offered(store))
        assertTrue(store.triggerAlarmRinging(alarm.id))
        assertTrue(store.snoozeAlarm(alarm.id))
        assertEquals(second, offered(store))
        assertEquals(second, offered(ClockStore(persistence, RecordingScheduler())))
        assertTrue(store.openAlarmOptions(AlarmRow(store.uiState.value.overview, 0)))
        val menu = requireNotNull(store.uiState.value.alarmOptions)
        assertNull(offered(store, rows + menu.marker + EDIT_ALARM_OPTION))
        assertTrue(store.closeAlarmOptions(menu))
        val edit = requireNotNull(store.openEditAlarmDraft(alarm.id))
        assertNull(offered(store, setOf(CANCEL_ALARM_LABEL, ALARM_LABEL_FIELD)))
        assertTrue(store.updateAlarmDraftTime(edit, 8, 45))
        assertNotNull(store.saveAlarmDraft(edit))
        assertEquals(rows, offered(store))
        assertTrue(persistence.loadMeta(snoozeKey(alarm.id)).isNullOrEmpty())
        assertFalse(store.dismissAlarm(alarm.id))
        val row = AlarmRow(store.uiState.value.overview, 0)
        assertTrue(store.openAlarmOptions(row))
        val reopened = requireNotNull(store.uiState.value.alarmOptions)
        assertEquals(setOf(EDIT_ALARM_OPTION), offered(store, rows + reopened.marker + EDIT_ALARM_OPTION))
        persistence.putMeta(snoozeKey(alarm.id), row.alarm.nextTriggerEpochMs.toString())
        store.reloadFromPersistence()
        assertNull(store.uiState.value.alarmOptions)
        assertEquals(second, offered(store))
        assertTrue(store.dismissAlarm(alarm.id))
        assertEquals(rows, offered(store))
        for (hour in 11..15) requireNotNull(store.createAlarmDirectly(hour, 30))
        val visible = ClockTab.entries.map { it.label }.toSet() + NEW_ALARM_LABEL + (1..6).flatMap {
            listOf("Edit alarm in row $it", "Alarm options in row $it")
        }
        assertEquals(visible, offered(store, visible + "Alarm options in row 7"))
    }

    // spec/app/clock/alarms.md, "Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision"
    @Test
    fun savingAnOffAlarmKeepsItOffAndDeletionBelongsToOneVisit() {
        val disk = InMemoryClockPersistence()
        val alarm = AlarmRecord("wake", 7, 15, enabled = false)
        disk.upsertAlarm(alarm)
        val scheduler = RecordingScheduler()
        val store = ClockStore(disk, scheduler)
        val visit = requireNotNull(store.openEditAlarmDraft(alarm.id))
        assertTrue(store.updateAlarmDraftTime(visit, 8, 30))
        val saved = requireNotNull(store.saveAlarmDraft(visit))
        assertEquals(8 to 30, saved.hour to saved.minute)
        assertFalse(saved.enabled)
        assertEquals(0L, saved.nextTriggerEpochMs)
        assertEquals(saved, disk.loadAlarms().single())
        assertTrue(ClockJsonCodec.encodeUpdateAlarmBody(saved).contains(""""enabled":false"""))
        assertTrue(store.uiState.value.statusBanner.orEmpty().contains("off"))
        assertTrue(scheduler.scheduledAlarms.isEmpty())
        assertFalse(store.deleteAlarm(AlarmDeletion(alarm)))
        assertFalse(store.toggleAlarm(alarm))
        val previous = requireNotNull(store.openEditAlarmDraft(saved.id))
        assertTrue(store.closeAlarmDraft(previous))
        val current = requireNotNull(store.openEditAlarmDraft(saved.id))
        assertFalse(store.deleteAlarm(AlarmDeletion(saved, previous)))
        assertFalse(store.deleteAlarm(AlarmDeletion(saved)))
        assertTrue(store.openSnooze(current))
        assertFalse(store.deleteAlarm(AlarmDeletion(saved, current)))
        assertTrue(store.finishSnooze(requireNotNull(store.uiState.value.alarmDraft?.snoozeVisit), null))
        assertTrue(store.deleteAlarm(AlarmDeletion(saved, current)))
        assertNull(store.uiState.value.alarmDraft)
        assertTrue(disk.loadAlarms().isEmpty())
    }

    // spec/app/clock/alarms.md, "Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision"
    @Test
    fun saveAndDeleteKeepTheDraftWhenTheAlarmChangedInTheListOrInStorage() {
        for (removed in listOf(false, true)) for (inList in listOf(false, true)) {
            val disk = InMemoryClockPersistence()
            val alarm = AlarmRecord("wake", 7, 0, enabled = false)
            disk.upsertAlarm(alarm)
            val scheduler = RecordingScheduler()
            val events = mutableListOf<ClockSyncEvent>()
            val store = ClockStore(disk, scheduler, onSyncEvent = { events += it })
            val visit = requireNotNull(store.openEditAlarmDraft(alarm.id))
            assertTrue(store.updateAlarmDraftLabel(visit, "Keep my draft"))
            val draft = store.uiState.value.alarmDraft
            if (removed) disk.deleteAlarm(alarm.id) else disk.upsertAlarm(alarm.copy(hour = 8))
            if (inList) {
                store.reloadFromPersistence()
                disk.upsertAlarm(alarm)
            }
            val listed = store.uiState.value.alarms
            val stored = disk.loadAlarms()
            assertNull(store.saveAlarmDraft(visit))
            assertNotNull(store.uiState.value.statusBanner)
            store.clearStatusBanner()
            assertFalse(store.deleteAlarm(AlarmDeletion(alarm, visit)))
            assertNotNull(store.uiState.value.statusBanner)
            assertEquals(draft, store.uiState.value.alarmDraft)
            assertEquals(listed, store.uiState.value.alarms)
            assertEquals(stored, disk.loadAlarms())
            assertTrue(events.isEmpty())
            assertTrue(scheduler.scheduledAlarms.isEmpty())
            assertTrue(scheduler.canceledAlarmIds.isEmpty())
        }
    }

    // spec/app/clock/timers.md, "Creating a timer adds a ready or running countdown under the limit"
    @Test
    fun fullClockKeepsDraftsAndSchedulesAndAllowsEditingAnExistingAlarm() {
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(persistence, scheduler, onSyncEvent = { events += it })
        assertNull(store.createAlarmDirectly(24, 0))
        assertNull(store.createAlarmDirectly(8, 60))
        assertNull(store.createAlarmDirectly(8, 0, daysMask = 128))
        assertNull(ClockIntentParser.parse(ClockIntentParser.ACTION_SET_ALARM, hour = 8, minute = 70))
        assertNull(ClockIntentParser.parse(ClockIntentParser.ACTION_DISMISS_ALARM, hour = 25))
        assertNull(ClockIntentParser.parse(ClockIntentParser.ACTION_SET_TIMER, lengthSeconds = 86_401))
        for (ms in listOf(0L, 999L, 86_400_001L, Long.MAX_VALUE)) assertNull(store.createAndStartTimer(ms))
        repeat(64) { requireNotNull(store.createAlarmDirectly(7, it % 60)) }
        repeat(16) { requireNotNull(store.createAndStartTimer(86_400_000L)) }
        val alarms = persistence.loadAlarms()
        val timers = persistence.loadTimers()
        val visit = store.openNewAlarmDraft()
        assertTrue(store.updateAlarmDraftLabel(visit, "Keep"))
        val draft = store.uiState.value.alarmDraft
        assertNull(store.saveAlarmDraft(visit))
        assertEquals(draft, store.uiState.value.alarmDraft)
        assertTrue(store.uiState.value.statusBanner.orEmpty().contains("64"))
        val alarm = requireNotNull(ClockIntentParser.parse(ClockIntentParser.ACTION_SET_ALARM, hour = 7, skipUi = true))
        assertFalse(store.applyParsedIntent(alarm))
        assertTrue(store.closeAlarmDraft(visit))
        store.selectTab(ClockTab.TIMER)
        val full = store.uiState.value
        val visible = buildSet {
            ClockTab.entries.forEach { add(it.label) }
            add(NEW_TIMER_LABEL)
            for (preset in full.overview.timerPresets()) add(preset.label)
            for (index in full.timers.indices) {
                val row = requireNotNull(full.overview.timerRow(index))
                add(row.cardKey)
                add(row.label)
            }
        }.associateWith { Any() }
        val frames = ClockScreenFrames { visible }
        frames.rendered(full)
        val actions = ScreenActions<Any, ClockScreenFrame> { store.clockScreenSurface(it, frames) }
        val targets = requireNotNull(actions.offer(Any(), frames.current(full))).targets
        assertEquals(27, targets.size)
        assertEquals(listOf("1m", "3m", "5m", "10m", "15m", "30m"),
            targets.filter { it.role == "option-disabled" }.map { it.label })
        val creator = store.openTimerCreator()
        store.updateTimerCreator(label = "Tea")
        assertNull(store.startTimerFromCreator())
        val timer = requireNotNull(ClockIntentParser.parse(ClockIntentParser.ACTION_SET_TIMER, lengthSeconds = 30, skipUi = true))
        assertFalse(store.applyParsedIntent(timer))
        assertEquals(creator, store.uiState.value.timerCreatorVisit)
        assertEquals("Tea", store.uiState.value.timerCreatorLabel)
        assertTrue(store.uiState.value.statusBanner.orEmpty().contains("16"))
        assertEquals(alarms, persistence.loadAlarms())
        assertEquals(timers, persistence.loadTimers())
        assertEquals(alarms, scheduler.scheduledAlarms)
        assertEquals(timers, scheduler.scheduledTimers)
        assertEquals(80, events.size)
        store.closeTimerCreator()
        store.selectTab(ClockTab.ALARMS)
        val edit = requireNotNull(store.openEditAlarmDraft(alarms.first().id))
        assertTrue(store.updateAlarmDraftLabel(edit, "Edited"))
        assertEquals("Edited", store.saveAlarmDraft(edit)?.label)
        assertEquals(64, persistence.loadAlarms().size)
    }

    // spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer"
    @Test
    fun timerExtensionKeepsTheResetDurationAndRefusesUnrepresentableDeadlines() {
        val now = 1_765_000_000_000L
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(persistence, scheduler, wallClockMs = { now }, onSyncEvent = { events += it })
        val timer = requireNotNull(store.createAndStartTimer(86_400_000L))
        assertTrue(store.addMinuteToTimer(timer.id))
        assertEquals(now + 86_460_000L, scheduler.scheduledTimers.last().endEpochMs)
        assertTrue(store.pauseTimer(timer.id))
        assertTrue(store.addMinuteToTimer(timer.id))
        store.reloadFromPersistence()
        val paused = store.uiState.value.timers.single()
        assertEquals(86_400_000L, paused.durationMs)
        assertEquals(86_520_000L, paused.remainingMs)
        assertTrue(store.resumeTimer(timer.id))
        assertEquals(ClockSyncEvent.UpdateTimer(timer.id, "resume"), events.last())
        assertTrue(store.resetTimer(timer.id))
        val dispatched = events.size
        assertFalse(store.addMinuteToTimer(timer.id))
        assertFalse(store.resetTimer(timer.id))
        assertEquals(dispatched, events.size)
        assertEquals(86_400_000L, persistence.loadTimers().single().remainingMs)
        assertTrue(store.resumeTimer(timer.id))
        assertEquals(ClockSyncEvent.UpdateTimer(timer.id, "start"), events.last())
        val overflow = paused.copy(remainingMs = MAX_CLOCK_WIRE_MS - now + 1L)
        persistence.upsertTimer(overflow)
        store.reloadFromPersistence()
        assertFalse(store.resumeTimer(timer.id))
        assertFalse(store.addMinuteToTimer(timer.id))
        assertEquals(overflow, persistence.loadTimers().single())
        assertEquals(4, scheduler.scheduledTimers.size)
    }

    // spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer"
    @Test
    fun addingTimeAfterAClockRollbackExtendsTheDeadlineWithoutRestoringElapsedTime() {
        var now = 1_765_000_000_000L
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(persistence, scheduler, wallClockMs = { now }, onSyncEvent = { events += it })
        val timer = requireNotNull(store.createAndStartTimer(90_000L))
        now += 30_000L
        store.tick()
        assertEquals(60_000L, store.uiState.value.timers.single().remainingMs)
        now -= 30_000L
        assertTrue(store.addMinuteToTimer(timer.id))
        store.reloadFromPersistence()
        val extended = store.uiState.value.timers.single()
        assertEquals(120_000L, extended.remainingMs)
        assertEquals(timer.endEpochMs + 60_000L, extended.endEpochMs)
        assertEquals(extended, scheduler.scheduledTimers.last())
        val unsafe = extended.copy(endEpochMs = MAX_CLOCK_WIRE_MS - 59_999L)
        persistence.upsertTimer(unsafe)
        store.reloadFromPersistence()
        assertFalse(store.addMinuteToTimer(timer.id))
        assertEquals(unsafe, persistence.loadTimers().single())
        assertEquals(2, scheduler.scheduledTimers.size)
        assertEquals(2, events.size)
    }

    @Test
    fun countdownTimerTicksPausesResumesAddsMinuteAndCompletes() {
        var nowMs = 1_765_000_000_000L
        val scheduler = RecordingScheduler()
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
        )

        val timer = requireNotNull(store.createAndStartTimer(120_000L, "Pour over"))
        assertEquals(TimerStatus.RUNNING, timer.status)
        assertEquals(1, scheduler.scheduledTimers.size)

        nowMs += 30_000L
        store.tick()
        assertEquals(90_000L, store.uiState.value.timers.single().remainingMs)

        assertTrue(store.pauseTimer(timer.id))
        assertEquals(TimerStatus.PAUSED, store.uiState.value.timers.single().status)
        assertEquals(listOf(timer.id), scheduler.canceledTimerIds)

        nowMs += 45_000L
        store.tick()
        assertEquals(90_000L, store.uiState.value.timers.single().remainingMs)

        assertTrue(store.resumeTimer(timer.id))
        assertTrue(store.addMinuteToTimer(timer.id))
        assertEquals(150_000L, store.uiState.value.timers.single().remainingMs)

        nowMs += 150_000L
        store.tick()
        assertEquals(TimerStatus.RINGING, store.uiState.value.timers.single().status)
        assertNotNull(store.uiState.value.ringingAlert)

        assertTrue(store.respondToRing(store.uiState.value.ringingAlert, snooze = false))
        assertNull(store.uiState.value.ringingAlert)
        assertEquals(TimerStatus.IDLE, store.uiState.value.timers.single().status)
    }

    @Test
    fun stopwatchTracksElapsedTimeLapsFastestAndSlowestAccurately() {
        var monoMs = 10_000L
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            monotonicClockMs = { monoMs },
            zoneProvider = { ZoneOffset.UTC },
        )

        store.startStopwatch()
        monoMs += 5_250L
        store.tick()
        assertEquals("00:05.25", AlarmScheduleCalculator.formatStopwatch(store.uiState.value.stopwatch.currentElapsedMs))

        val lap1 = requireNotNull(store.recordStopwatchLap())
        assertEquals(1, lap1.number)
        assertEquals(5_250L, lap1.lapDurationMs)

        monoMs += 3_100L
        val lap2 = requireNotNull(store.recordStopwatchLap())
        assertEquals(2, lap2.number)
        assertEquals(3_100L, lap2.lapDurationMs)
        assertEquals(8_350L, lap2.totalElapsedMs)

        assertEquals(2, store.uiState.value.stopwatch.fastestLapNumber)
        assertEquals(1, store.uiState.value.stopwatch.slowestLapNumber)

        store.pauseStopwatch()
        monoMs += 9_000L
        store.tick()
        assertEquals(8_350L, store.uiState.value.stopwatch.currentElapsedMs)

        store.resetStopwatch()
        assertEquals(0L, store.uiState.value.stopwatch.currentElapsedMs)
        assertTrue(store.uiState.value.stopwatch.laps.isEmpty())
    }

    // spec/app/clock/world.md, "Adding a city appends it once while under the limit"
    @Test
    fun worldClockSearchAddRemoveAndOffsetsWorkAcrossZones() {
        val fixedEpoch = LocalDateTime.of(2026, 12, 8, 18, 0).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            wallClockMs = { fixedEpoch },
            zoneProvider = { ZoneOffset.UTC },
        )

        val tokyoMatch = WorldClockCatalog.search("tokyo").first()
        val added = requireNotNull(store.addWorldCity(tokyoMatch.city, tokyoMatch.region, tokyoMatch.timeZoneId))
        assertEquals("Tokyo", added.city)
        assertEquals("Asia/Tokyo", added.timeZoneId)
        assertEquals(1, store.uiState.value.worldCities.size)

        val offsetLabel = AlarmScheduleCalculator.formatWorldOffsetRelative(fixedEpoch, "Asia/Tokyo", ZoneOffset.UTC)
        assertEquals("Tomorrow | +9h", offsetLabel)

        assertNull(store.addWorldCity("Tokyo", "Japan", "Asia/Tokyo"))
        assertTrue(store.removeWorldCity(added.id))
        assertTrue(store.uiState.value.worldCities.isEmpty())
        val cities = WorldClockCatalog.allCities.filterNot { it == tokyoMatch }.take(24)
        for (city in cities) requireNotNull(store.addWorldCity(city.city, city.region, city.timeZoneId))
        assertNull(store.addWorldCity(tokyoMatch.city, tokyoMatch.region, tokyoMatch.timeZoneId))
        assertEquals(cities.map { it.city }, store.uiState.value.worldCities.map { it.city })
        store.selectTab(ClockTab.WORLD)
        assertTrue(store.openCityOptions(CityRow(store.uiState.value.overview, 0)))
        requireNotNull(store.createAlarmDirectly(7, 30))
        assertEquals("clock-alarms", store.uiState.value.screenPage()?.layer)
        assertTrue(store.openAlarmOptions(AlarmRow(store.uiState.value.overview, 0)))
        requireNotNull(store.createAndStartTimer(60_000L))
        assertEquals("clock-timer", store.uiState.value.screenPage()?.layer)
    }

    // spec/app/clock/world.md, "Adding a city appends it once while under the limit"
    @Test
    fun cityTapExpiresWhenTheQueryOrPinsChangeAndReturn() {
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(persistence)
        store.selectTab(ClockTab.WORLD)
        store.openAddCitySheet()
        store.updateCitySearch("India")
        fun firstRow() = requireNotNull(store.uiState.value.cityPicker).results().first()
        val beforeSearch = firstRow()
        store.updateCitySearch("Japan")
        store.updateCitySearch("India")
        assertNull(store.selectCity(beforeSearch))
        val beforePin = firstRow()
        persistence.upsertWorldCity(WorldCityRecord("remote", "Tokyo", "Japan", "Asia/Tokyo"))
        store.reloadFromPersistence()
        persistence.deleteWorldCity("remote")
        store.reloadFromPersistence()
        assertNull(store.selectCity(beforePin))
        assertTrue(persistence.loadWorldCities().isEmpty())
        val added = requireNotNull(store.selectCity(firstRow()))
        assertEquals("Mumbai", added.city)
        assertEquals(listOf(added), persistence.loadWorldCities())
    }

    // spec/app/clock/world.md, "Syncing from the resident agent admits only valid, unique, bounded city lists"
    @Test
    fun cityOverflowPreservesBothListsAndSyncsAlarmsUntilThereIsRoom() = runTest {
        var remoteCount = MAX_WORLD_CITIES + 1
        var alarms = """{"id":"remote","hour":6,"minute":0,"enabled":false}"""
        val pushed = mutableListOf<String>()
        val probe = object : BinderBrokerProbe {
            override val isConnected = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = true
            override fun unbind() = Unit
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val cities = (1..remoteCount).joinToString(",") { n ->
                    """{"id":"remote-$n","city":"City $n","timeZone":"UTC"}"""
                }
                val body = when (frame.method) {
                    "GET" -> """{"version":${1 + pushed.size},"alarms":[$alarms],"timers":[],"world":[$cities]}"""
                    "PUT" -> {
                        val patch = requireNotNull(frame.bodyJson)
                        pushed += patch
                        val added = patch.substringAfter(""""alarms":[""").substringBefore("""],"timers":""")
                        if (added.isNotEmpty()) alarms += ",$added"
                        val merged = patch.replace(""""alarms":[$added]""", """"alarms":[$alarms]""")
                        if ("\"world\"" in merged) merged else merged.dropLast(1) + ""","world":[$cities]}"""
                    }
                    else -> error(frame.method)
                }
                return BrokerResponseFrame(frame.callId, 200, body)
            }
        }
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(persistence, agentClient = ClockAgentClient(probe))
        val local = requireNotNull(store.addWorldCity("Tokyo", "Japan", "Asia/Tokyo"))
        val alarm = requireNotNull(store.saveAlarmDraft(store.openNewAlarmDraft()))
        assertFalse(store.syncWithAgent())
        assertTrue(store.uiState.value.statusBanner.orEmpty().contains("World Clock"))
        assertEquals(listOf(local), persistence.loadWorldCities())
        assertEquals(setOf(alarm.id, "remote"), store.uiState.value.alarms.map { it.id }.toSet())
        assertTrue(pushed.single().contains(alarm.id))
        assertFalse(pushed.single().contains("\"world\""))

        store.clearStatusBanner()
        remoteCount = MAX_WORLD_CITIES
        assertFalse(store.syncWithAgent())
        assertNull(store.uiState.value.statusBanner)
        assertEquals(listOf(local), store.uiState.value.worldCities)
        assertEquals(listOf(local), persistence.loadWorldCities())
        assertEquals(1, pushed.size)

        remoteCount = MAX_WORLD_CITIES - 1
        assertTrue(store.syncWithAgent())
        val merged = persistence.loadWorldCities()
        assertEquals((1..remoteCount).map { "remote-$it" } + local.id, merged.map { it.id })
        assertEquals(merged, store.uiState.value.worldCities)
        assertEquals(setOf(alarm.id, "remote"), persistence.loadAlarms().map { it.id }.toSet())
        assertEquals(2, pushed.size)
        assertEquals(merged.map { it.id }, requireNotNull(ClockJsonCodec.parseSnapshot(pushed.last())).world.map { it.id })
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test
    fun intentParserDatabaseSchemaScreenActionsAndAgentOpenAreWired() = runTest {
        assertTrue(ClockDbSchema.CREATE_ALARMS_TABLE_SQL.contains(ClockDbSchema.TABLE_ALARMS))
        assertTrue(ClockDbSchema.CREATE_TIMERS_TABLE_SQL.contains(ClockDbSchema.TABLE_TIMERS))
        assertTrue(ClockDbSchema.CREATE_WORLD_CITIES_TABLE_SQL.contains(ClockDbSchema.TABLE_WORLD_CITIES))

        val setAlarm = ClockIntentParser.parse(
            action = ClockIntentParser.ACTION_SET_ALARM,
            hour = 6,
            minute = 30,
            message = "Flight",
            days = listOf(2, 4),
            vibrate = true,
        ) as ParsedClockIntent.SetAlarm
        assertEquals(6, setAlarm.hour)
        assertEquals(30, setAlarm.minute)
        assertEquals(AlarmScheduleCalculator.MASK_MON or AlarmScheduleCalculator.MASK_WED, setAlarm.daysMask)

        val setTimer = ClockIntentParser.parse(
            action = ClockIntentParser.ACTION_SET_TIMER,
            lengthSeconds = 300,
            message = "Tea",
        ) as ParsedClockIntent.SetTimer
        assertEquals(300, setTimer.lengthSeconds)
        assertEquals("Tea", setTimer.message)

        assertEquals(ParsedClockIntent.ShowAlarms, ClockIntentParser.parse(ClockIntentParser.ACTION_SHOW_ALARMS))
        assertTrue(ClockIntentParser.parse(ClockIntentParser.ACTION_DISMISS_ALARM) is ParsedClockIntent.DismissAlarm)
        assertTrue(ClockIntentParser.parse(ClockIntentParser.ACTION_SNOOZE_ALARM, snoozeMinutes = 5) is ParsedClockIntent.SnoozeAlarm)

        val scheduler = RecordingScheduler()
        var elapsed = 1_000L
        var now = 1_800_000_000_000L
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(
            persistence = persistence, scheduler = scheduler,
            wallClockMs = { now }, monotonicClockMs = { elapsed }, zoneProvider = { ZoneId.of("UTC") },
        )
        val caller = Any()
        var mounts = emptyMap<String, Any>()
        val frames = ClockScreenFrames(now = { now }) { mounts }
        val actions = ScreenActions<Any, ClockScreenFrame> { store.clockScreenSurface(it, frames) }
        val tabs = ClockTab.entries.map { it.label }.toSet()
        fun rendered(labels: Set<String>) {
            mounts = labels.associateWith { mounts[it] ?: Any() }
            frames.rendered(store.uiState.value)
        }
        fun offer() = requireNotNull(actions.offer(caller, frames.current(store.uiState.value)))
        fun request(label: String, input: ScreenInput = ScreenInput.Press) = async(start = CoroutineStart.UNDISPATCHED) {
            val actionId = offer().targets.single { it.label == label }.id
            actions.perform(caller, frames.current(store.uiState.value), actionId, input)
        }

        val ownerControls = listOf("Open settings", "Allow notifications", "Notification settings")
        rendered(tabs + NEW_ALARM_LABEL + ownerControls)
        assertTrue(offer().targets.none { it.label in ownerControls })
        assertEquals("clock-alarms", offer().layer)
        val openAlarm = request(NEW_ALARM_LABEL)
        rendered(tabs)
        testScheduler.runCurrent()
        assertFalse(openAlarm.isCompleted)
        val alarmControls = setOf(CANCEL_ALARM_LABEL, ALARM_LABEL_FIELD, "Increase hour", "Save alarm")
        rendered(alarmControls - ALARM_LABEL_FIELD)
        assertEquals(true, openAlarm.await())
        assertEquals("clock-new-alarm", offer().layer)
        assertEquals(setOf(CANCEL_ALARM_LABEL, "Increase hour"), offer().targets.map { it.label }.toSet())
        rendered(alarmControls)
        val fillAlarm = request(ALARM_LABEL_FIELD, ScreenInput.Fill("Unsaved alarm"))
        assertFalse(fillAlarm.isCompleted)
        rendered(alarmControls)
        assertEquals(true, fillAlarm.await())
        val shiftAlarm = request("Increase hour")
        rendered(alarmControls)
        assertEquals(true, shiftAlarm.await())
        assertEquals("Unsaved alarm" to 8, store.uiState.value.alarmDraft?.let { it.label to it.hour })
        val alarmOptions = alarmControls + setOf("Weekdays", "Vibrate")
        rendered(alarmOptions + "AM")
        val period = request("AM")
        rendered(alarmOptions + "AM")
        testScheduler.runCurrent()
        assertFalse(period.isCompleted)
        rendered(alarmOptions + "PM")
        assertEquals(true, period.await())
        assertEquals(20, store.uiState.value.alarmDraft?.hour)
        val weekdays = request("Weekdays")
        rendered(alarmOptions + "PM")
        assertEquals(true, weekdays.await())
        assertEquals(AlarmScheduleCalculator.MASK_WEEKDAYS, store.uiState.value.alarmDraft?.daysMask)
        val vibrate = request("Vibrate")
        rendered(alarmOptions + "PM")
        assertEquals(true, vibrate.await())
        assertEquals(false, store.uiState.value.alarmDraft?.vibrate)
        val days = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
            .map { "Repeat on $it" }
        assertFalse(offer().targets.any { it.label in days })
        val allOptions = alarmOptions + days + setOf(
            "PM", "Decrease hour", "Increase minute", "Decrease minute", "Weekends", "Every day", "One-time",
        )
        rendered(allOptions)
        assertEquals(allOptions - "Save alarm", offer().targets.map { it.label }.toSet())
        for ((index, day) in days.withIndex()) {
            val before = requireNotNull(store.uiState.value.alarmDraft)
            val checked = before.daysMask and (1 shl index) != 0
            assertEquals(if (checked) "toggle-on" else "toggle-off", offer().targets.single { it.label == day }.role)
            val toggle = request(day)
            rendered(allOptions - day)
            testScheduler.runCurrent()
            assertFalse(toggle.isCompleted)
            rendered(allOptions)
            assertEquals(true, toggle.await())
            assertEquals(before.copy(daysMask = before.daysMask xor (1 shl index)), store.uiState.value.alarmDraft)
            assertEquals(if (checked) "toggle-off" else "toggle-on", offer().targets.single { it.label == day }.role)
        }
        val lower = allOptions + setOf(SNOOZE_DURATION_LABEL, MUTE_SOUND_LABEL)
        val beforePicker = requireNotNull(store.uiState.value.alarmDraft)
        rendered(lower)
        assertEquals("toggle-off", offer().targets.single { it.label == VIBRATE_LABEL }.role)
        val open = request(SNOOZE_DURATION_LABEL)
        rendered(lower)
        testScheduler.runCurrent()
        assertFalse(open.isCompleted)
        val menu = setOf(CLOSE_SNOOZE_LABEL, "5m", "10m", "15m", "20m")
        rendered(lower + menu)
        assertEquals(true, open.await())
        assertEquals("clock-snooze", offer().layer)
        assertEquals(menu, offer().targets.map { it.label }.toSet())
        assertEquals("10m", offer().targets.single { it.role == "selected" }.label)
        val oldMinute = offer().targets.single { it.label == "15m" }.id
        val picker = requireNotNull(store.uiState.value.alarmDraft?.snoozeVisit)
        assertFalse(store.finishSnooze(picker, 12))
        assertNull(store.saveAlarmDraft(beforePicker.visit))
        val dismiss = request(CLOSE_SNOOZE_LABEL)
        rendered(lower)
        assertEquals(true, dismiss.await())
        assertEquals(beforePicker, store.uiState.value.alarmDraft)
        val reopen = request(SNOOZE_DURATION_LABEL)
        rendered(menu)
        assertEquals(true, reopen.await())
        assertFalse(store.finishSnooze(picker, 15))
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), oldMinute, ScreenInput.Press))
        val choose = request("15m")
        rendered(lower - SNOOZE_DURATION_LABEL)
        testScheduler.runCurrent()
        assertFalse(choose.isCompleted)
        rendered(lower)
        assertEquals(true, choose.await())
        assertEquals(beforePicker.copy(snoozeMinutes = 15), store.uiState.value.alarmDraft)
        val mute = request(MUTE_SOUND_LABEL)
        rendered(lower)
        testScheduler.runCurrent()
        assertFalse(mute.isCompleted)
        rendered(lower - MUTE_SOUND_LABEL + SELECT_SOUND_LABEL)
        assertEquals(true, mute.await())
        assertEquals(beforePicker.copy(snoozeMinutes = 15, ringtoneUri = "silent", ringtoneTitle = "Silent"),
            store.uiState.value.alarmDraft)
        assertFalse(offer().targets.any { it.label == MUTE_SOUND_LABEL || it.label == SELECT_SOUND_LABEL })
        assertTrue(persistence.loadAlarms().isEmpty())
        rendered(alarmOptions + "PM")
        val oldDiscard = offer().targets.single { it.label == CANCEL_ALARM_LABEL }.id
        val draft = requireNotNull(store.uiState.value.alarmDraft)
        store.updateAlarmDraftLabel(draft.visit, "Intervening text")
        store.updateAlarmDraftLabel(draft.visit, draft.label)
        rendered(alarmOptions + "PM")
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), oldDiscard, ScreenInput.Press))
        val closeAlarm = request(CANCEL_ALARM_LABEL)
        rendered(tabs + NEW_ALARM_LABEL)
        assertEquals(true, closeAlarm.await())
        assertTrue(scheduler.scheduledAlarms.isEmpty())

        val saved = AlarmRecord("private-alarm", 9, 45, label = "Private label", enabled = false)
        val earlier = AlarmRecord("earlier", 8, 30, label = "Other alarm", enabled = false)
        persistence.upsertAlarm(saved)
        persistence.upsertAlarm(earlier)
        store.reloadFromPersistence()
        val firstAlarm = "Edit alarm in row 1"
        val secondAlarm = "Edit alarm in row 2"
        val alarmRows = tabs + NEW_ALARM_LABEL + firstAlarm + secondAlarm
        rendered(alarmRows + setOf("Edit alarm", "Delete", "Enable alarm"))
        assertEquals(alarmRows, offer().targets.map { it.label }.toSet())
        val coveredAlarm = offer().targets.single { it.label == secondAlarm }.id
        rendered(alarmRows - secondAlarm)
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), coveredAlarm, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == secondAlarm })
        rendered(tabs + secondAlarm)
        val beforeReorder = offer().targets.single { it.label == secondAlarm }.id
        persistence.upsertAlarm(earlier.copy(hour = 11))
        store.reloadFromPersistence()
        persistence.upsertAlarm(earlier)
        store.reloadFromPersistence()
        rendered(tabs + secondAlarm)
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), beforeReorder, ScreenInput.Press))
        assertNull(store.uiState.value.alarmDraft)
        val openSecond = request(secondAlarm)
        rendered(alarmOptions - CANCEL_ALARM_LABEL)
        testScheduler.runCurrent()
        assertFalse(openSecond.isCompleted)
        rendered(alarmOptions)
        assertEquals(true, openSecond.await())
        assertEquals(saved, store.uiState.value.alarmDraft?.original)
        val relabel = request(ALARM_LABEL_FIELD, ScreenInput.Fill("Draft only"))
        rendered(alarmOptions)
        assertEquals(true, relabel.await())
        assertEquals("Draft only", store.uiState.value.alarmDraft?.label)
        val discard = request(CANCEL_ALARM_LABEL)
        rendered(alarmRows)
        assertEquals(true, discard.await())
        assertNull(store.uiState.value.alarmDraft)
        assertEquals(listOf(saved, earlier), persistence.loadAlarms())
        assertTrue(scheduler.scheduledAlarms.isEmpty())

        // spec/app/clock/alarms.md, "Story: Manage my alarms"
        suspend fun exerciseAlarmOptions() {
            val secondOptions = "Alarm options in row 2"
            val rows = alarmRows + "Alarm options in row 1" + secondOptions
            rendered(rows - secondAlarm)
            assertFalse(offer().targets.any { it.label == secondOptions })
            rendered(rows)
            val clipped = offer().targets.single { it.label == secondOptions }.id
            rendered(rows - secondOptions)
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), clipped, ScreenInput.Press))
            rendered(rows)
            val open = request(secondOptions)
            val menu = requireNotNull(store.uiState.value.alarmOptions)
            val popup = rows + menu.marker + setOf("Edit", "Dismiss missed alarm", "Delete")
            for (missing in listOf(secondAlarm, secondOptions, menu.marker, "Edit")) {
                rendered(popup - missing)
                assertNull(actions.offer(caller, frames.current(store.uiState.value)))
                testScheduler.runCurrent()
                assertFalse(open.isCompleted)
            }
            rendered(popup)
            assertEquals(true, open.await())
            val options = offer()
            assertEquals("clock-alarm-options", options.layer)
            val edit = options.targets.single()
            assertEquals("Edit", edit.label)
            assertTrue(store.closeAlarmOptions(menu))
            rendered(rows)
            val reopen = request(secondOptions)
            val current = requireNotNull(store.uiState.value.alarmOptions)
            assertFalse(store.closeAlarmOptions(menu))
            rendered(popup)
            assertNull(actions.offer(caller, frames.current(store.uiState.value)))
            rendered(popup - menu.marker + current.marker)
            assertEquals(true, reopen.await())
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), edit.id, ScreenInput.Press))
            val draft = request("Edit")
            rendered(alarmOptions - CANCEL_ALARM_LABEL)
            testScheduler.runCurrent()
            assertFalse(draft.isCompleted)
            rendered(alarmOptions)
            assertEquals(true, draft.await())
            assertEquals(saved, store.uiState.value.alarmDraft?.original)
            val label = request(ALARM_LABEL_FIELD, ScreenInput.Fill("Unsaved"))
            rendered(alarmOptions)
            assertEquals(true, label.await())
            assertEquals("Unsaved", store.uiState.value.alarmDraft?.label)
            val cancel = request(CANCEL_ALARM_LABEL)
            rendered(rows)
            assertEquals(true, cancel.await())
            assertEquals(listOf(saved, earlier), persistence.loadAlarms())
            assertTrue(scheduler.scheduledAlarms.isEmpty())
            val reordered = request(secondOptions)
            persistence.upsertAlarm(earlier.copy(hour = 11))
            store.reloadFromPersistence()
            rendered(rows)
            assertNull(reordered.await())
            assertEquals("clock-alarms", offer().layer)
            assertNull(store.uiState.value.alarmDraft)
        }
        exerciseAlarmOptions()
        persistence.deleteAlarm(earlier.id)
        store.reloadFromPersistence()
        rendered(tabs + "Edit alarm" + "Alarm options" + firstAlarm)
        assertEquals(tabs + "Edit alarm" + "Alarm options", offer().targets.map { it.label }.toSet())
        val openSaved = request("Edit alarm")
        rendered(alarmOptions + "AM")
        assertEquals(true, openSaved.await())
        val edit = requireNotNull(store.uiState.value.alarmDraft).visit
        assertEquals("clock-edit-alarm", offer().layer)
        val repeatEdit = request("Weekdays")
        val editDays = alarmOptions + "AM" + days
        rendered(editDays)
        assertEquals(true, repeatEdit.await())
        val staleDay = offer().targets.single { it.label == "Repeat on Tuesday" }.id
        store.toggleAlarmDraftDay(edit, AlarmScheduleCalculator.MASK_THU)
        rendered(editDays)
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), staleDay, ScreenInput.Press))
        val restoreThursday = request("Repeat on Thursday")
        rendered(editDays)
        assertEquals(true, restoreThursday.await())
        assertEquals(AlarmScheduleCalculator.MASK_WEEKDAYS, store.uiState.value.alarmDraft?.daysMask)
        val vibrateEdit = request("Vibrate")
        rendered(alarmOptions + "AM")
        assertEquals(true, vibrateEdit.await())
        assertEquals(saved, persistence.loadAlarms().single())
        val stalePeriod = offer().targets.single { it.label == "AM" }.id
        persistence.upsertAlarm(saved.copy(hour = 11))
        store.reloadFromPersistence()
        rendered(alarmOptions + "AM")
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), stalePeriod, ScreenInput.Press))
        assertNull(actions.offer(caller, frames.current(store.uiState.value)))
        assertEquals(9, store.uiState.value.alarmDraft?.hour)
        assertTrue(store.closeAlarmDraft(edit))
        rendered(tabs + NEW_ALARM_LABEL)
        assertTrue(scheduler.scheduledAlarms.isEmpty())

        val stopwatch = request(ClockTab.STOPWATCH.label)
        rendered(tabs)
        assertEquals(true, stopwatch.await())
        assertEquals(ClockTab.STOPWATCH, store.uiState.value.selectedTab)
        rendered(tabs + setOf("Start", "Lap"))
        assertFalse(offer().targets.any { it.label == "Lap" })
        val start = request("Start")
        val running = tabs + setOf("Pause", "Lap")
        rendered(running)
        assertEquals(true, start.await())
        val stillRunning = offer()
        elapsed += 500
        store.tick()
        rendered(running)
        assertEquals(stillRunning, offer())
        val lap = request("Lap")
        rendered(running)
        testScheduler.runCurrent()
        assertFalse(lap.isCompleted)
        rendered(running + "Lap 1")
        assertEquals(true, lap.await())
        assertEquals(500L, store.uiState.value.stopwatch.laps.single().totalElapsedMs)
        val pause = request("Pause")
        rendered(tabs + setOf("Resume", "Reset"))
        assertEquals(true, pause.await())
        assertFalse(offer().targets.any { it.label == "Reset" || it.label == "Lap" })
        val resume = request("Resume")
        rendered(running)
        assertEquals(true, resume.await())
        suspend fun exerciseTimerControls() {
            val showTimers = request(ClockTab.TIMER.label)
            rendered(tabs + NEW_TIMER_LABEL + setOf("timer-preset:1m", "timer-preset:10m", "5m"))
            assertEquals(true, showTimers.await())
            assertFalse(offer().targets.any { it.label == TIMER_LABEL_FIELD })
            assertEquals(listOf("1m", "10m"), offer().targets.filter { it.role == "option" }.map { it.label })
            assertEquals(false, request("1m").await())
            assertEquals(false, request("10m", ScreenInput.Fill("Start")).await())
            assertTrue(store.uiState.value.timers.isEmpty())
            rendered(tabs + NEW_TIMER_LABEL)
            assertFalse(offer().targets.any { it.role == "option" })
            val showTimerDraft = request(NEW_TIMER_LABEL)
            val timerControls = setOf(TIMER_LABEL_FIELD, BACK_TO_TIMERS_LABEL, "Increase Seconds", START_TIMER_LABEL)
            rendered(timerControls)
            assertEquals(true, showTimerDraft.await())
            assertEquals("clock-new-timer", offer().layer)
            assertFalse(offer().targets.any { it.label == START_TIMER_LABEL })
            val fillTimer = request(TIMER_LABEL_FIELD, ScreenInput.Fill("Unsaved timer"))
            rendered(timerControls)
            assertEquals(true, fillTimer.await())
            val oldSeconds = offer().targets.single { it.label == "Increase Seconds" }.id
            mounts = mounts + ("Increase Seconds" to Any())
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), oldSeconds, ScreenInput.Press))
            rendered(timerControls)
            val addSeconds = request("Increase Seconds")
            rendered(timerControls)
            assertEquals(true, addSeconds.await())
            val closeTimer = request(BACK_TO_TIMERS_LABEL)
            rendered(tabs + NEW_TIMER_LABEL)
            assertEquals(true, closeTimer.await())
            assertEquals("Unsaved timer" to 5, store.uiState.value.let { it.timerCreatorLabel to it.timerCreatorSeconds })
            assertTrue(scheduler.scheduledTimers.isEmpty())

            val firstTimer = TimerRecord("private-a", "First timer", 60_000L, 60_000L, now + 60_000L, TimerStatus.RUNNING, now)
            val secondTimer = TimerRecord("private-b", "Second timer", 30_000L, 30_000L, now + 30_000L, TimerStatus.RUNNING, now - 1)
            val idle = TimerRecord("idle", "Idle timer", 30_000L, 30_000L)
            persistence.upsertTimer(firstTimer)
            persistence.upsertTimer(secondTimer)
            persistence.upsertTimer(idle)
            store.reloadFromPersistence()
            val pauseFirst = "Pause timer in row 1"
            val pauseSecond = "Pause timer in row 2"
            val firstCard = requireNotNull(store.uiState.value.overview.timerRow(0)).cardKey
            val secondCard = requireNotNull(store.uiState.value.overview.timerRow(1)).cardKey
            val timers = tabs + firstCard + secondCard + pauseFirst + pauseSecond
            rendered(timers + setOf("Start", "Resume", "Pause", "Delete timer", "Reset", "+1:00"))
            assertEquals(tabs + pauseFirst + pauseSecond, offer().targets.map { it.label }.toSet())
            val clipped = offer().targets.single { it.label == pauseSecond }.id
            rendered(timers - secondCard)
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), clipped, ScreenInput.Press))
            assertEquals(tabs + pauseFirst, offer().targets.map { it.label }.toSet())
            val onlySecond = tabs + secondCard + pauseSecond
            rendered(onlySecond)
            val beforeTimerChange = offer().targets.single { it.label == pauseSecond }.id
            persistence.upsertTimer(firstTimer.copy(endEpochMs = now + 59_000L))
            store.reloadFromPersistence()
            persistence.upsertTimer(firstTimer)
            store.reloadFromPersistence()
            rendered(onlySecond)
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), beforeTimerChange, ScreenInput.Press))
            val beforeTick = offer()
            now += 5_250L
            store.tick()
            rendered(onlySecond)
            assertEquals(beforeTick, offer())
            val pauseTimer = request(pauseSecond)
            rendered(tabs + firstCard + "Resume")
            testScheduler.runCurrent()
            assertFalse(pauseTimer.isCompleted)
            val paused = secondTimer.copy(remainingMs = 24_750L, endEpochMs = 0L, status = TimerStatus.PAUSED)
            val mixed = tabs + firstCard + secondCard + "Pause" + "Resume"
            rendered(mixed)
            assertEquals(true, pauseTimer.await())
            assertEquals(listOf(firstTimer, paused, idle), persistence.loadTimers())
            assertEquals(listOf(secondTimer.id), scheduler.canceledTimerIds)
            val staleResume = offer().targets.single { it.label == "Resume" }.id
            persistence.upsertTimer(paused.copy(remainingMs = 24_000L))
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), staleResume, ScreenInput.Press))
            assertTrue(scheduler.scheduledTimers.isEmpty())
            persistence.upsertTimer(paused)
            now += 2_000L
            val resumeTimer = request("Resume")
            rendered(timers - pauseSecond)
            testScheduler.runCurrent()
            assertFalse(resumeTimer.isCompleted)
            now += 250L
            store.tick()
            rendered(timers)
            assertEquals(true, resumeTimer.await())
            val resumed = secondTimer.copy(remainingMs = 24_750L, endEpochMs = now + 24_500L)
            assertEquals(listOf(firstTimer, resumed, idle), persistence.loadTimers())
            assertEquals(resumed, scheduler.scheduledTimers.single())
            val expiring = offer().targets.single { it.label == pauseSecond }.id
            now = resumed.endEpochMs
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), expiring, ScreenInput.Press))
            assertNull(actions.offer(caller, frames.current(store.uiState.value)))
            assertEquals(listOf(secondTimer.id), scheduler.canceledTimerIds)
            store.tick()
            rendered(timers)
            assertNull(actions.offer(caller, frames.current(store.uiState.value)))
            for (timer in persistence.loadTimers()) persistence.deleteTimer(timer.id)
            store.reloadFromPersistence()
            rendered(tabs + NEW_TIMER_LABEL)
        }
        exerciseTimerControls()

        val showWorld = request(ClockTab.WORLD.label)
        rendered(tabs + ADD_CITY_LABEL)
        assertEquals(true, showWorld.await())
        val openWorldSearch = request(ADD_CITY_LABEL)
        val cityControls = setOf(SEARCH_CITY_LABEL, CLOSE_CITY_PICKER_LABEL)
        rendered(cityControls)
        assertEquals(true, openWorldSearch.await())
        assertEquals("clock-add-city", offer().layer)
        val catalog = requireNotNull(store.uiState.value.cityPicker).results().take(24)
        rendered(tabs + cityControls + catalog.map { it.label })
        val lateResult = offer().targets.single { it.label == "Add city in result position 24" }
        val search = request(SEARCH_CITY_LABEL, ScreenInput.Fill("Tokyo"))
        rendered(cityControls)
        assertEquals(true, search.await())
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), lateResult.id, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == CLEAR_SEARCH_LABEL })
        rendered(cityControls + CLEAR_SEARCH_LABEL)
        val clear = request(CLEAR_SEARCH_LABEL)
        rendered(cityControls)
        assertEquals(true, clear.await())
        assertEquals("", store.uiState.value.citySearchQuery)
        val staleClose = offer().targets.single { it.label == CLOSE_CITY_PICKER_LABEL }.id
        frames.clear()
        assertNull(actions.offer(caller, frames.current(store.uiState.value)))
        rendered(cityControls)
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), staleClose, ScreenInput.Press))
        assertTrue(store.uiState.value.showAddCitySheet)
        val closeCitySearch = request(CLOSE_CITY_PICKER_LABEL)
        rendered(tabs + ADD_CITY_LABEL)
        assertEquals(true, closeCitySearch.await())
        assertEquals(emptyList<WorldCityRecord>(), store.uiState.value.worldCities)

        // spec/app/clock/world.md, "Adding a city appends it once while under the limit"
        val firstCity = "Add city in result position 1"
        val secondCity = "Add city in result position 2"
        val results = tabs + cityControls + CLEAR_SEARCH_LABEL + firstCity + secondCity
        suspend fun findIndia() {
            val picker = request(ADD_CITY_LABEL)
            rendered(tabs + cityControls)
            assertEquals(true, picker.await())
            val find = request(SEARCH_CITY_LABEL, ScreenInput.Fill("India"))
            rendered(results - SEARCH_CITY_LABEL)
            assertFalse(offer().targets.any { it.label == firstCity || it.label == secondCity })
            rendered(results)
            assertEquals(true, find.await())
        }
        findIndia()
        val coveredCity = offer().targets.single { it.label == secondCity }.id
        rendered(results - secondCity)
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), coveredCity, ScreenInput.Press))
        assertFalse(offer().targets.any { it.label == secondCity })
        assertTrue(offer().targets.any { it.label == firstCity })
        rendered(results)
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), coveredCity, ScreenInput.Press))
        assertTrue(store.uiState.value.worldCities.isEmpty())
        val oldQuery = offer().targets.single { it.label == firstCity }.id
        store.updateCitySearch("Japan")
        store.updateCitySearch("India")
        rendered(results)
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), oldQuery, ScreenInput.Press))
        val oldPins = offer().targets.single { it.label == firstCity }.id
        persistence.upsertWorldCity(WorldCityRecord("remote", "Tokyo", "Japan", "Asia/Tokyo"))
        store.reloadFromPersistence()
        persistence.deleteWorldCity("remote")
        store.reloadFromPersistence()
        rendered(results)
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), oldPins, ScreenInput.Press))
        val oldRow = offer().targets.single { it.label == firstCity }.id
        mounts = mounts + (firstCity to Any())
        assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), oldRow, ScreenInput.Press))
        assertTrue(store.uiState.value.worldCities.isEmpty())
        rendered(results)
        val addMumbai = request(firstCity)
        val mumbai = store.uiState.value.worldCities.single()
        rendered(tabs + ADD_CITY_LABEL + "world-card:another")
        testScheduler.runCurrent()
        assertFalse(addMumbai.isCompleted)
        rendered(tabs + ADD_CITY_LABEL + mumbai.cardKey)
        assertEquals(true, addMumbai.await())
        assertEquals("Mumbai", mumbai.city)
        assertFalse(store.uiState.value.showAddCitySheet)
        assertEquals("", store.uiState.value.citySearchQuery)
        findIndia()
        assertFalse(offer().targets.any { it.label == firstCity })
        val addBengaluru = request(secondCity)
        val bengaluru = store.uiState.value.worldCities.last()
        rendered(tabs + ADD_CITY_LABEL + mumbai.cardKey + bengaluru.cardKey)
        assertEquals(true, addBengaluru.await())
        assertEquals(listOf("Mumbai", "Bengaluru"), persistence.loadWorldCities().map { it.city })

        // spec/app/clock/world.md, "Moving a city places it immediately before or after another pinned city without changing the set of cities"
        suspend fun exerciseCityOptions() {
            val firstOptions = "City options in position 1"
            val secondOptions = "City options in position 2"
            val pinned = tabs + ADD_CITY_LABEL + mumbai.cardKey + bengaluru.cardKey + firstOptions + secondOptions
            rendered(pinned - mumbai.cardKey - secondOptions)
            assertEquals(tabs + ADD_CITY_LABEL, offer().targets.map { it.label }.toSet())
            rendered(pinned - mumbai.cardKey)
            assertEquals(tabs + ADD_CITY_LABEL + secondOptions, offer().targets.map { it.label }.toSet())
            val clipped = offer().targets.single { it.label == secondOptions }.id
            rendered(pinned - bengaluru.cardKey)
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), clipped, ScreenInput.Press))

            rendered(pinned)
            val open = request(secondOptions)
            val menu = requireNotNull(store.uiState.value.cityOptions)
            assertEquals(bengaluru, menu.city)
            rendered(pinned)
            assertNull(actions.offer(caller, frames.current(store.uiState.value)))
            rendered(pinned - bengaluru.cardKey + menu.marker)
            testScheduler.runCurrent()
            assertFalse(open.isCompleted)
            rendered(pinned + menu.marker + "Remove")
            assertEquals(true, open.await())
            val options = offer()
            assertEquals("clock-city-options", options.layer)
            val heading = options.targets.single()
            assertEquals("heading" to "City options", heading.role to heading.label)
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), heading.id, ScreenInput.Press))
            store.closeCityOptions(menu)

            rendered(pinned)
            val reopen = request(secondOptions)
            val secondVisit = requireNotNull(store.uiState.value.cityOptions)
            store.closeCityOptions(menu)
            rendered(pinned + menu.marker)
            testScheduler.runCurrent()
            assertFalse(reopen.isCompleted)
            assertEquals(secondVisit, store.uiState.value.cityOptions)
            persistence.deleteWorldCity(mumbai.id)
            store.reloadFromPersistence()
            rendered(tabs + ADD_CITY_LABEL + bengaluru.cardKey + firstOptions)
            assertNull(reopen.await())
            assertNull(store.uiState.value.cityOptions)
            val reordered = offer().targets.single { it.label == firstOptions }.id
            persistence.upsertWorldCity(mumbai)
            store.reloadFromPersistence()
            rendered(pinned)
            assertEquals(false, actions.perform(caller, frames.current(store.uiState.value), reordered, ScreenInput.Press))
            assertNull(store.uiState.value.cityOptions)

            for (city in WorldClockCatalog.allCities) {
                if (store.uiState.value.worldCities.size == MAX_WORLD_CITIES) break
                store.addWorldCity(city.city, city.region, city.timeZoneId)
            }
            val all = store.uiState.value.worldCities
            val visible = tabs + ADD_CITY_LABEL + all.map { it.cardKey } + all.indices.map { "City options in position ${it + 1}" }
            rendered(visible)
            val openLast = request("City options in position 24")
            val last = requireNotNull(store.uiState.value.cityOptions)
            rendered(visible + last.marker)
            assertEquals(true, openLast.await())
            assertEquals(all.last(), last.city)
            store.closeCityOptions(last)
        }
        exerciseCityOptions()

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openTimer = VerifiedAgentOpen(
            uri = "alpha://clock/timer?seconds=90&label=Tea",
            claimId = "clk-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(ClockAgentOpenHandler.apply(store, openTimer))
        assertEquals(ClockTab.TIMER, store.uiState.value.selectedTab)
        assertEquals(1, store.uiState.value.timers.size)
        assertEquals(90_000L, store.uiState.value.timers.single().durationMs)
        assertEquals(true to null, replies.last())

        val ctx = ClockContextBuilder.fromState(store.uiState.value)
        assertEquals("clock", ctx.view)
        assertEquals("timer", ctx.screen)
        assertTrue(ctx.summary.contains("1 running timer"))
    }

    @Test
    fun oneShotAlarmDisablesOnDismissAndRingtoneVibratePersist() {
        val nowMs = LocalDateTime.of(2026, 12, 8, 22, 0).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val store = ClockStore(
            persistence = persistence,
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
        )

        val visit = store.openNewAlarmDraft(hour = 6, minute = 0)
        assertTrue(store.updateAlarmDraftRingtone(visit, "content://media/internal/audio/media/7", "Radar"))
        assertTrue(store.updateAlarmDraftVibrate(visit, false))
        val saved = requireNotNull(store.saveAlarmDraft(visit))
        assertEquals("Radar", saved.ringtoneTitle)
        assertFalse(saved.vibrate)

        assertTrue(store.triggerAlarmRinging(saved.id))
        assertTrue(store.dismissAlarm(saved.id))
        val afterDismiss = store.uiState.value.alarms.single()
        assertFalse(afterDismiss.enabled)
        assertFalse(afterDismiss.isRinging)
        assertTrue(scheduler.canceledAlarmIds.contains(saved.id))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun alarmEditorContextDoesNotRevealDraftValues() {
        val saved = AlarmRecord("private", 6, 40, label = "Private appointment", nextTriggerEpochMs = 1_800_000_000_000L)
        val other = AlarmRecord("other", 9, 15, label = "Other appointment", nextTriggerEpochMs = 1_800_009_300_000L)
        assertEquals(
            ClockContextBuilder.fromState(ClockUiState(alarms = listOf(saved))),
            ClockContextBuilder.fromState(ClockUiState(alarms = listOf(other))),
        )
        val draft = AlarmDraft(visit = 1L, hour = 6, minute = 40, label = "Private appointment")
        val context = ClockContextBuilder.fromState(ClockUiState(alarmDraft = draft))
        assertEquals("alarm_editor", context.screen)
        assertEquals("Editing alarm", context.summary)
        assertTrue(context.metadata.isEmpty())
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun ringingContextWithholdsAlarmAndTimerDetails() {
        val alarm = AlarmRecord("alarm-id", 7, 0, label = "Private appointment", isRinging = true)
        val timer = TimerRecord("timer-id", label = "Private reminder", durationMs = 90_000L,
            remainingMs = 0L, status = TimerStatus.RINGING)
        for (state in listOf(ClockUiState(alarms = listOf(alarm)), ClockUiState(timers = listOf(timer)))) {
            val context = ClockContextBuilder.fromState(state)
            assertEquals("ringing_alert", context.screen)
            assertTrue(context.sensitive)
            assertNull(context.focusedEntityId)
            assertTrue(context.summary.isEmpty())
            assertTrue(context.metadata.isEmpty())
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun openingAnAlarmOverATimerDraftReturnsToTheSameEditorAfterTheRing() {
        val now = 1_800_000_000_000L
        for (posted in listOf(false, true)) {
            val disk = InMemoryClockPersistence()
            val alarm = AlarmRecord("wake", 7, 15, nextTriggerEpochMs = now)
            disk.upsertAlarm(alarm)
            val store = ClockStore(disk, wallClockMs = { now })
            store.selectTab(ClockTab.TIMER)
            val visit = store.openTimerCreator()
            store.updateTimerCreator(minutes = 8, label = "Tea")
            val page = store.uiState.value.screenPage()
            if (posted) {
                disk.upsertAlarm(alarm.copy(isRinging = true))
                store.reloadFromPersistence()
                assertTrue(store.openRingingAlert(alarm.id, "ALARM", now))
            } else {
                assertTrue(store.triggerAlarmRinging(alarm.id))
            }
            assertNull(store.uiState.value.screenPage())
            val alert = requireNotNull(store.uiState.value.ringingAlert)
            if (posted) {
                assertTrue(store.respondToRing(alert, snooze = false))
            } else {
                store.applyParsedIntent(requireNotNull(ClockIntentParser.parse(ClockIntentParser.ACTION_SNOOZE_ALARM)))
            }
            assertEquals(ClockTab.TIMER, store.uiState.value.selectedTab)
            assertEquals(visit, store.uiState.value.timerCreatorVisit)
            assertEquals(page, store.uiState.value.screenPage())
            assertEquals(ClockTab.TIMER, ClockStore(disk, wallClockMs = { now }).uiState.value.selectedTab)
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun tappingASecondRingSelectsThatOccurrenceAndQueuesTheChosenTimerBehindAlarms() {
        val now = 1_800_000_000_000L
        val disk = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val first = AlarmRecord("first", 7, 0, isRinging = true, nextTriggerEpochMs = now - 2_000L)
        val second = first.copy(id = "second", minute = 1, nextTriggerEpochMs = now - 1_000L)
        val tea = TimerRecord("tea", durationMs = 30_000L, remainingMs = 0L,
            endEpochMs = now - 2_000L, status = TimerStatus.RINGING)
        val eggs = tea.copy(id = "eggs", endEpochMs = now - 1_000L)
        disk.upsertAlarm(first)
        disk.upsertAlarm(second)
        disk.upsertTimer(tea)
        disk.upsertTimer(eggs)
        val store = ClockStore(disk, scheduler, wallClockMs = { now })
        fun shown() = requireNotNull(store.uiState.value.ringingAlert)

        val initialAlarm = shown()
        assertEquals(first.id, initialAlarm.id)
        assertTrue(store.openRingingAlert(second.id, "ALARM", second.nextTriggerEpochMs))
        assertEquals(ClockTab.ALARMS, store.uiState.value.selectedTab)
        assertEquals(second.id, shown().id)
        assertFalse(store.respondToRing(initialAlarm, snooze = false))
        assertTrue(store.openRingingAlert(eggs.id, "TIMER", eggs.endEpochMs))
        store.reloadFromPersistence()
        assertEquals(ClockTab.TIMER, store.uiState.value.selectedTab)
        assertEquals(second.id, shown().id)
        assertTrue(store.uiState.value.isSelectedRing(eggs.id, "TIMER", eggs.endEpochMs))
        assertTrue(store.respondToRing(shown(), snooze = true))
        assertFalse(store.uiState.value.isSelectedRing(second.id, "ALARM", second.nextTriggerEpochMs))
        assertEquals(first.id, shown().id)
        assertTrue(store.respondToRing(shown(), snooze = false))
        assertEquals(listOf(second.id, first.id), scheduler.canceledAlarmIds)
        assertEquals(eggs.id, shown().id)
        assertTrue(store.respondToRing(shown(), snooze = true))
        assertEquals(listOf(eggs.id), scheduler.canceledTimerIds)
        assertEquals(now + 60_000L, scheduler.scheduledTimers.single().endEpochMs)
        assertEquals(tea.id, shown().id)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun oldNotificationsAndStaleButtonsCannotRedirectOrDismissALaterOccurrence() {
        val now = 1_800_000_000_000L
        val disk = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val tea = TimerRecord("tea", durationMs = 30_000L, remainingMs = 0L,
            endEpochMs = now - 2_000L, status = TimerStatus.RINGING)
        val eggs = tea.copy(id = "eggs")
        disk.upsertTimer(tea)
        disk.upsertTimer(eggs)
        val store = ClockStore(disk, scheduler, wallClockMs = { now })
        store.selectTab(ClockTab.WORLD)
        val before = store.uiState.value
        assertFalse(store.openRingingAlert(eggs.id, "ALARM", eggs.endEpochMs))
        assertFalse(store.openRingingAlert(eggs.id, null, eggs.endEpochMs))
        assertFalse(store.openRingingAlert(eggs.id, "TIMER", 0L))
        assertFalse(store.openRingingAlert(eggs.id, "TIMER", eggs.endEpochMs - 1L))
        assertEquals(before, store.uiState.value)
        assertTrue(store.openRingingAlert(eggs.id, "TIMER", eggs.endEpochMs))
        val old = requireNotNull(store.uiState.value.ringingAlert)
        val next = eggs.copy(endEpochMs = now)
        disk.upsertTimer(next)
        assertFalse(store.openRingingAlert(eggs.id, "TIMER", eggs.endEpochMs))
        assertFalse(store.respondToRing(old, snooze = false))
        assertEquals(tea.id, store.uiState.value.ringingAlert?.id)
        assertFalse(store.openRingingAlert(eggs.id, "TIMER", eggs.endEpochMs))
        assertTrue(store.openRingingAlert(next.id, "TIMER", next.endEpochMs))
        assertFalse(store.respondToRing(old, snooze = true))
        assertTrue(scheduler.canceledTimerIds.isEmpty())
        assertEquals(next, disk.loadTimers().single { it.id == next.id })
        assertTrue(store.respondToRing(store.uiState.value.ringingAlert, snooze = false))
        assertFalse(store.openRingingAlert(next.id, "TIMER", next.endEpochMs))
        assertEquals(tea.id, store.uiState.value.ringingAlert?.id)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun exactAlarmAccessRefreshesOnOpenAndReloadWithoutRequeryingOnTick() {
        var exactAllowed = false
        var checks = 0
        val scheduler = object : ClockAlertScheduler by NoOpClockAlertScheduler {
            override fun canScheduleExactAlarms(): Boolean {
                checks += 1
                return exactAllowed
            }
        }
        val store = ClockStore(InMemoryClockPersistence(), scheduler)
        assertFalse(store.uiState.value.canScheduleExactAlarms)
        assertEquals(1, checks)

        store.tick()
        assertFalse(store.uiState.value.canScheduleExactAlarms)
        assertEquals(1, checks)

        exactAllowed = true
        store.reloadFromPersistence()
        assertTrue(store.uiState.value.canScheduleExactAlarms)
        assertEquals(2, checks)
    }

    @Test
    fun coldLaunchSetTimerShowTimersAndAlphaTimerUriSwitchToAndPersistTimerTab() {
        var nowMs = 1_765_240_000_000L
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val store = ClockStore(
            persistence = persistence,
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
        )

        store.openNewAlarmDraft(hour = 8, minute = 0)
        val setTimer = requireNotNull(
            ClockIntentParser.parse(
                action = ClockIntentParser.ACTION_SET_TIMER,
                lengthSeconds = 300,
                message = "Tea",
                skipUi = false,
            ),
        )
        assertFalse(store.applyParsedIntent(setTimer))
        assertEquals(ClockTab.TIMER, store.uiState.value.selectedTab)
        assertNull(store.uiState.value.alarmDraft)
        assertEquals(1, store.uiState.value.timers.size)
        assertEquals("Tea", store.uiState.value.timers.single().label)
        assertEquals(300_000L, store.uiState.value.timers.single().durationMs)

        store.reloadFromPersistence()
        nowMs += 5_000L
        store.tick()
        assertEquals(ClockTab.TIMER, store.uiState.value.selectedTab)

        val recreatedAfterPermissionDialog = ClockStore(
            persistence = persistence,
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
        )
        assertEquals(ClockTab.TIMER, recreatedAfterPermissionDialog.uiState.value.selectedTab)
        assertEquals("Tea", recreatedAfterPermissionDialog.uiState.value.timers.single().label)

        recreatedAfterPermissionDialog.selectTab(ClockTab.ALARMS)
        recreatedAfterPermissionDialog.openAddCitySheet()
        val showTimers = requireNotNull(ClockIntentParser.parse(action = ClockIntentParser.ACTION_SHOW_TIMERS))
        assertEquals(ParsedClockIntent.ShowTimers, showTimers)
        assertFalse(recreatedAfterPermissionDialog.applyParsedIntent(showTimers))
        assertEquals(ClockTab.TIMER, recreatedAfterPermissionDialog.uiState.value.selectedTab)
        assertFalse(recreatedAfterPermissionDialog.uiState.value.showAddCitySheet)

        recreatedAfterPermissionDialog.selectTab(ClockTab.ALARMS)
        val setTimerNoLength = requireNotNull(
            ClockIntentParser.parse(
                action = ClockIntentParser.ACTION_SET_TIMER,
                message = "Pasta",
            ),
        )
        assertFalse(recreatedAfterPermissionDialog.applyParsedIntent(setTimerNoLength))
        assertEquals(ClockTab.TIMER, recreatedAfterPermissionDialog.uiState.value.selectedTab)
        assertEquals("Pasta", recreatedAfterPermissionDialog.uiState.value.timerCreatorLabel)
        assertTrue(recreatedAfterPermissionDialog.uiState.value.screenPage() is ClockScreenPage.TimerDraft)
        assertEquals(1, recreatedAfterPermissionDialog.uiState.value.timers.size)

        val skipUiTimer = requireNotNull(
            ClockIntentParser.parse(
                action = ClockIntentParser.ACTION_SET_TIMER,
                lengthSeconds = 45,
                message = "Quick",
                skipUi = true,
            ),
        )
        assertTrue(recreatedAfterPermissionDialog.applyParsedIntent(skipUiTimer))
        assertEquals(ClockTab.TIMER, recreatedAfterPermissionDialog.uiState.value.selectedTab)
        assertEquals(2, recreatedAfterPermissionDialog.uiState.value.timers.size)

        recreatedAfterPermissionDialog.selectTab(ClockTab.ALARMS)
        val viewTimer = requireNotNull(
            ClockIntentParser.parse(
                action = ClockIntentParser.ACTION_VIEW,
                dataUri = "alpha://clock/timer?seconds=60&label=Untrusted",
            ),
        )
        assertEquals(ParsedClockIntent.ShowTab(ClockTab.TIMER), viewTimer)
        assertFalse(recreatedAfterPermissionDialog.applyParsedIntent(viewTimer))
        assertEquals(ClockTab.TIMER, recreatedAfterPermissionDialog.uiState.value.selectedTab)
        assertEquals(2, recreatedAfterPermissionDialog.uiState.value.timers.size)

        assertEquals(
            ParsedClockIntent.ShowTab(ClockTab.TIMER),
            ClockIntentParser.parse(action = ClockIntentParser.ACTION_VIEW, dataUri = "alpha://clock/timers"),
        )
        assertEquals(
            ParsedClockIntent.ShowTab(ClockTab.TIMER),
            ClockIntentParser.parse(action = ClockIntentParser.ACTION_VIEW, dataUri = "alpha://clock?tab=timer"),
        )
        assertNull(
            ClockIntentParser.parse(
                action = "ai.alphacompute.action.AGENT_OPEN",
                dataUri = "alpha://clock/timers",
            ),
        )
        assertNull(ClockIntentParser.parse(action = ClockIntentParser.ACTION_VIEW, dataUri = "alpha://clock/unknown"))
        assertNull(ClockIntentParser.parse(action = ClockIntentParser.ACTION_VIEW, dataUri = "alpha://clock/timer/unknown"))
        assertNull(ClockIntentParser.parse(action = ClockIntentParser.ACTION_VIEW, dataUri = "alpha://notes/timer"))
    }

    // spec/app/clock/index.md, "Switching tabs happens when no sheet is open"
    @Test
    fun signedTabHandoffLeavesTheDeviceEditorInPlaceUntilItsOwnerClosesIt() {
        val device = ClockStore(persistence = InMemoryClockPersistence())
        val account = ClockStore(persistence = InMemoryClockPersistence())
        val replies = mutableListOf<Pair<Boolean, String?>>()
        fun openTimers(route: String = "timers", target: () -> ClockStore?): Boolean {
            val ticket = replies.size + 1
            val request = VerifiedAgentOpen(
                uri = "alpha://clock/$route",
                claimId = "clock-$ticket",
                ticket = ticket,
                nonce = "n-$ticket",
                payload = null,
                replySink = AgentOpenReplySink { _, switched, _, error -> replies += switched to error },
            )
            return ClockAgentOpenHandler.apply(device, request, target)
        }
        fun expectRefusal() {
            val before = device.uiState.value
            val count = replies.size
            assertFalse(openTimers { error("An open editor must block the storage switch") })
            assertEquals(listOf(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED), replies.drop(count))
            assertEquals(before, device.uiState.value)
        }

        val alarm = device.openNewAlarmDraft()
        assertTrue(device.updateAlarmDraftLabel(alarm, "Local"))
        expectRefusal()
        assertTrue(device.closeAlarmDraft(alarm))
        device.selectTab(ClockTab.TIMER)
        device.openTimerCreator()
        device.updateTimerCreator(minutes = 12, label = "Tea")
        expectRefusal()
        device.closeTimerCreator()
        device.selectTab(ClockTab.WORLD)
        device.openAddCitySheet()
        device.updateCitySearch("Mumbai")
        expectRefusal()
        device.closeAddCitySheet()

        for (route in listOf(
            "timer/unknown?seconds=10",
            "unknown", "new_alarm?hour=24", "set_alarm?hour=7&minute=60", "set_alarm?minute=1",
            "timers?seconds=-1", "timers?seconds=1.5", "timer?length=86401", "stopwatch?action=unknown",
            "world?city=", "world?city=Atlantis", "world?q=India", "world?city=Asia%2FKolkata", "world?city=Tok",
        )) {
            assertFalse(openTimers(route) { error("Invalid route selected account storage: $route") })
            assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, replies.last())
        }
        assertFalse(openTimers { null })
        assertEquals(false to AlphaAgentOpenContract.FAIL_NOT_READY, replies.last())
        assertTrue(openTimers { account })
        assertEquals(true to null, replies.last())
        assertEquals(ClockTab.TIMER, account.uiState.value.selectedTab)
        assertEquals("", account.uiState.value.timerCreatorLabel)
        assertEquals(ClockTab.WORLD, device.uiState.value.selectedTab)
    }

    @Test
    fun agentOpenClockTimersPersistsTimerTabAcrossReloadAndSecondaryLaunch() {
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(
            persistence = persistence,
            zoneProvider = { ZoneId.of("UTC") },
        )
        val replies = mutableListOf<Pair<Boolean, String?>>()

        val openTimers = VerifiedAgentOpen(
            uri = "alpha://clock/timers",
            claimId = "clk-timers-1",
            ticket = 2,
            nonce = "n-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(ClockAgentOpenHandler.apply(store, openTimers))
        assertEquals(ClockTab.TIMER, store.uiState.value.selectedTab)
        assertEquals(true to null, replies.last())

        store.reloadFromPersistence()
        assertEquals(ClockTab.TIMER, store.uiState.value.selectedTab)

        val secondaryStore = ClockStore(
            persistence = persistence,
            zoneProvider = { ZoneId.of("UTC") },
        )
        assertEquals(ClockTab.TIMER, secondaryStore.uiState.value.selectedTab)

        secondaryStore.selectTab(ClockTab.ALARMS)
        val openQueryTab = VerifiedAgentOpen(
            uri = "alpha://clock?tab=timer",
            claimId = "clk-timers-2",
            ticket = 3,
            nonce = "n-3",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(ClockAgentOpenHandler.apply(secondaryStore, openQueryTab))
        assertEquals(ClockTab.TIMER, secondaryStore.uiState.value.selectedTab)
        assertEquals(true to null, replies.last())

        val openRootClockPayload = VerifiedAgentOpen(
            uri = "alpha://clock/",
            claimId = "clk-root-1",
            ticket = 4,
            nonce = "n-4",
            payload = """{"view":"Clock"}""",
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(ClockAgentOpenHandler.apply(secondaryStore, openRootClockPayload))
        assertEquals(ClockTab.ALARMS, secondaryStore.uiState.value.selectedTab)
        assertEquals(true to null, replies.last())

        val openRootClockTabTimers = VerifiedAgentOpen(
            uri = "alpha://clock/",
            claimId = "clk-root-2",
            ticket = 5,
            nonce = "n-5",
            payload = """{"view":"Clock","clockTab":"Timers"}""",
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )
        assertTrue(ClockAgentOpenHandler.apply(secondaryStore, openRootClockTabTimers))
        assertEquals(ClockTab.TIMER, secondaryStore.uiState.value.selectedTab)
        assertEquals(true to null, replies.last())

        assertEquals(
            ClockTab.ALARMS,
            ClockIntentParser.resolveTabFromUri("alpha://clock/", """{"view":"Clock"}"""),
        )
        assertEquals(
            ClockTab.TIMER,
            ClockIntentParser.resolveTabFromUri("alpha://clock/", """{"view":"Clock","clockTab":"Timers"}"""),
        )
        assertEquals(
            ClockTab.ALARMS,
            ClockIntentParser.resolveTabFromUri("alpha://clock?view=clock"),
        )
    }

    // spec/app/clock/world.md, "Adding a city appends it once while under the limit"
    @Test
    fun signedCityRequestsNeedOneMatchingCityAndRoomToPinIt() {
        val store = ClockStore()
        val replies = mutableListOf<Pair<Boolean, String?>>()
        fun open(query: String, payload: String? = null): Boolean {
            val ticket = replies.size + 1
            val request = VerifiedAgentOpen(
                uri = "alpha://clock/world$query",
                claimId = "world-$ticket",
                ticket = ticket,
                nonce = "n-$ticket",
                payload = payload,
                replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
            )
            val opened = ClockAgentOpenHandler.apply(store, request)
            assertEquals(ticket, replies.size)
            val expectedError = if (opened) null else AlphaAgentOpenContract.FAIL_ROUTE_REFUSED
            assertEquals(opened to expectedError, replies.last())
            return opened
        }

        assertTrue(open("?city=tokyo"))
        assertTrue(open("?q=Lond"))
        assertTrue(open("", """{"city":"Europe/Paris"}"""))
        assertEquals(listOf("Tokyo", "London", "Paris"), store.uiState.value.worldCities.map { it.city })
        store.selectTab(ClockTab.TIMER)
        val before = store.uiState.value
        assertFalse(open("?city=Tokyo"))
        assertFalse(open("?city=Chicago", """{"city":"Dublin"}"""))
        assertFalse(open("", """{"city":false}"""))
        assertEquals(before, store.uiState.value)
        repeat(MAX_WORLD_CITIES - before.worldCities.size) {
            requireNotNull(store.addWorldCity("Local $it", "", "UTC"))
        }
        val full = store.uiState.value
        assertFalse(open("?city=Mumbai"))
        assertEquals(full, store.uiState.value)
    }

    // spec/app/clock/stopwatch.md, "Start, pause, resume, lap, reset, and reopen keep elapsed time and laps consistent"
    @Test
    fun agentOpenClockStopwatchExecutesStartLapStopAndResetActions() {
        var monoMs = 1_000L
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            monotonicClockMs = { monoMs },
            zoneProvider = { ZoneId.of("UTC") },
        )
        val replies = mutableListOf<Pair<Boolean, String?>>()

        fun open(uri: String, claim: String, ticket: Int, payload: String? = null): Boolean {
            val verified = VerifiedAgentOpen(
                uri = uri,
                claimId = claim,
                ticket = ticket,
                nonce = "n-$claim",
                payload = payload,
                replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
            )
            return ClockAgentOpenHandler.apply(store, verified)
        }

        assertTrue(open("alpha://clock/stopwatch?action=start", "sw-1", 1))
        assertEquals(ClockTab.STOPWATCH, store.uiState.value.selectedTab)
        assertTrue(store.uiState.value.stopwatch.isRunning)
        assertEquals(true to null, replies.last())

        monoMs += 2_250L
        assertTrue(open("alpha://clock/stopwatch?action=lap", "sw-2", 2))
        assertEquals(1, store.uiState.value.stopwatch.laps.size)
        assertEquals(2_250L, store.uiState.value.stopwatch.laps.single().totalElapsedMs)

        monoMs += 1_750L
        assertTrue(open("alpha://clock/stopwatch", "sw-3", 3, payload = """{"op":"stop"}"""))
        assertFalse(store.uiState.value.stopwatch.isRunning)
        assertEquals(4_000L, store.uiState.value.stopwatch.currentElapsedMs)

        store.selectTab(ClockTab.TIMER)
        val paused = store.uiState.value
        assertNull(store.recordStopwatchLap())
        assertFalse(open("alpha://clock/stopwatch?action=lap", "sw-4", 4))
        assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, replies.last())
        assertEquals(paused, store.uiState.value)
        assertTrue(open("alpha://clock/stopwatch?action=reset", "sw-5", 5))
        assertFalse(store.uiState.value.stopwatch.isRunning)
        assertEquals(0L, store.uiState.value.stopwatch.currentElapsedMs)
        assertTrue(store.uiState.value.stopwatch.laps.isEmpty())
    }

    @Test
    fun ringerUsesAlarmVibrationUsageAndStopsCleanlyOnDismissOrProcessCancel() {
        val startedVibrations = mutableListOf<Triple<List<Long>, Int, ClockVibrationUsage>>()
        var soundStarts = 0
        var soundStops = 0
        var vibrationStops = 0
        val backend = object : ClockRingerBackend {
            override fun startSound(ringtoneUri: String?) {
                soundStarts++
            }

            override fun stopSound() {
                soundStops++
            }

            override fun startVibration(pattern: LongArray, repeatIndex: Int, usage: ClockVibrationUsage) {
                startedVibrations += Triple(pattern.toList(), repeatIndex, usage)
            }

            override fun stopVibration() {
                vibrationStops++
            }
        }
        val controller = ClockRingerController(backend)
        try {
            val timerAlert = RingingAlert(
                kind = RingingAlert.Kind.TIMER,
                id = "timer-vibe-1",
                title = "Tea",
                subtitle = "1m",
                ringtoneUri = null,
                vibrate = true,
            )
            controller.syncRinging(timerAlert)
            assertEquals("timer-vibe-1", controller.currentAlertId)
            assertTrue(controller.isVibrating)
            assertEquals(1, soundStarts)
            assertEquals(1, startedVibrations.size)
            assertEquals(ClockRingerController.ALARM_VIBRATION_PATTERN.toList(), startedVibrations.single().first)
            assertEquals(0, startedVibrations.single().second)
            assertEquals(ClockVibrationUsage.ALARM, startedVibrations.single().third)

            ClockRingerController.stopAlertInProcess("unrelated-id")
            assertEquals("timer-vibe-1", controller.currentAlertId)
            assertTrue(controller.isVibrating)

            val stopsBeforeCancel = vibrationStops
            ClockRingerController.stopAlertInProcess("timer-vibe-1")
            assertNull(controller.currentAlertId)
            assertFalse(controller.isVibrating)
            assertTrue(vibrationStops > stopsBeforeCancel)
            assertTrue(soundStops > 0)

            val quietAlarm = RingingAlert(
                kind = RingingAlert.Kind.ALARM,
                id = "alarm-quiet-1",
                title = "Silent Vibe",
                subtitle = "07:00",
                ringtoneUri = null,
                vibrate = false,
            )
            controller.syncRinging(quietAlarm)
            assertEquals("alarm-quiet-1", controller.currentAlertId)
            assertFalse(controller.isVibrating)
            assertEquals(1, startedVibrations.size)

            controller.syncRinging(null)
            assertNull(controller.currentAlertId)
            assertFalse(controller.isVibrating)
        } finally {
            controller.release()
        }
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun reopeningRestoresExpiredAndRingingTimersWhileSettlingOldAlarms() {
        val nowMs = LocalDateTime.of(2026, 12, 9, 15, 43).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        val morningMs = nowMs - 5 * 3_600_000L
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()

        persistence.upsertTimer(
            TimerRecord(
                id = "unanchored-ringing-timer",
                label = "Morning tea",
                durationMs = 60_000L,
                remainingMs = 0L,
                endEpochMs = 0L,
                status = TimerStatus.RINGING,
                createdAtMs = morningMs,
            ),
        )
        persistence.upsertTimer(
            TimerRecord(
                id = "stale-running-timer",
                label = "Old pasta",
                durationMs = 300_000L,
                remainingMs = 10_000L,
                endEpochMs = morningMs + 300_000L,
                status = TimerStatus.RUNNING,
                createdAtMs = morningMs,
            ),
        )
        persistence.upsertAlarm(
            AlarmRecord(
                id = "disabled-ringing-alarm",
                hour = 7,
                minute = 0,
                daysMask = 0,
                label = "Disabled",
                vibrate = true,
                enabled = false,
                nextTriggerEpochMs = 0L,
                isRinging = true,
                createdAtMs = morningMs,
            ),
        )
        persistence.upsertAlarm(
            AlarmRecord(
                id = "stale-oneshot-alarm",
                hour = 10,
                minute = 23,
                daysMask = 0,
                label = "Morning alarm",
                vibrate = true,
                enabled = true,
                nextTriggerEpochMs = morningMs,
                isRinging = true,
                createdAtMs = morningMs - 60_000L,
            ),
        )

        val store = ClockStore(
            persistence = persistence,
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
        )

        val restored = store.uiState.value.timers
        assertEquals(2, restored.size)
        assertEquals(restored, persistence.loadTimers())
        assertTrue(restored.all { it.status == TimerStatus.RINGING && it.remainingMs == 0L })
        assertEquals(morningMs + 60_000L, restored.first().endEpochMs)
        assertEquals(morningMs + 300_000L, restored.last().endEpochMs)
        assertTrue(store.uiState.value.alarms.none { it.isRinging })
        assertTrue(persistence.loadAlarms().none { it.isRinging })
        assertTrue(scheduler.canceledTimerIds.isEmpty())
        assertTrue(scheduler.canceledAlarmIds.contains("disabled-ringing-alarm"))
        assertTrue(scheduler.canceledAlarmIds.contains("stale-oneshot-alarm"))
        for (timer in restored) {
            assertEquals(timer.id, store.uiState.value.ringingAlert?.id)
            assertTrue(ClockAlarmReceiver.applyControl(store, timer.id, "TIMER", timer.endEpochMs, false))
            assertFalse(ClockAlarmReceiver.applyControl(store, timer.id, "TIMER", timer.endEpochMs, false))
        }
        assertNull(store.uiState.value.ringingAlert)
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun notificationControlDoesNotConsumeOtherOverdueTimersBeforeTheirBroadcasts() {
        val now = 1_800_000_000_000L
        val persistence = InMemoryClockPersistence()
        val first = TimerRecord("first", durationMs = 1_000L, remainingMs = 0L,
            endEpochMs = now - 3_600_000L, status = TimerStatus.RINGING)
        val pending = first.copy(id = "second", remainingMs = 1_000L, status = TimerStatus.RUNNING)
        persistence.upsertTimer(first)
        persistence.upsertTimer(pending)
        val store = ClockStore(persistence, wallClockMs = { now }, advanceTimersOnOpen = false)
        assertFalse(ClockAlarmReceiver.applyControl(store, pending.id, "TIMER", pending.endEpochMs, false))
        assertTrue(ClockAlarmReceiver.applyControl(store, first.id, "TIMER", first.endEpochMs, false))
        val remaining = persistence.loadTimers().single { it.id == pending.id }
        assertEquals(pending, remaining)
        assertTrue(ClockAlarmReceiver.shouldScheduleTimer(remaining, restoreRinging = false))
        assertTrue(ClockAlarmReceiver.shouldFireTimer(remaining, now))
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun rebootCanRestoreOnlyTheExactRingingOccurrence() {
        val now = 1_800_000_000_000L
        val timer = TimerRecord("tea", durationMs = 1_000L, remainingMs = 0L,
            endEpochMs = now - 3_600_000L, status = TimerStatus.RINGING)
        val request = ClockAlarmAudioRequest(timer.id, RingingAlert.Kind.TIMER, "Tea", "", null, true, timer.endEpochMs)
        assertNull(request.silenceAfter(now))
        assertEquals(request.identity, request.copy(title = "Timer").identity)
        assertFalse(request.identity == request.copy(occurrenceMs = timer.endEpochMs + 1L).identity)
        assertFalse(request.identity == request.copy(kind = RingingAlert.Kind.ALARM).identity)
        assertFalse(request.identity == request.copy(id = "another-owner").identity)
        assertFalse(ClockAlarmReceiver.shouldScheduleTimer(timer, restoreRinging = false))
        assertTrue(ClockAlarmReceiver.shouldScheduleTimer(timer, restoreRinging = true))
        assertFalse(ClockAlarmReceiver.shouldFireTimer(timer, now))
        assertTrue(ClockAlarmReceiver.shouldFireTimer(timer, now, timer.endEpochMs))
        assertFalse(ClockAlarmReceiver.shouldFireTimer(timer, now, timer.endEpochMs - 1L))
        for (status in listOf(TimerStatus.PAUSED, TimerStatus.IDLE, TimerStatus.RUNNING)) {
            val changed = timer.copy(status = status, remainingMs = timer.durationMs)
            assertFalse(ClockAlarmReceiver.shouldFireTimer(changed, now, timer.endEpochMs))
            assertEquals(status == TimerStatus.RUNNING, ClockAlarmReceiver.shouldScheduleTimer(changed, true))
        }
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun dismissSnoozeAddMinuteAndReceiverGuardsStopRingingAndBlockStaleFires() {
        var nowMs = LocalDateTime.of(2026, 12, 9, 8, 0).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        val persistence = InMemoryClockPersistence()
        val scheduler = RecordingScheduler()
        val store = ClockStore(
            persistence = persistence,
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
        )

        val repeating = requireNotNull(store.createAlarmDirectly(
            hour = 8,
            minute = 30,
            label = "Standup",
            daysMask = 0b1111111,
        ))
        assertFalse(ClockAlarmReceiver.shouldFireAlarm(repeating, nowMs))
        assertTrue(ClockAlarmReceiver.shouldFireAlarm(repeating, repeating.nextTriggerEpochMs))
        assertFalse(ClockAlarmReceiver.shouldFireAlarm(repeating.copy(enabled = false), repeating.nextTriggerEpochMs))
        assertFalse(ClockAlarmReceiver.shouldFireAlarm(repeating.copy(isRinging = true), repeating.nextTriggerEpochMs))
        assertFalse(ClockAlarmReceiver.shouldFireAlarm(null, nowMs))

        assertTrue(store.triggerAlarmRinging(repeating.id))
        scheduler.canceledAlarmIds.clear()
        assertTrue(store.dismissAlarm(repeating.id))
        assertNull(store.uiState.value.ringingAlert)
        assertTrue(scheduler.canceledAlarmIds.contains(repeating.id))

        assertTrue(store.triggerAlarmRinging(repeating.id))
        scheduler.canceledAlarmIds.clear()
        val occurrence = requireNotNull(store.uiState.value.ringingAlert).occurrenceMs
        assertFalse(ClockAlarmReceiver.applyControl(store, repeating.id, "ALARM", occurrence - 1L, true))
        assertTrue(ClockAlarmReceiver.applyControl(store, repeating.id, "ALARM", occurrence, true))
        assertFalse(ClockAlarmReceiver.applyControl(store, repeating.id, "ALARM", occurrence, false))
        val snoozed = persistence.loadAlarms().single()
        val until = persistence.loadMeta(snoozeKey(repeating.id))?.toLongOrNull()
        assertEquals(snoozed.nextTriggerEpochMs, until)
        assertEquals(snoozed, ClockAlarmReceiver.restoreAlarm(snoozed, nowMs, ZoneOffset.UTC, false, null))
        assertEquals(snoozed, ClockAlarmReceiver.restoreAlarm(snoozed, nowMs, ZoneOffset.ofHours(1), true, until))
        assertNull(store.uiState.value.ringingAlert)
        assertTrue(scheduler.canceledAlarmIds.contains(repeating.id))

        val timer = requireNotNull(store.createAndStartTimer(60_000L, "Eggs"))
        assertFalse(ClockAlarmReceiver.shouldFireTimer(timer, nowMs))
        assertTrue(ClockAlarmReceiver.shouldFireTimer(timer, timer.endEpochMs))
        assertFalse(ClockAlarmReceiver.shouldFireTimer(timer.copy(status = TimerStatus.PAUSED), timer.endEpochMs))
        assertFalse(ClockAlarmReceiver.shouldFireTimer(timer.copy(status = TimerStatus.IDLE), timer.endEpochMs))
        assertFalse(ClockAlarmReceiver.shouldFireTimer(null, nowMs))

        assertFalse(store.dismissTimer(timer.id))
        nowMs = timer.endEpochMs
        assertFalse(store.pauseTimer(timer.id))
        store.tick()
        assertEquals(timer.endEpochMs, store.uiState.value.ringingAlert?.occurrenceMs)
        scheduler.canceledTimerIds.clear()
        assertTrue(store.addMinuteToTimer(timer.id))
        assertNull(store.uiState.value.ringingAlert)
        assertTrue(scheduler.canceledTimerIds.contains(timer.id))

        val extendedEnd = nowMs + 60_000L
        scheduler.canceledTimerIds.clear()
        nowMs = extendedEnd + ClockStore.MAX_RINGING_AGE_MS + 1_000L
        store.tick()
        nowMs += ClockStore.MAX_RINGING_AGE_MS
        store.tick()
        assertEquals(extendedEnd, store.uiState.value.ringingAlert?.occurrenceMs)
        assertEquals(TimerStatus.RINGING, persistence.loadTimers().single().status)
        assertTrue(scheduler.canceledTimerIds.isEmpty())
        assertFalse(ClockAlarmReceiver.applyControl(store, timer.id, "TIMER", timer.endEpochMs, false))
        assertFalse(ClockAlarmReceiver.applyControl(store, timer.id, "TIMER", extendedEnd, true))
        assertTrue(ClockAlarmReceiver.applyControl(store, timer.id, "TIMER", extendedEnd, false))
        assertEquals(TimerStatus.IDLE, persistence.loadTimers().single().status)
        assertEquals(listOf(timer.id), scheduler.canceledTimerIds)
    }

    @Test
    fun alarmDraftPresetMaskAndClearanceHelpersWork() {
        val store = ClockStore(persistence = InMemoryClockPersistence(), zoneProvider = { ZoneOffset.UTC })
        val visit = store.openNewAlarmDraft(hour = 7, minute = 0)
        assertTrue(store.setAlarmDraftDaysMask(visit, AlarmScheduleCalculator.MASK_WEEKDAYS))
        assertEquals(AlarmScheduleCalculator.MASK_WEEKDAYS, store.uiState.value.alarmDraft?.daysMask)
        assertTrue(store.setAlarmDraftDaysMask(visit, 0))
        assertEquals(0, store.uiState.value.alarmDraft?.daysMask)
        assertEquals("7:00" to "AM", AlarmScheduleCalculator.formatAlarmTimeParts(7, 0))
        assertTrue(CLOCK_ASK_ALPHA_DOCK_CLEARANCE.value >= 104f)
    }
}

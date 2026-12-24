package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockAgentSyncTest {
    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    @Test
    fun repeatedAgentReadsCannotPutTheOldZoneBackEvenAfterRestart() = runTest {
        val old = Instant.parse("2026-07-01T07:00:00Z").toEpochMilli()
        val moved = Instant.parse("2026-07-01T14:00:00Z").toEpochMilli()
        val pacific = ZoneId.of("America/Los_Angeles")
        for (alreadyAbroad in listOf(false, true)) {
            var now = old - 7_200_000L
            var zone: ZoneId = if (alreadyAbroad) pacific else ZoneOffset.UTC
            var fields = """"revision":1,"fireAtMs":$old"""
            val probe = FakeClockBrokerProbe { frame ->
                val alarm = """{"id":"wake","hour":7,"minute":0,$fields}"""
                BrokerResponseFrame(frame.callId, 200, """{"version":1,"alarms":[$alarm],"timers":[],"world":[]}""")
            }
            val disk = InMemoryClockPersistence()
            val scheduler = TrackingScheduler()
            fun open() = ClockStore(
                disk, scheduler, wallClockMs = { now }, zoneProvider = { zone }, agentClient = ClockAgentClient(probe),
            )
            val active = open()
            assertTrue(active.syncWithAgent())
            assertEquals(if (alreadyAbroad) moved else old, disk.loadAlarms().single().nextTriggerEpochMs)
            zone = pacific
            assertTrue(active.syncWithAgent())
            assertEquals(moved, disk.loadAlarms().single().nextTriggerEpochMs)
            now = old + 60_000L
            val reopened = open()
            assertTrue(reopened.syncWithAgent())
            assertEquals(moved, scheduler.scheduledAlarms.getValue("wake").nextTriggerEpochMs)
            fields = """"revision":2,"fireAtMs":$old"""
            assertTrue(reopened.syncWithAgent())
            assertEquals(old, disk.loadAlarms().single().nextTriggerEpochMs)
            fields = """"revision":3,"phase":"snoozed","snoozeUntilMs":${now + 120_000}"""
            assertTrue(reopened.syncWithAgent())
            assertEquals(now + 120_000L, disk.loadAlarms().single().nextTriggerEpochMs)
            assertTrue(probe.requests.all { it.method == "GET" })
        }
    }

    // spec/app/clock/alarms.md, "An alarm waiting to ring moves to its wall time in the phone's new time zone"
    @Test
    fun unchangedForeignDeadlineCannotSilenceTheLocalRingOrReviveAMissedOneShot() = runTest {
        var now = Instant.parse("2026-07-01T06:00:00Z").toEpochMilli()
        val local = now + 3_600_000L
        val foreign = local + 7 * 3_600_000L
        val alarm = """{"id":"wake","hour":7,"minute":0,"revision":3,"fireAtMs":$foreign}"""
        val probe = FakeClockBrokerProbe { frame ->
            BrokerResponseFrame(frame.callId, 200, """{"version":3,"alarms":[$alarm],"timers":[],"world":[]}""")
        }
        val disk = InMemoryClockPersistence()
        fun open() = ClockStore(
            disk, wallClockMs = { now }, zoneProvider = { ZoneOffset.UTC }, agentClient = ClockAgentClient(probe),
        )
        val store = open()
        assertTrue(store.syncWithAgent())
        now = local
        val scheduled = disk.loadAlarms().single()
        assertEquals(local, scheduled.nextTriggerEpochMs)
        disk.upsertAlarm(scheduled.copy(isRinging = true))
        assertTrue(store.syncWithAgent())
        assertEquals(local, store.uiState.value.ringingAlert?.occurrenceMs)
        now += ClockStore.MAX_RINGING_AGE_MS
        store.tick()
        assertTrue(open().syncWithAgent())
        assertTrue(disk.loadAlarms().single().missed)
        assertFalse(disk.loadAlarms().single().enabled)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun agentReadsKeepASnoozedAlarmAndAFinishedTimerOnTheRingThePhoneStarted() = runTest {
        var now = Instant.parse("2026-07-01T06:00:00Z").toEpochMilli()
        val due = now + 60_000L
        var alarm = """"revision":3,"phase":"snoozed","fireAtMs":$due,"snoozeUntilMs":$due"""
        var timer = """"revision":5,"status":"running","remainingMs":60000,"startedAtMs":$now,"endAtMs":$due"""
        val probe = FakeClockBrokerProbe { frame ->
            BrokerResponseFrame(frame.callId, 200, """{"version":3,"alarms":[{"id":"wake","hour":5,"minute":50,"daysMask":127,$alarm}],"timers":[{"id":"tea","durationMs":60000,$timer}],"world":[]}""")
        }
        val disk = InMemoryClockPersistence()
        val scheduler = TrackingScheduler()
        fun open() = ClockStore(
            disk, scheduler, wallClockMs = { now }, zoneProvider = { ZoneOffset.UTC }, agentClient = ClockAgentClient(probe),
        )
        val store = open()
        assertTrue(store.syncWithAgent())
        now = due
        disk.upsertAlarm(disk.loadAlarms().single().copy(isRinging = true))
        store.tick()
        scheduler.canceledAlarms.clear()
        timer = """"revision":6,"status":"ringing","remainingMs":0,"ringStartedAtMs":${due + 4_000L}"""
        repeat(2) {
            now += 4_000L
            assertTrue(store.syncWithAgent())
            assertEquals(due to true, disk.loadAlarms().single().let { it.nextTriggerEpochMs to it.isRinging })
            assertEquals(due, store.uiState.value.ringingAlert?.occurrenceMs)
            assertEquals(due, disk.loadTimers().single().endEpochMs)
            assertEquals(disk.loadTimers(), store.uiState.value.timers)
        }
        assertTrue(scheduler.canceledAlarms.isEmpty())

        val again = now + 60_000L
        now = again
        alarm = """"revision":4,"phase":"idle","fireAtMs":${due + 86_400_000L}"""
        timer = """"revision":8,"status":"ringing","remainingMs":0,"ringStartedAtMs":$again"""
        assertTrue(store.syncWithAgent())
        assertFalse(disk.loadAlarms().single().isRinging)
        assertEquals(listOf("wake"), scheduler.canceledAlarms)
        assertEquals(again, store.uiState.value.ringingAlert?.occurrenceMs)

        now += 60_000L
        timer = """"revision":8,"status":"ringing","remainingMs":0,"ringStartedAtMs":${again + 4_000L}"""
        val reopened = open()
        assertTrue(reopened.syncWithAgent())
        assertEquals(again, reopened.uiState.value.ringingAlert?.occurrenceMs)
        timer = """"revision":11,"status":"ringing","remainingMs":0,"ringStartedAtMs":$now"""
        val reopenedForTheNextRun = open()
        assertTrue(reopenedForTheNextRun.syncWithAgent())
        assertEquals(now, reopenedForTheNextRun.uiState.value.ringingAlert?.occurrenceMs)
    }

    @Test
    fun accountItemsRemainReachableWithoutMixingOrModifyingMatchingDeviceIds() {
        val device = InMemoryClockPersistence()
        val account = InMemoryClockPersistence()
        fun stored() = ClockAccountStorageSnapshot(
            alarmIds = account.loadAlarms().mapTo(mutableSetOf()) { it.id },
            timerIds = account.loadTimers().mapTo(mutableSetOf()) { it.id },
        )
        val local = AlarmRecord("same", 6, 30)
        device.upsertAlarm(local)
        val remote = ClockRemoteSnapshot(
            version = 1, updatedAtMs = 1L,
            alarms = emptyList(), world = emptyList(), deletedTimerIds = emptyList(), deletedAlarmIds = emptyList(),
            timers = listOf(ClockRemoteTimer("same", "", 60_000L, 30_000L, "paused", null, null, null, 1, 1L)),
        )
        assertFalse(ClockStore.hasAccountItems(ClockTab.ALARMS, stored(), remote))
        assertTrue(ClockStore.hasAccountItems(ClockTab.TIMER, stored(), remote))
        assertFalse(ClockStore.hasAccountItems(ClockTab.TIMER, stored(), remote.copy(deletedTimerIds = listOf("same"))))
        assertTrue(account.loadTimers().isEmpty())
        val saved = local.copy(hour = 9)
        account.upsertAlarm(saved)
        assertTrue(ClockStore.hasAccountItems(ClockTab.ALARMS, stored(), null))
        assertEquals(listOf(local), device.loadAlarms())
        assertEquals(listOf(saved), account.loadAlarms())
    }

    @Test
    fun discoveryKeepsRecoverableAccountRowsAndIgnoresDeletedOnes() {
        val empty = ClockRemoteSnapshot(0, 0L, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val meta = mapOf(
            "clock_synced_alarms" to """["wake"]""",
            "clock_synced_timers" to """["tea"]""",
            "clock_remote_version" to "6",
        )
        val stored = ClockAccountStorageSnapshot(alarmIds = setOf("wake"), timerIds = setOf("tea"), meta = meta)
        val dirty = stored.copy(meta = meta + mapOf(
            "clock_dirty_alarms" to """["wake"]""",
            "clock_dirty_timers" to """["tea"]""",
        ))
        val newer = empty.copy(version = 7)
        val deleted = newer.copy(deletedAlarmIds = listOf("wake"), deletedTimerIds = listOf("tea"))
        for (tab in listOf(ClockTab.ALARMS, ClockTab.TIMER)) {
            for (version in listOf(0, 5, 6)) {
                assertTrue(ClockStore.hasAccountItems(tab, stored, empty.copy(version = version)))
            }
            assertFalse(ClockStore.hasAccountItems(tab, stored, newer))
            assertTrue(ClockStore.hasAccountItems(tab, dirty, newer))
            assertFalse(ClockStore.hasAccountItems(tab, dirty, deleted))
        }
        val retired = stored.copy(meta = meta + mapOf(
            "clock_alarm_history" to """["wake"]""",
            "clock_timer_history" to """["tea"]""",
        ))
        assertFalse(ClockStore.hasAccountItems(ClockTab.ALARMS, retired, null))
        val stale = newer.copy(timers = listOf(
            ClockRemoteTimer("tea", "", 60_000L, 30_000L, "paused", null, null, null, 1, 1L),
        ))
        assertFalse(ClockStore.hasAccountItems(ClockTab.TIMER, retired, stale))
    }

    @Test
    fun aDifferentClockTabOrOpenEditorRetiresTheListDestination() {
        val clock = ClockUiState(selectedTab = ClockTab.TIMER)
        assertTrue(clock.canBrowseClock(ClockTab.TIMER))
        assertFalse(clock.canBrowseClock(ClockTab.ALARMS))
        assertFalse(clock.copy(timerCreatorVisit = 4L).canBrowseClock(ClockTab.TIMER))
        assertFalse(clock.copy(cityPickerVisit = 4L).canBrowseClock(ClockTab.TIMER))
    }

    @Test
    fun accountDiscoveryFailsOpenOnTransientResidentErrorsAndPropagatesCancellation() = runTest {
        val emptyRemote = ClockRemoteSnapshot(
            version = 1,
            updatedAtMs = 1L,
            alarms = emptyList(),
            timers = emptyList(),
            world = emptyList(),
            deletedAlarmIds = emptyList(),
            deletedTimerIds = emptyList(),
        )
        var storageReads = 0
        assertTrue(
            ClockStore.discoverAccountItems(
                tab = ClockTab.ALARMS,
                hasResident = true,
                fetchRemoteSnapshot = { null },
                readStoredAccount = {
                    storageReads += 1
                    null
                },
            ),
        )
        assertTrue(
            ClockStore.discoverAccountItems(
                tab = ClockTab.TIMER,
                hasResident = true,
                fetchRemoteSnapshot = { throw IllegalStateException("resident timeout") },
                readStoredAccount = {
                    storageReads += 1
                    null
                },
            ),
        )
        assertEquals(0, storageReads)

        var residentCancelled = false
        try {
            ClockStore.discoverAccountItems(
                tab = ClockTab.ALARMS,
                hasResident = true,
                fetchRemoteSnapshot = { throw CancellationException("scope cancelled") },
                readStoredAccount = { null },
            )
        } catch (_: CancellationException) {
            residentCancelled = true
        }
        assertTrue(residentCancelled)

        var storageCancelled = false
        try {
            ClockStore.discoverAccountItems(
                tab = ClockTab.ALARMS,
                hasResident = true,
                fetchRemoteSnapshot = { emptyRemote },
                readStoredAccount = { throw CancellationException("io cancelled") },
            )
        } catch (_: CancellationException) {
            storageCancelled = true
        }
        assertTrue(storageCancelled)

        assertTrue(
            ClockStore.discoverAccountItems(
                tab = ClockTab.ALARMS,
                hasResident = true,
                fetchRemoteSnapshot = { emptyRemote },
                readStoredAccount = { throw IllegalStateException("corrupt db") },
            ),
        )
        assertFalse(
            ClockStore.discoverAccountItems(
                tab = ClockTab.ALARMS,
                hasResident = true,
                fetchRemoteSnapshot = { emptyRemote },
                readStoredAccount = { null },
            ),
        )
        assertTrue(
            ClockStore.discoverAccountItems(
                tab = ClockTab.ALARMS,
                hasResident = true,
                fetchRemoteSnapshot = { emptyRemote },
                readStoredAccount = { ClockAccountStorageSnapshot(alarmIds = setOf("local-1")) },
            ),
        )
        assertFalse(
            ClockStore.discoverAccountItems(
                tab = ClockTab.ALARMS,
                hasResident = true,
                fetchRemoteSnapshot = { emptyRemote },
                readStoredAccount = {
                    ClockAccountStorageSnapshot(
                        alarmIds = setOf("synced-1"),
                        meta = mapOf("clock_synced_alarms" to """["synced-1"]"""),
                    )
                },
            ),
        )
        assertFalse(
            ClockStore.discoverAccountItems(
                tab = ClockTab.WORLD,
                hasResident = false,
                fetchRemoteSnapshot = { throw AssertionError("unexpected resident fetch") },
                readStoredAccount = { null },
            ),
        )
        assertTrue(
            ClockStore.discoverAccountItems(
                tab = ClockTab.WORLD,
                hasResident = false,
                fetchRemoteSnapshot = { throw AssertionError("unexpected resident fetch") },
                readStoredAccount = { ClockAccountStorageSnapshot(worldCityIds = setOf("tokyo")) },
            ),
        )
    }

    // spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"
    @Test
    fun returningFromAskAlphaRefreshesAlarmAndTimerLinksWithoutFollowingTheAccount() = runTest {
        val empty = ClockRemoteSnapshot(1, 1L, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val created = empty.copy(
            version = 2,
            alarms = listOf(ClockRemoteAlarm("wake", 15, 0, 0, "", "radar", true, true, 5, "idle", 90_000L, null, false, 1, 2L)),
            timers = listOf(ClockRemoteTimer("tea", "", 60_000L, 60_000L, "running", 2L, 60_002L, null, 1, 2L)),
        )
        for (tab in listOf(ClockTab.ALARMS, ClockTab.TIMER)) {
            var snapshot = empty
            suspend fun discover(foreground: Boolean, focused: Boolean): Boolean? {
                if (!tab.canDiscoverAccount(foreground, focused)) return null
                return ClockStore.discoverAccountItems(tab, true, { snapshot }, { null }) {
                    throw AssertionError("An alert must not switch storage")
                }
            }
            assertEquals(false, discover(true, true))
            snapshot = created
            assertNull(discover(true, false))
            assertNull(discover(false, true))
            assertEquals(true, discover(true, true))
            snapshot = empty.copy(version = 3)
            assertEquals(false, discover(true, true))
        }
    }

    @Test
    fun onlyAnUntouchedEmptyDeviceStopwatchCanFollowTheAccount() {
        val device = InMemoryClockPersistence()
        var mono = 50_000L
        val store = ClockStore(persistence = device, wallClockMs = { 100_000L }, monotonicClockMs = { mono })
        store.selectTab(ClockTab.STOPWATCH)
        val opened = store.uiState.value
        assertTrue(store.canFollowStopwatch(opened, keepDevice = false))
        assertFalse(store.canFollowStopwatch(opened, keepDevice = true))
        assertFalse(store.canFollowStopwatch(opened.copy(selectedTab = ClockTab.TIMER), false))
        assertFalse(store.canFollowStopwatch(opened.copy(alarmDraft = AlarmDraft(visit = 1L)), false))
        assertFalse(store.canFollowStopwatch(opened.copy(timerCreatorVisit = 1L), false))
        assertFalse(store.canFollowStopwatch(opened.copy(cityPickerVisit = 1L), false))
        store.startStopwatch()
        assertFalse(store.canFollowStopwatch(store.uiState.value, false))
        mono += 200L
        store.pauseStopwatch()
        assertFalse(store.canFollowStopwatch(store.uiState.value, false))
        store.resetStopwatch()
        assertFalse(store.canFollowStopwatch(opened, false))
        assertTrue(store.canFollowStopwatch(store.uiState.value, false))
        device.putMeta("clock_stopwatch_state", ClockJsonCodec.encodeStopwatch(
            ClockRemoteStopwatch("paused", null, 0L, emptyList(), 4, 100_000L),
        ))
        assertFalse(store.canFollowStopwatch(store.uiState.value, false))
        device.putMeta("clock_stopwatch_state", "unreadable")
        assertFalse(store.canFollowStopwatch(store.uiState.value, false))
    }

    @Test
    fun onlyAFreshRunningSnapshotCanOpenAndPopulateTheSeparateAccountStore() = runTest {
        val watch = ClockRemoteStopwatch("running", 82_000L, 100_000L, emptyList(), 3, 82_000L)
        val remote = ClockRemoteSnapshot(8, 83_000L, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), watch)
        val paused = watch.copy(status = "paused", startedAtMs = null)
        fun stored(value: ClockRemoteStopwatch) = ClockAccountStorageSnapshot(
            meta = mapOf("clock_stopwatch_state" to ClockJsonCodec.encodeStopwatch(value)),
        )
        var opened: ClockRemoteSnapshot? = null
        suspend fun discover(
            snapshot: ClockRemoteSnapshot? = remote,
            cached: ClockAccountStorageSnapshot? = null,
            live: Boolean = true,
            tab: ClockTab = ClockTab.STOPWATCH,
            failed: Boolean = false,
        ) = ClockStore.discoverAccountItems(
            tab = tab,
            hasResident = live,
            fetchRemoteSnapshot = { snapshot },
            readStoredAccount = { if (failed) error("Storage unavailable") else cached },
            onRunningStopwatch = { opened = it },
        )
        assertTrue(discover(null))
        assertTrue(discover(live = false, cached = stored(watch)))
        assertTrue(discover(failed = true))
        discover(tab = ClockTab.ALARMS)
        discover(remote.copy(stopwatch = null))
        discover(remote.copy(stopwatch = paused))
        discover(remote.copy(stopwatch = watch.copy(startedAtMs = Long.MAX_VALUE)))
        discover(cached = stored(paused.copy(revision = 4)))
        discover(cached = stored(paused))
        discover(cached = ClockAccountStorageSnapshot(meta = mapOf("clock_dirty_stopwatch" to "1")))
        discover(cached = ClockAccountStorageSnapshot(meta = mapOf("clock_remote_version" to "9")))
        assertNull(opened)
        assertTrue(discover())
        assertEquals(remote, opened)

        var mono = 50_000L
        val probe = FakeClockBrokerProbe()
        val account = ClockStore(
            persistence = InMemoryClockPersistence(), agentClient = ClockAgentClient(probe),
            wallClockMs = { 100_000L }, monotonicClockMs = { mono },
        )
        assertTrue(account.syncWithAgent(requireNotNull(opened)))
        assertTrue(probe.requests.isEmpty())
        assertEquals(118_000L, account.uiState.value.stopwatch.currentElapsedMs)
        mono += 5_000L
        account.tick()
        assertEquals(123_000L, account.uiState.value.stopwatch.currentElapsedMs)
        val device = ClockStore(persistence = InMemoryClockPersistence())
        assertFalse(device.syncWithAgent(opened))
        assertEquals(StopwatchState(), device.uiState.value.stopwatch)
    }

    @Test
    fun readOnlyAccountStorageProbeSkipsMissingFileWithoutCreatingIt() {
        val dir = Files.createTempDirectory("alpha-clock-probe").toFile()
        try {
            val missing = File(dir, "alpha_clock_owner.db")
            var openerCalls = 0
            val result = readClockAccountStorageReadOnly(missing) {
                openerCalls += 1
                throw AssertionError("should not open missing database")
            }
            assertNull(result)
            assertEquals(0, openerCalls)
            assertFalse(missing.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun accountHeaderLabelIsShownOnlyInSecondaryAccountMode() {
        assertNull(clockAccountHeaderLabel(accountActive = false))
        assertEquals("Alpha Clock", clockAccountHeaderLabel(accountActive = true))
    }

    @Test
    fun incompleteAndMalformedSnapshotsCannotEraseClockState() {
        val patch = """{"version":1,"stopwatch":{"status":"reset","startedAtMs":null,"accumulatedMs":0,"laps":[],"revision":1,"updatedAtMs":1}}"""
        assertNotNull(ClockJsonCodec.parseSnapshot(patch))
        assertNull(ClockJsonCodec.parseSnapshot(patch, requireFull = true))
        assertNull(ClockJsonCodec.parseSnapshot("""{"version":1,"timers":[]}"""))
        assertNull(ClockJsonCodec.parseSnapshot("""{"version":1,"timers":[],"alarms":[{}],"world":[]}"""))
        assertNull(ClockJsonCodec.parseSnapshot("""{"version":1,"timers":[],"alarms":[{"id":"x","hour":30,"minute":2}],"world":[]}"""))
        assertNotNull(ClockJsonCodec.parseSnapshot("""{"version":1,"timers":[],"alarms":[],"world":[]}"""))
    }

    // spec/app/clock/alarms.md, "Alarms are bounded and keep valid wall times, repeat masks, snooze lengths, and ringing phases"
    @Test
    fun invalidAgentRowsCannotReplaceOrScheduleADisabledAlarm() = runTest {
        fun snapshot(fields: String, version: Int = 2) =
            """{"version":$version,"alarms":[{"id":"wake","hour":6,"minute":0,$fields}],"timers":[],"world":[]}"""
        var body = snapshot(""""enabled":false,"snoozeMinutes":9""", 1)
        val probe = FakeClockBrokerProbe { frame -> BrokerResponseFrame(frame.callId, 200, body) }
        val persistence = InMemoryClockPersistence()
        val scheduler = TrackingScheduler()
        val store = ClockStore(persistence, scheduler, wallClockMs = { 10_000L }, agentClient = ClockAgentClient(probe))
        assertTrue(store.syncWithAgent())
        val before = persistence.loadAlarms()
        assertFalse(before.single().enabled)
        assertEquals(9, before.single().snoozeMinutes)
        for (fields in listOf(
            "\"enabled\":\"false\"", "\"enabled\":null", "\"vibrate\":1", "\"missed\":\"false\"",
            "\"phase\":\"bad\"", "\"phase\":null", "\"enabled\":false,\"phase\":\"ringing\"",
            "\"phase\":\"snoozed\"", "\"phase\":\"snoozed\",\"snoozeUntilMs\":0",
            "\"fireAtMs\":-1", "\"snoozeUntilMs\":1.5", "\"updatedAtMs\":9007199254740992",
        )) {
            body = snapshot(fields)
            assertFalse(fields, store.syncWithAgent())
            assertEquals(before, persistence.loadAlarms())
            assertTrue(scheduler.scheduledAlarms.isEmpty())
        }
        val minimal = requireNotNull(ClockJsonCodec.parseSnapshot(snapshot("\"revision\":1"))).alarms.single()
        assertTrue(minimal.enabled)
        assertTrue(minimal.vibrate)
        assertFalse(minimal.missed)
        assertEquals(10, minimal.snoozeMinutes)
        assertEquals("idle", minimal.phase)
        body = snapshot(""""phase":"snoozed","fireAtMs":9000,"snoozeUntilMs":12345""")
        assertTrue(store.syncWithAgent())
        assertEquals(12_345L, scheduler.scheduledAlarms.getValue("wake").nextTriggerEpochMs)
    }

    // spec/app/clock/timers.md, "Timers are bounded and keep positive durations, non-negative remaining times, and coherent endpoints"
    @Test
    fun aRunningTimerNeedsAnEndAfterItsStart() {
        fun snapshot(end: String): String {
            val timer = """{"id":"t","durationMs":1000,"remainingMs":1,"status":"running","startedAtMs":1000$end}"""
            return """{"version":1,"alarms":[],"timers":[$timer],"world":[]}"""
        }
        for (end in listOf("", ",\"endAtMs\":null", ",\"endAtMs\":1000")) {
            assertNull(ClockJsonCodec.parseSnapshot(snapshot(end)))
        }
        assertNotNull(ClockJsonCodec.parseSnapshot(snapshot(",\"endAtMs\":1001")))
    }

    private fun String?.withWorld(cities: String = ""): String {
        val patch = requireNotNull(this)
        return if ("\"world\":" in patch) patch else patch.dropLast(1) + ""","world":[$cities]}"""
    }

    private class FakeClockBrokerProbe(
        var connected: Boolean = true,
        var handler: suspend (BrokerRequestFrame) -> BrokerResponseFrame? = { null },
    ) : BinderBrokerProbe {
        val requests = mutableListOf<BrokerRequestFrame>()
        override val isConnected: Boolean
            get() = connected

        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = connected
        override fun unbind() = Unit

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            requests += frame
            return handler(frame)
        }
    }

    private class TrackingScheduler : ClockAlertScheduler {
        var exactAllowed = true
        override fun canScheduleExactAlarms(): Boolean = exactAllowed

        val scheduledAlarms = LinkedHashMap<String, AlarmRecord>()
        val canceledAlarms = mutableListOf<String>()
        val scheduledTimers = LinkedHashMap<String, TimerRecord>()
        val canceledTimers = mutableListOf<String>()

        override fun scheduleAlarm(alarm: AlarmRecord) {
            scheduledAlarms[alarm.id] = alarm
        }

        override fun cancelAlarm(alarmId: String) {
            scheduledAlarms.remove(alarmId)
            canceledAlarms += alarmId
        }

        override fun scheduleTimer(timer: TimerRecord) {
            scheduledTimers[timer.id] = timer
        }

        override fun cancelTimer(timerId: String) {
            scheduledTimers.remove(timerId)
            canceledTimers += timerId
        }
    }

    // spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does"
    @Test
    fun restartingAnEmptyAgentRestoresThePhoneClockAndItsDeletionHistoryWithoutCancelingAlerts() = runTest {
        val now = 1_765_240_000_000L
        val persistence = InMemoryClockPersistence()
        val scheduler = TrackingScheduler()
        val alarm = """{"id":"alarm","hour":7,"minute":0,"phase":"snoozed","sound":"chime","snoozeUntilMs":${now + 60_000},"fireAtMs":${now + 60_000}}"""
        val timer = """{"id":"timer","durationMs":90000,"status":"running","endAtMs":${now + 90_000}}"""
        val deleted = (1..130).joinToString(",") { "\"old-$it\"" }
        var remote = """{"version":6,"alarms":[$alarm],"timers":[$timer],"world":[],"deletedAlarmIds":["gone"],"deletedTimerIds":[$deleted]}"""
        var accept = false
        val probe = FakeClockBrokerProbe { frame ->
            if (frame.method == "PUT" && accept) {
                remote = frame.bodyJson.withWorld()
                    .replace(""""alarms":[]""", """"alarms":[$alarm]""")
                    .replace(""""timers":[]""", """"timers":[$timer]""")
            }
            BrokerResponseFrame(frame.callId, 200, remote)
        }
        fun open() = ClockStore(persistence, scheduler, wallClockMs = { now }, agentClient = ClockAgentClient(probe))
        assertTrue(open().syncWithAgent())
        remote = """{"version":0,"alarms":[],"timers":[],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[]}"""
        assertNull(ClockJsonCodec.parseSnapshot("""{"alarms":[],"timers":[],"world":[]}""", requireFull = true))
        assertNull(ClockJsonCodec.parseSnapshot("""{"version":0,"alarms":[],"timers":[],"world":[],"deletedAlarmIds":[null]}"""))
        val reopened = open()
        assertFalse(reopened.syncWithAgent())
        assertEquals("alarm", persistence.loadAlarms().single().id)
        assertEquals("timer", persistence.loadTimers().single().id)
        assertTrue(scheduler.canceledAlarms.isEmpty())
        assertTrue(scheduler.canceledTimers.isEmpty())
        accept = true
        assertTrue(reopened.syncWithAgent())
        assertEquals(listOf("GET", "GET", "PUT", "GET", "PUT"), probe.requests.map { it.method })
        val restored = requireNotNull(ClockJsonCodec.parseSnapshot(remote))
        assertEquals("alarm", restored.alarms.single().id)
        assertEquals("snoozed", restored.alarms.single().phase)
        assertEquals("chime", restored.alarms.single().sound)
        assertEquals(now + 60_000, restored.alarms.single().snoozeUntilMs)
        assertEquals("timer", restored.timers.single().id)
        assertEquals(listOf("gone"), restored.deletedAlarmIds)
        assertEquals((3..130).map { "old-$it" }, restored.deletedTimerIds)
        assertEquals(now + 90_000, scheduler.scheduledTimers.getValue("timer").endEpochMs)

        val staleTimer = timer.replace("timer", "old-130")
        remote = """{"version":8,"alarms":[$alarm,{"id":"gone","hour":1,"minute":2}],"timers":[$timer,$staleTimer],"world":[]}"""
        assertTrue(open().syncWithAgent())
        val deletion = requireNotNull(ClockJsonCodec.parseSnapshot(probe.requests.last().bodyJson.withWorld()))
        assertTrue(deletion.alarms.isEmpty() && deletion.timers.isEmpty())
        val repaired = requireNotNull(ClockJsonCodec.parseSnapshot(remote))
        assertEquals(listOf("gone"), repaired.deletedAlarmIds)
        assertEquals(listOf("old-130"), repaired.deletedTimerIds)
        assertEquals("timer", repaired.timers.single().id)
        assertFalse("old-130" in scheduler.scheduledTimers)
        assertEquals("alarm", repaired.alarms.single().id)
        assertFalse("gone" in scheduler.scheduledAlarms)
    }

    // spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does"
    @Test
    fun aMissingAlarmReconcilesTheWholeClockAndNeverBlindlyRepeatsAnUncertainWrite() = runTest {
        for (outcome in listOf("timeout", "wrong", "uncorrelated", "failed", "reset", "deleted")) {
            val persistence = InMemoryClockPersistence()
            val untouched = """{"id":"tea","status":"paused","durationMs":120000,"remainingMs":31000}"""
            val missing = """{"error":"alarm_not_found"}"""
            var remote = """{"version":4,"alarms":[{"id":"wake","hour":6,"minute":0,"enabled":false}],"timers":[$untouched],"world":[]}"""
            val probe = FakeClockBrokerProbe { frame ->
                when (frame.method) {
                    "GET" -> BrokerResponseFrame(frame.callId, 200, remote)
                    "PATCH" -> when (outcome) {
                        "timeout" -> null
                        "wrong" -> BrokerResponseFrame(frame.callId, 404, """{"error":"route_not_found"}""")
                        "uncorrelated" -> BrokerResponseFrame("other", 404, missing)
                        "failed" -> BrokerResponseFrame(frame.callId, 500, missing)
                        else -> BrokerResponseFrame(frame.callId, 404, missing)
                    }
                    "PUT" -> BrokerResponseFrame(frame.callId, 200, frame.bodyJson.withWorld())
                    else -> error("Unexpected ${frame.method}")
                }
            }
            val events = mutableListOf<ClockSyncEvent>()
            val store = ClockStore(persistence, agentClient = ClockAgentClient(probe), onSyncEvent = { events += it })
            assertTrue(store.syncWithAgent())
            assertTrue(store.toggleAlarm("wake"))
            remote = if (outcome == "deleted") {
                """{"version":5,"alarms":[],"timers":[$untouched],"world":[],"deletedAlarmIds":["wake"]}"""
            } else """{"version":0,"alarms":[],"timers":[],"world":[]}"""
            assertEquals(outcome == "reset", store.pushSyncEvent(events.single()))
            val expected = when (outcome) {
                "reset" -> listOf("GET", "PATCH", "GET", "PUT")
                "deleted" -> listOf("GET", "PATCH", "GET")
                else -> listOf("GET", "PATCH")
            }
            assertEquals(expected, probe.requests.map { it.method })
            assertEquals("tea", persistence.loadTimers().single().id)
            assertEquals(outcome != "deleted", persistence.loadAlarms().singleOrNull()?.enabled == true)
        }
        val probe = FakeClockBrokerProbe()
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(agentClient = ClockAgentClient(probe), onSyncEvent = { events += it })
        requireNotNull(store.createAlarmDirectly(7, 0))
        assertFalse(store.pushSyncEvent(events.single()))
        assertEquals("POST", probe.requests.single().method)
    }

    // spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does"
    @Test
    fun aCreateReachingTheRestartedAgentFirstKeepsOtherAlertsAndRepairsOnlyMissingRows() = runTest {
        val now = 1_765_240_000_000L
        val alarm = """{"id":"wake","hour":7,"minute":0,"fireAtMs":${now + 120_000}}"""
        val old = """{"id":"old","durationMs":60000,"status":"running","endAtMs":${now + 60_000}}"""
        val city = """{"id":"tokyo","city":"Tokyo","timeZone":"Asia/Tokyo"}"""
        var remote = """{"version":5,"alarms":[$alarm],"timers":[$old],"world":[$city]}"""
        var created = ""
        val probe = FakeClockBrokerProbe { frame ->
            when (frame.method) {
                "GET" -> Unit
                "POST" -> remote = """{"version":1,"alarms":[],"timers":[$created],"world":[]}"""
                "PUT" -> {
                    val patch = requireNotNull(frame.bodyJson)
                    val repair = requireNotNull(ClockJsonCodec.parseSnapshot(patch))
                    assertTrue(repair.version > 5)
                    assertEquals("wake", repair.alarms.single().id)
                    assertEquals("old", repair.timers.single().id)
                    assertEquals("tokyo", repair.world.single().id)
                    remote = patch.replace(""""timers":[""", """"timers":[$created,""")
                }
                else -> error(frame.method)
            }
            BrokerResponseFrame(frame.callId, 200, remote)
        }
        val persistence = InMemoryClockPersistence()
        val scheduler = TrackingScheduler()
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(
            persistence, scheduler, wallClockMs = { now },
            agentClient = ClockAgentClient(probe), onSyncEvent = { events += it },
        )
        assertTrue(store.syncWithAgent())
        val added = requireNotNull(store.createAndStartTimer(90_000L))
        created = """{"id":"${added.id}","durationMs":90000,"status":"running","endAtMs":${added.endEpochMs}}"""
        assertTrue(store.pushSyncEvent(events.single()))
        assertEquals(listOf("GET", "POST", "GET", "PUT"), probe.requests.map { it.method })
        assertTrue(scheduler.canceledAlarms.isEmpty() && scheduler.canceledTimers.isEmpty())
        assertEquals("wake", persistence.loadAlarms().single().id)
        assertEquals(setOf("old", added.id), persistence.loadTimers().map { it.id }.toSet())
        assertEquals("tokyo", persistence.loadWorldCities().single().id)
    }

    // spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does"
    @Test
    fun aLowerVersionReadRetainsMissingRowsButHonorsTombstonesAndAnEmptyDeleteReply() = runTest {
        val persistence = InMemoryClockPersistence()
        val wake = """{"id":"wake","hour":7,"minute":0}"""
        val gone = """{"id":"gone","hour":8,"minute":0}"""
        val stale = """{"id":"stale","durationMs":60000}"""
        var remote = """{"version":8,"alarms":[$wake,$gone],"timers":[],"world":[],"deletedTimerIds":["stale"]}"""
        val probe = FakeClockBrokerProbe { frame ->
            when (frame.method) {
                "GET" -> Unit
                "PUT" -> {
                    remote = frame.bodyJson.withWorld()
                    val sent = requireNotNull(ClockJsonCodec.parseSnapshot(remote))
                    assertEquals("wake", sent.alarms.single().id)
                    assertTrue(sent.timers.isEmpty())
                    assertEquals(listOf("stale"), sent.deletedTimerIds)
                }
                "DELETE" -> remote = """{"version":2,"alarms":[],"timers":[],"world":[],"deletedAlarmIds":["wake"]}"""
                else -> error(frame.method)
            }
            BrokerResponseFrame(frame.callId, 200, remote)
        }
        val events = mutableListOf<ClockSyncEvent>()
        fun open() = ClockStore(persistence, agentClient = ClockAgentClient(probe), onSyncEvent = { events += it })
        assertTrue(open().syncWithAgent())
        remote = """{"version":1,"alarms":[],"timers":[$stale],"world":[],"deletedAlarmIds":["gone"]}"""
        val reopened = open()
        assertTrue(reopened.syncWithAgent())
        assertEquals("wake", persistence.loadAlarms().single().id)
        assertTrue(persistence.loadTimers().isEmpty())
        assertTrue(reopened.deleteAlarm("wake"))
        assertTrue(reopened.pushSyncEvent(events.single()))
        assertTrue(persistence.loadAlarms().isEmpty())
        assertEquals(listOf("GET", "GET", "PUT", "DELETE"), probe.requests.map { it.method })
    }

    // spec/app/clock/world.md, "Syncing from the resident agent admits only valid, unique, bounded city lists"
    @Test
    fun aTimerPushPreservesConcurrentCitiesButRemovingTheLastCitySendsAnEmptyList() = runTest {
        val tokyo = """{"id":"tokyo","city":"Tokyo","timeZone":"Asia/Tokyo"}"""
        val london = """{"id":"london","city":"London","timeZone":"Europe/London"}"""
        var remote = pausedClock(60_000L).replace(""""world":[]""", """"world":[$tokyo]""")
        val probe = FakeClockBrokerProbe { frame ->
            if (frame.method == "PUT") {
                val patch = requireNotNull(frame.bodyJson)
                remote = if (""""timers":[]""" in patch) {
                    val current = requireNotNull(ClockJsonCodec.parseSnapshot(remote))
                    assertTrue(""""worldBaseVersion":${current.version},""" in patch)
                    assertTrue(""""world":[]""" in patch)
                    patch.replace(""""timers":[]""", """"timers":[{"id":"tea","durationMs":60000,"remainingMs":120000,"status":"paused"}]""")
                } else {
                    assertFalse("\"world\"" in patch)
                    patch.withWorld("$tokyo,$london")
                }
            }
            BrokerResponseFrame(frame.callId, 200, remote)
        }
        val store = ClockStore(agentClient = ClockAgentClient(probe))
        assertTrue(store.syncWithAgent())
        assertTrue(store.addMinuteToTimer("tea"))
        assertTrue(store.syncWithAgent())
        assertEquals(listOf("tokyo", "london"), store.uiState.value.worldCities.map { it.id })
        assertTrue(store.removeWorldCity("london"))
        assertTrue(store.removeWorldCity("tokyo"))
        assertTrue(store.syncWithAgent())
        assertTrue(store.uiState.value.worldCities.isEmpty())
        assertEquals(120_000L, store.uiState.value.timers.single().remainingMs)
        assertEquals(2, probe.requests.count { it.method == "PUT" })
    }

    // spec/app/clock/alarms.md, "Snoozing a ringing alarm schedules it for its snooze duration in the future"
    @Test
    fun timerEditNeverResendsAnUnchangedSnoozedAlarmOrLosesItOnAnIncompleteAnswer() = runTest {
        val now = 1_765_000_000_000L
        val until = now + 240_000
        val persistence = InMemoryClockPersistence()
        val alarm = """{"id":"wake","hour":7,"minute":0,"phase":"snoozed","sound":"pulse","snoozeUntilMs":$until,"revision":4}"""
        val timer = """{"id":"tea","durationMs":90000,"status":"paused","remainingMs":60000}"""
        var answer = "incomplete"
        val probe = FakeClockBrokerProbe { frame ->
            val result = when (frame.method) {
                "GET" -> """{"version":6,"alarms":[$alarm],"timers":[$timer],"world":[]}"""
                "PUT" -> {
                    val patch = frame.bodyJson.withWorld()
                    val sent = requireNotNull(ClockJsonCodec.parseSnapshot(patch))
                    assertTrue(sent.alarms.isEmpty())
                    assertEquals(120_000L, sent.timers.single().remainingMs)
                    when (answer) {
                        "incomplete" -> patch
                        "old" -> """{"version":6,"alarms":[$alarm],"timers":[$timer],"world":[]}"""
                        else -> patch.replace(""""alarms":[]""", """"alarms":[$alarm]""")
                    }
                }
                else -> error(frame.method)
            }
            BrokerResponseFrame(frame.callId, 200, result)
        }
        val store = ClockStore(persistence, wallClockMs = { now }, agentClient = ClockAgentClient(probe))
        assertTrue(store.syncWithAgent())
        assertTrue(store.addMinuteToTimer("tea"))
        assertFalse(store.syncWithAgent())
        assertEquals(until, persistence.loadAlarms().single().nextTriggerEpochMs)
        answer = "old"
        assertFalse(store.syncWithAgent())
        assertEquals(120_000L, persistence.loadTimers().single().remainingMs)
        answer = "complete"
        assertTrue(store.syncWithAgent())
        assertEquals(3, probe.requests.count { it.method == "PUT" })
        assertEquals(until.toString(), persistence.loadMeta(snoozeKey("wake")))
        assertEquals("pulse", persistence.loadMeta(alarmSoundKey("wake")))
        assertTrue(store.deleteAlarm("wake"))
        assertNull(persistence.loadMeta(snoozeKey("wake")))
        assertNull(persistence.loadMeta(alarmSoundKey("wake")))
    }

    @Test
    fun syncPullsAgentCreatedTimerAlarmAndWorldCityAndCancelsRemovedTimer() = runTest {
        val nowMs = 1_765_240_000_000L
        var timerPresent = true
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            if (frame.method == "GET" && frame.path == ClockApiRoutes.BASE) {
                val timersJson = if (timerPresent) {
                    """[{"id":"agent-timer-3m","label":"Tea","durationMs":180000,"remainingMs":170000,"status":"running","startedAtMs":${nowMs - 10_000L},"endAtMs":${nowMs + 170_000L},"ringStartedAtMs":null,"revision":1,"updatedAtMs":$nowMs}]"""
                } else {
                    "[]"
                }
                val deletedTimersJson = if (timerPresent) "[]" else """["agent-timer-3m"]"""
                val alarmsJson = """[{"id":"agent-alarm-7am","hour":7,"minute":0,"daysMask":62,"label":"Morning","sound":"radar","vibrate":true,"enabled":true,"snoozeMinutes":10,"phase":"idle","fireAtMs":${nowMs + 3_600_000L},"snoozeUntilMs":null,"missed":false,"revision":1,"updatedAtMs":$nowMs}]"""
                val worldJson = """[{"id":"city-tokyo","city":"Tokyo","region":"Japan","timeZone":"Asia/Tokyo","order":0}]"""
                BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """{"version":${if (timerPresent) 2 else 3},"updatedAtMs":$nowMs,"alarms":$alarmsJson,"timers":$timersJson,"world":$worldJson,"deletedAlarmIds":[],"deletedTimerIds":$deletedTimersJson}""",
                )
            } else {
                BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val persistence = InMemoryClockPersistence()
        val scheduler = TrackingScheduler()
        val store = ClockStore(
            persistence = persistence,
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )

        assertTrue(store.syncWithAgent())
        val state = store.uiState.value
        assertEquals(1, state.timers.size)
        assertEquals("agent-timer-3m", state.timers.single().id)
        assertEquals("Tea", state.timers.single().label)
        assertEquals(TimerStatus.RUNNING, state.timers.single().status)
        assertEquals(170_000L, state.timers.single().remainingMs)
        assertTrue("agent-timer-3m" in scheduler.scheduledTimers)

        assertEquals(1, state.alarms.size)
        assertEquals("agent-alarm-7am", state.alarms.single().id)
        assertEquals(7, state.alarms.single().hour)
        assertTrue("agent-alarm-7am" in scheduler.scheduledAlarms)

        assertEquals(1, state.worldCities.size)
        assertEquals("Tokyo", state.worldCities.single().city)
        assertEquals("Asia/Tokyo", state.worldCities.single().timeZoneId)

        scheduler.exactAllowed = false
        store.tick()
        assertTrue(store.syncWithAgent())
        assertTrue(store.uiState.value.canScheduleExactAlarms)
        store.reloadFromPersistence()
        assertFalse(store.uiState.value.canScheduleExactAlarms)
        assertEquals("Tokyo", store.uiState.value.worldCities.single().city)

        timerPresent = false
        assertTrue(store.syncWithAgent())
        assertTrue(store.uiState.value.timers.isEmpty())
        assertTrue(persistence.loadTimers().isEmpty())
        assertTrue("agent-timer-3m" in scheduler.canceledTimers)
    }

    // spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer"
    @Test
    fun pausedExtensionRoundTripsOnGetAndPutAndRejectsInvalidSnapshotsBeforeWriting() = runTest {
        val now = 1_765_240_000_000L
        val persistence = InMemoryClockPersistence()
        var remote = """{"id":"tea","durationMs":86400000,"remainingMs":86400001,"status":"paused"}"""
        val probe = FakeClockBrokerProbe { frame ->
            val body = if (frame.method == "GET") {
                """{"version":1,"alarms":[],"timers":[$remote],"world":[]}"""
            } else frame.bodyJson.withWorld()
            BrokerResponseFrame(frame.callId, 200, body)
        }
        val store = ClockStore(persistence, wallClockMs = { now }, agentClient = ClockAgentClient(probe))
        assertTrue(store.syncWithAgent())
        assertEquals(86_400_001L, persistence.loadTimers().single().remainingMs)
        assertTrue(store.addMinuteToTimer("tea"))
        assertTrue(store.syncWithAgent())
        val put = probe.requests.single { it.method == "PUT" }
        val pushed = requireNotNull(ClockJsonCodec.parseSnapshot(put.bodyJson.withWorld())).timers.single()
        assertEquals(86_400_000L, pushed.durationMs)
        assertEquals(86_460_001L, pushed.remainingMs)
        assertEquals(pushed.remainingMs, persistence.loadTimers().single().remainingMs)
        remote = """{"id":"tea","durationMs":1000,"remainingMs":1,"status":"paused"}"""
        assertTrue(store.syncWithAgent())
        val kept = persistence.loadTimers()
        assertEquals(1L, kept.single().remainingMs)
        for (value in listOf("0", "-1", "1.5", "9007199254740992", (MAX_CLOCK_WIRE_MS - now + 1).toString())) {
            remote = """{"id":"tea","durationMs":1000,"remainingMs":$value,"status":"paused"}"""
            assertFalse(store.syncWithAgent())
            assertEquals(kept, persistence.loadTimers())
        }
        remote = """{"id":"tea","durationMs":86400001,"status":"ready"}"""
        assertFalse(store.syncWithAgent())
        assertEquals(kept, persistence.loadTimers())
    }

    // spec/app/clock/timers.md, "Timers are bounded and keep positive durations, non-negative remaining times, and coherent endpoints"
    @Test
    fun mergeCannotDropAnOfflineTimerToMakeRoomForRemoteTimers() = runTest {
        val persistence = InMemoryClockPersistence()
        val probe = FakeClockBrokerProbe { frame ->
            val rows = (1..16).joinToString(",") { """{"id":"$it","durationMs":60000,"status":"ready"}""" }
            BrokerResponseFrame(frame.callId, 200, """{"version":2,"alarms":[],"timers":[$rows],"world":[]}""")
        }
        val store = ClockStore(persistence, agentClient = ClockAgentClient(probe))
        val local = requireNotNull(store.createAndStartTimer(1_000L))
        assertFalse(store.syncWithAgent())
        assertEquals(listOf(local), persistence.loadTimers())
        assertEquals("GET", probe.requests.single().method)
        assertFalse(store.uiState.value.isSyncing)
        assertNotNull(store.uiState.value.statusBanner)
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun localTimerAlarmAndWorldMutationsPushToAgentRoutes() = runTest {
        var nowMs = 1_765_240_000_000L
        val remoteTimers = LinkedHashMap<String, String>()
        val remoteAlarms = LinkedHashMap<String, String>()
        val remoteWorld = LinkedHashMap<String, String>()
        var version = 1
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            version += 1
            val body = frame.bodyJson.orEmpty()
            when {
                frame.method == "POST" && frame.path == ClockApiRoutes.TIMERS -> {
                    val id = Regex("\"id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                    remoteTimers[id] = """{"id":"$id","label":"Eggs","durationMs":180000,"remainingMs":180000,"status":"running","startedAtMs":$nowMs,"endAtMs":${nowMs + 180_000L},"ringStartedAtMs":null,"revision":1,"updatedAtMs":$nowMs}"""
                }
                frame.method == "PATCH" && frame.path.startsWith(ClockApiRoutes.TIMERS + "/") -> {
                    val id = frame.path.removePrefix(ClockApiRoutes.TIMERS + "/")
                    val left = if (body.contains("\"pause\"")) 180000 else 240000
                    val state = if (body.contains("\"resume\"")) {
                        """"status":"running","startedAtMs":$nowMs,"endAtMs":${nowMs + left}"""
                    } else """"status":"paused","startedAtMs":null,"endAtMs":null"""
                    remoteTimers[id] = """{"id":"$id","label":"Eggs","durationMs":180000,"remainingMs":$left,$state,"ringStartedAtMs":null,"revision":$version,"updatedAtMs":$nowMs}"""
                }
                frame.method == "DELETE" && frame.path.startsWith(ClockApiRoutes.TIMERS + "/") -> {
                    val id = frame.path.removePrefix(ClockApiRoutes.TIMERS + "/")
                    remoteTimers.remove(id)
                }
                frame.method == "POST" && frame.path == ClockApiRoutes.ALARMS -> {
                    val id = Regex("\"id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                    remoteAlarms[id] = """{"id":"$id","hour":6,"minute":30,"daysMask":0,"label":"Flight","sound":"radar","vibrate":true,"enabled":true,"snoozeMinutes":10,"phase":"idle","fireAtMs":${nowMs + 3_600_000L},"snoozeUntilMs":null,"missed":false,"revision":1,"updatedAtMs":$nowMs}"""
                }
                frame.method == "POST" && frame.path.endsWith("/snooze") -> {
                    val id = frame.path.removePrefix(ClockApiRoutes.ALARMS + "/").removeSuffix("/snooze")
                    remoteAlarms[id] = """{"id":"$id","hour":6,"minute":30,"daysMask":0,"label":"Flight","sound":"radar","vibrate":true,"enabled":true,"snoozeMinutes":5,"phase":"snoozed","fireAtMs":${nowMs + 300_000L},"snoozeUntilMs":${nowMs + 300_000L},"missed":false,"revision":2,"updatedAtMs":$nowMs}"""
                }
                frame.method == "POST" && frame.path.endsWith("/dismiss") -> {
                    val id = frame.path.removePrefix(ClockApiRoutes.ALARMS + "/").removeSuffix("/dismiss")
                    remoteAlarms[id] = """{"id":"$id","hour":6,"minute":30,"daysMask":0,"label":"Flight","sound":"radar","vibrate":true,"enabled":false,"snoozeMinutes":10,"phase":"idle","fireAtMs":null,"snoozeUntilMs":null,"missed":false,"revision":3,"updatedAtMs":$nowMs}"""
                }
                frame.method == "DELETE" && frame.path.startsWith(ClockApiRoutes.ALARMS + "/") -> {
                    val id = frame.path.removePrefix(ClockApiRoutes.ALARMS + "/")
                    remoteAlarms.remove(id)
                }
                frame.method == "POST" && frame.path == ClockApiRoutes.WORLD -> {
                    val id = Regex("\"id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                    remoteWorld[id] = """{"id":"$id","city":"London","region":"United Kingdom","timeZone":"Europe/London","order":0}"""
                }
                frame.method == "DELETE" && frame.path.startsWith(ClockApiRoutes.WORLD + "/") -> {
                    val id = frame.path.removePrefix(ClockApiRoutes.WORLD + "/")
                    remoteWorld.remove(id)
                }
            }
            val snap = """{"version":$version,"updatedAtMs":$nowMs,"alarms":[${remoteAlarms.values.joinToString(",")}],"timers":[${remoteTimers.values.joinToString(",")}],"world":[${remoteWorld.values.joinToString(",")}],"deletedAlarmIds":[],"deletedTimerIds":[]}"""
            BrokerResponseFrame(frame.callId, 200, """{"snapshot":$snap}""")
        }
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
            onSyncEvent = { events += it },
        )

        val timer = requireNotNull(store.createAndStartTimer(180_000L, "Eggs"))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("POST", probe.requests.last().method)
        assertEquals(ClockApiRoutes.TIMERS, probe.requests.last().path)

        assertTrue(store.pauseTimer(timer.id))
        val paused = store.uiState.value.overview
        nowMs += 1_000L
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals(paused, store.uiState.value.overview)
        assertEquals("PATCH", probe.requests.last().method)
        assertEquals(ClockApiRoutes.timer(timer.id), probe.requests.last().path)
        assertTrue(probe.requests.last().bodyJson.orEmpty().contains("\"pause\""))

        assertTrue(store.addMinuteToTimer(timer.id))
        assertTrue(store.pushSyncEvent(events.last()))
        assertTrue(probe.requests.last().bodyJson.orEmpty().contains("\"add_time\""))
        assertEquals(180_000L, store.uiState.value.timers.single().durationMs)
        assertEquals(240_000L, store.uiState.value.timers.single().remainingMs)

        val teaCreated = nowMs - 500L
        remoteTimers["tea"] = """{"id":"tea","durationMs":60000,"status":"paused","remainingMs":60000,"updatedAtMs":$teaCreated}"""
        assertTrue(store.syncWithAgent())
        assertEquals(
            listOf("tea" to teaCreated, timer.id to timer.createdAtMs),
            store.uiState.value.timers.map { it.id to it.createdAtMs },
        )
        nowMs += 1_000L
        assertTrue(store.resumeTimer(timer.id))
        val resumed = store.uiState.value.overview
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals(resumed, store.uiState.value.overview)
        assertTrue(store.syncWithAgent())
        assertEquals(resumed, store.uiState.value.overview)

        assertTrue(store.deleteTimer(timer.id))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("DELETE", probe.requests.last().method)
        assertEquals(ClockApiRoutes.timer(timer.id), probe.requests.last().path)

        val alarm = requireNotNull(store.createAlarmDirectly(hour = 6, minute = 30, label = "Flight"))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("POST", probe.requests.last().method)
        assertEquals(ClockApiRoutes.ALARMS, probe.requests.last().path)

        assertTrue(store.triggerAlarmRinging(alarm.id))
        assertTrue(store.snoozeAlarm(alarm.id, overrideMinutes = 5))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals(ClockApiRoutes.alarmSnooze(alarm.id), probe.requests.last().path)

        assertTrue(store.dismissAlarm(alarm.id))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals(ClockApiRoutes.alarmDismiss(alarm.id), probe.requests.last().path)

        assertTrue(store.deleteAlarm(alarm.id))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("DELETE", probe.requests.last().method)
        assertEquals(ClockApiRoutes.alarm(alarm.id), probe.requests.last().path)

        val city = requireNotNull(store.addWorldCity("London", "United Kingdom", "Europe/London"))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("POST", probe.requests.last().method)
        assertEquals(ClockApiRoutes.WORLD, probe.requests.last().path)

        assertTrue(store.removeWorldCity(city.id))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("DELETE", probe.requests.last().method)
        assertEquals(ClockApiRoutes.worldCity(city.id), probe.requests.last().path)
    }

    @Test
    fun offlineMutationsPushMergedSnapshotViaPutOnReconnect() = runTest {
        val nowMs = 1_765_240_000_000L
        var putPayload: String? = null
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            when {
                frame.method == "GET" && frame.path == ClockApiRoutes.BASE -> {
                    val body = """{"version":1,"updatedAtMs":$nowMs,"alarms":[],"timers":[{"id":"remote-t1","label":"Old","durationMs":60000,"remainingMs":40000,"status":"paused","startedAtMs":null,"endAtMs":null,"ringStartedAtMs":null,"revision":1,"updatedAtMs":$nowMs}],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[]}"""
                    BrokerResponseFrame(frame.callId, 200, body)
                }
                frame.method == "PUT" && frame.path == ClockApiRoutes.BASE -> {
                    putPayload = frame.bodyJson
                    val parsed = requireNotNull(ClockJsonCodec.parseSnapshot(frame.bodyJson.withWorld()))
                    val timersJson = parsed.timers.joinToString(",") { t ->
                        """{"id":"${t.id}","label":"${t.label}","durationMs":${t.durationMs},"remainingMs":${t.remainingMs},"status":"${t.status}","startedAtMs":null,"endAtMs":${t.endAtMs ?: "null"},"ringStartedAtMs":null,"revision":${t.revision},"updatedAtMs":$nowMs}"""
                    }
                    val deletedJson = parsed.deletedTimerIds.joinToString(",") { "\"$it\"" }
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"version":2,"updatedAtMs":$nowMs,"alarms":[],"timers":[$timersJson],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[$deletedJson]}""",
                    )
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(
            persistence = persistence,
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )
        assertTrue(store.syncWithAgent())
        assertEquals(listOf("remote-t1"), store.uiState.value.timers.map { it.id })

        probe.connected = false
        assertFalse(store.syncWithAgent())
        assertTrue(store.deleteTimer("remote-t1"))
        val offlineTimer = requireNotNull(store.createAndStartTimer(300_000L, "Offline 5m"))

        val relaunched = ClockStore(
            persistence = persistence,
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )
        probe.connected = true
        assertTrue(relaunched.syncWithAgent())

        assertNotNull(putPayload)
        assertTrue(putPayload!!.contains(offlineTimer.id))
        assertTrue(putPayload!!.contains("remote-t1"))
        assertEquals(listOf(offlineTimer.id), relaunched.uiState.value.timers.map { it.id })
    }

    private fun pausedClock(remaining: Long, id: String = "tea") =
        """{"version":1,"alarms":[],"timers":[{"id":"$id","durationMs":60000,"remainingMs":$remaining,"status":"paused"}],"world":[]}"""

    // spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer"
    @Test
    fun anAddQueuedBehindAFetchIsSentOnceByTheMergedSnapshot() = runTest {
        val release = CompletableDeferred<Unit>()
        var remote = pausedClock(60_000L)
        var fetching = false
        val probe = FakeClockBrokerProbe { frame ->
            when (frame.method) {
                "GET" -> if (fetching) release.await()
                "PUT" -> remote = frame.bodyJson.withWorld()
                else -> error("Unexpected duplicate $frame")
            }
            BrokerResponseFrame(frame.callId, 200, remote)
        }
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(agentClient = ClockAgentClient(probe), onSyncEvent = { events += it })
        assertTrue(store.syncWithAgent())
        fetching = true
        val fetch = async(start = CoroutineStart.UNDISPATCHED) { store.syncWithAgent() }
        assertFalse(fetch.isCompleted)
        assertTrue(store.addMinuteToTimer("tea"))
        val push = async(start = CoroutineStart.UNDISPATCHED) { store.pushSyncEvent(events.single()) }
        assertFalse(push.isCompleted)
        release.complete(Unit)
        assertTrue(fetch.await())
        assertTrue(push.await())
        assertEquals(listOf("GET", "GET", "PUT"), probe.requests.map { it.method })
        assertEquals(120_000L, requireNotNull(ClockJsonCodec.parseSnapshot(remote)).timers.single().remainingMs)
        assertEquals(120_000L, store.uiState.value.timers.single().remainingMs)
    }

    // spec/app/clock/timers.md, "Adding time extends a running or paused timer and restarts a ringing timer"
    @Test
    fun lateAcknowledgementsCannotClearANewerAddOrDeletion() = runTest {
        for (method in listOf("PATCH", "PUT")) for (delete in listOf(false, true)) {
            val release = CompletableDeferred<Unit>()
            var remote = pausedClock(60_000L)
            val probe = FakeClockBrokerProbe { frame ->
                when (frame.method) {
                    "GET" -> Unit
                    "PATCH" -> remote = pausedClock(120_000L)
                    "PUT" -> remote = frame.bodyJson.withWorld()
                    else -> error("Unexpected $frame")
                }
                if (frame.method == method) release.await()
                BrokerResponseFrame(frame.callId, 200, remote)
            }
            val persistence = InMemoryClockPersistence()
            val events = mutableListOf<ClockSyncEvent>()
            val store = ClockStore(persistence, agentClient = ClockAgentClient(probe), onSyncEvent = { events += it })
            assertTrue(store.syncWithAgent())
            assertTrue(store.addMinuteToTimer("tea"))
            val sending = async(start = CoroutineStart.UNDISPATCHED) {
                if (method == "PUT") store.syncWithAgent() else store.pushSyncEvent(events.single())
            }
            assertFalse(sending.isCompleted)
            assertTrue(if (delete) store.deleteTimer("tea") else store.addMinuteToTimer("tea"))
            release.complete(Unit)
            assertFalse(sending.await())
            assertFalse(store.uiState.value.isSyncing)
            val expected = if (delete) emptyList() else listOf(180_000L)
            assertEquals(expected, persistence.loadTimers().map { it.remainingMs })
            assertTrue(store.pushSyncEvent(events.last()))
            val saved = requireNotNull(ClockJsonCodec.parseSnapshot(remote))
            assertEquals(expected, saved.timers.map { it.remainingMs })
            assertEquals(delete, "tea" in saved.deletedTimerIds)
            assertEquals(if (method == "PATCH") 1 else 0, probe.requests.count { it.method == "PATCH" })
        }
    }

    // spec/app/clock/alarms.md, "A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does"
    @Test
    fun deletingATimerWhileItsCreateIsInFlightSurvivesRelaunch() = runTest {
        val release = CompletableDeferred<Unit>()
        val persistence = InMemoryClockPersistence()
        var remote = ""
        val probe = FakeClockBrokerProbe { frame ->
            when (frame.method) {
                "POST" -> release.await()
                "GET" -> Unit
                "PUT" -> remote = frame.bodyJson.withWorld()
                else -> error("Unexpected $frame")
            }
            BrokerResponseFrame(frame.callId, 200, remote)
        }
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(persistence, agentClient = ClockAgentClient(probe), onSyncEvent = { events += it })
        val timer = requireNotNull(store.createAndStartTimer(60_000L))
        remote = pausedClock(60_000L, timer.id)
        val sending = async(start = CoroutineStart.UNDISPATCHED) { store.pushSyncEvent(events.single()) }
        assertFalse(sending.isCompleted)
        assertTrue(store.deleteTimer(timer.id))
        release.complete(Unit)
        assertFalse(sending.await())
        assertTrue(persistence.loadTimers().isEmpty())
        val reopened = ClockStore(persistence, agentClient = ClockAgentClient(probe))
        assertTrue(reopened.syncWithAgent())
        assertEquals(listOf("POST", "GET", "PUT"), probe.requests.map { it.method })
        val saved = requireNotNull(ClockJsonCodec.parseSnapshot(remote))
        assertTrue(saved.timers.isEmpty())
        assertEquals(listOf(timer.id), saved.deletedTimerIds)
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun elapsedRemoteRunningTimerTransitionsToRingingOnSync() = runTest {
        val nowMs = 1_765_240_100_000L
        val expiredAt = nowMs - 3_600_000L
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            val body = """{"version":4,"updatedAtMs":$nowMs,"alarms":[],"timers":[{"id":"expired-t","label":"Done","durationMs":60000,"remainingMs":1000,"status":"running","startedAtMs":${expiredAt - 60_000L},"endAtMs":$expiredAt,"ringStartedAtMs":null,"revision":1,"updatedAtMs":${expiredAt - 60_000L}}],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[]}"""
            BrokerResponseFrame(frame.callId, 200, body)
        }
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )

        assertTrue(store.syncWithAgent())
        val timer = store.uiState.value.timers.single()
        assertEquals(TimerStatus.RINGING, timer.status)
        assertEquals(0L, timer.remainingMs)
        assertEquals(expiredAt, timer.endEpochMs)
    }

    @Test
    fun offlineEditedAlarmAndTimerBumpRevisionAboveRemoteOnPutSync() = runTest {
        val nowMs = 1_765_240_000_000L
        var putPayload: String? = null
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            when {
                frame.method == "GET" && frame.path == ClockApiRoutes.BASE -> {
                    val body = """{"version":5,"updatedAtMs":$nowMs,"alarms":[{"id":"remote-a1","hour":7,"minute":30,"daysMask":0,"label":"Gym","sound":"radar","vibrate":true,"enabled":true,"snoozeMinutes":10,"phase":"idle","fireAtMs":${nowMs + 3_600_000L},"snoozeUntilMs":null,"missed":false,"revision":4,"updatedAtMs":$nowMs}],"timers":[{"id":"remote-t2","label":"Pasta","durationMs":300000,"remainingMs":240000,"status":"running","startedAtMs":${nowMs - 60_000L},"endAtMs":${nowMs + 240_000L},"ringStartedAtMs":null,"revision":3,"updatedAtMs":$nowMs}],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[]}"""
                    BrokerResponseFrame(frame.callId, 200, body)
                }
                frame.method == "PUT" && frame.path == ClockApiRoutes.BASE -> {
                    val reply = frame.bodyJson.withWorld()
                    putPayload = reply
                    BrokerResponseFrame(frame.callId, 200, reply)
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(
            persistence = persistence,
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )
        assertTrue(store.syncWithAgent())

        probe.connected = false
        assertTrue(store.toggleAlarm("remote-a1"))
        assertTrue(store.pauseTimer("remote-t2"))

        val relaunched = ClockStore(
            persistence = persistence,
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )
        probe.connected = true
        assertTrue(relaunched.syncWithAgent())

        val pushed = requireNotNull(ClockJsonCodec.parseSnapshot(putPayload))
        val pushedAlarm = pushed.alarms.single { it.id == "remote-a1" }
        val pushedTimer = pushed.timers.single { it.id == "remote-t2" }
        assertTrue(pushedAlarm.revision > 4)
        assertFalse(pushedAlarm.enabled)
        assertTrue(pushedTimer.revision > 3)
        assertEquals("paused", pushedTimer.status)
    }

    @Test
    fun syncPullsAgentStopwatchAndPushesLocalStartLapPauseResetViaPut() = runTest {
        var nowMs = 1_765_240_000_000L
        var monoMs = 50_000L
        var remoteStopwatchJson =
            """{"status":"running","startedAtMs":${nowMs - 4_000L},"accumulatedMs":1000,"laps":[{"number":1,"totalMs":2500,"splitMs":2500}],"revision":2,"updatedAtMs":${nowMs - 4_000L}}"""
        val putBodies = mutableListOf<String>()
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            when {
                frame.method == "GET" && frame.path == ClockApiRoutes.BASE -> {
                    val body = """{"version":6,"updatedAtMs":$nowMs,"alarms":[],"timers":[],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[],"stopwatch":$remoteStopwatchJson}"""
                    BrokerResponseFrame(frame.callId, 200, body)
                }
                frame.method == "PUT" && frame.path == ClockApiRoutes.BASE -> {
                    val raw = frame.bodyJson.orEmpty()
                    putBodies += raw
                    val parsed = requireNotNull(ClockJsonCodec.parseSnapshot(raw))
                    val sw = requireNotNull(parsed.stopwatch)
                    remoteStopwatchJson = ClockJsonCodec.encodeStopwatch(sw)
                    val body = """{"version":${parsed.version + 1},"updatedAtMs":$nowMs,"alarms":[],"timers":[],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[],"stopwatch":$remoteStopwatchJson}"""
                    BrokerResponseFrame(frame.callId, 200, body)
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            monotonicClockMs = { monoMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
            onSyncEvent = { events += it },
        )

        assertTrue(store.syncWithAgent())
        val pulled = store.uiState.value.stopwatch
        assertTrue(pulled.isRunning)
        assertEquals(5_000L, pulled.currentElapsedMs)
        assertEquals(1, pulled.laps.size)
        assertEquals(2_500L, pulled.laps.single().totalElapsedMs)

        nowMs += 3_000L
        monoMs += 3_000L
        val lap2 = requireNotNull(store.recordStopwatchLap())
        assertEquals(2, lap2.number)
        assertEquals(8_000L, lap2.totalElapsedMs)
        assertEquals(5_500L, lap2.lapDurationMs)
        assertEquals(ClockSyncEvent.SyncStopwatch, events.last())
        assertTrue(store.pushSyncEvent(events.last()))

        val pushedLap = requireNotNull(ClockJsonCodec.parseSnapshot(putBodies.last())?.stopwatch)
        assertEquals("running", pushedLap.status)
        assertEquals(listOf(1, 2), pushedLap.laps.map { it.number })
        assertEquals(listOf(2_500L, 8_000L), pushedLap.laps.map { it.totalMs })
        assertEquals(listOf(2_500L, 5_500L), pushedLap.laps.map { it.splitMs })
        assertEquals(3, pushedLap.revision)

        nowMs += 2_000L
        monoMs += 2_000L
        store.pauseStopwatch()
        assertTrue(store.pushSyncEvent(events.last()))
        val pushedPaused = requireNotNull(ClockJsonCodec.parseSnapshot(putBodies.last())?.stopwatch)
        assertEquals("paused", pushedPaused.status)
        assertEquals(null, pushedPaused.startedAtMs)
        assertEquals(10_000L, pushedPaused.accumulatedMs)
        assertEquals(4, pushedPaused.revision)

        nowMs += 1_000L
        store.resetStopwatch()
        assertTrue(store.pushSyncEvent(events.last()))
        val pushedReset = requireNotNull(ClockJsonCodec.parseSnapshot(putBodies.last())?.stopwatch)
        assertEquals("reset", pushedReset.status)
        assertEquals(null, pushedReset.startedAtMs)
        assertEquals(0L, pushedReset.accumulatedMs)
        assertTrue(pushedReset.laps.isEmpty())
        assertEquals(5, pushedReset.revision)
    }

    @Test
    fun offlineStopwatchChangeSurvivesRelaunchAndBumpsRevisionAboveRemoteOnSync() = runTest {
        var nowMs = 1_765_240_000_000L
        var monoMs = 20_000L
        var putPayload: String? = null
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            when {
                frame.method == "GET" && frame.path == ClockApiRoutes.BASE -> {
                    val body = """{"version":3,"updatedAtMs":$nowMs,"alarms":[],"timers":[],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[],"stopwatch":{"status":"reset","startedAtMs":null,"accumulatedMs":0,"laps":[],"revision":5,"updatedAtMs":$nowMs}}"""
                    BrokerResponseFrame(frame.callId, 200, body)
                }
                frame.method == "PUT" && frame.path == ClockApiRoutes.BASE -> {
                    val reply = frame.bodyJson.withWorld()
                    putPayload = reply
                    BrokerResponseFrame(frame.callId, 200, reply)
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val persistence = InMemoryClockPersistence()
        val store = ClockStore(
            persistence = persistence,
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            monotonicClockMs = { monoMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )
        assertTrue(store.syncWithAgent())

        probe.connected = false
        store.startStopwatch()
        nowMs += 4_500L
        monoMs += 4_500L
        store.pauseStopwatch()

        val relaunched = ClockStore(
            persistence = persistence,
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            monotonicClockMs = { monoMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )
        assertEquals(4_500L, relaunched.uiState.value.stopwatch.currentElapsedMs)
        probe.connected = true
        assertTrue(relaunched.syncWithAgent())

        val pushed = requireNotNull(ClockJsonCodec.parseSnapshot(putPayload)?.stopwatch)
        assertEquals("paused", pushed.status)
        assertEquals(4_500L, pushed.accumulatedMs)
        assertTrue(pushed.revision > 5)
    }

    @Test
    fun stopwatchCodecRejectsMalformedRecordsAndPushRetriesHigherRemoteRevision() = runTest {
        val nowMs = 1_765_240_000_000L
        assertEquals(
            null,
            ClockJsonCodec.parseStopwatch("""{"status":"reset","startedAtMs":null,"accumulatedMs":500,"laps":[],"revision":1,"updatedAtMs":$nowMs}"""),
        )
        assertEquals(
            null,
            ClockJsonCodec.parseStopwatch("""{"status":"running","startedAtMs":null,"accumulatedMs":0,"laps":[],"revision":1,"updatedAtMs":$nowMs}"""),
        )
        assertEquals(
            null,
            ClockJsonCodec.parseStopwatch("""{"status":"paused","startedAtMs":null,"accumulatedMs":1000,"laps":[{"number":1,"totalMs":2000,"splitMs":2000}],"revision":1,"updatedAtMs":$nowMs}"""),
        )

        var remoteRev = 4
        var remoteStatus = "paused"
        val putRevs = mutableListOf<Int>()
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            if (frame.method == "PUT" && frame.path == ClockApiRoutes.BASE) {
                val parsed = requireNotNull(ClockJsonCodec.parseSnapshot(frame.bodyJson))
                val incoming = requireNotNull(parsed.stopwatch)
                putRevs += incoming.revision
                if (incoming.revision > remoteRev) {
                    remoteRev = incoming.revision
                    remoteStatus = incoming.status
                }
                val startedField = if (remoteStatus == "running") nowMs.toString() else "null"
                val body = """{"version":${parsed.version + 1},"updatedAtMs":$nowMs,"alarms":[],"timers":[],"world":[],"deletedAlarmIds":[],"deletedTimerIds":[],"stopwatch":{"status":"$remoteStatus","startedAtMs":$startedField,"accumulatedMs":0,"laps":[],"revision":$remoteRev,"updatedAtMs":$nowMs}}"""
                BrokerResponseFrame(frame.callId, 200, body)
            } else {
                BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val events = mutableListOf<ClockSyncEvent>()
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            scheduler = TrackingScheduler(),
            wallClockMs = { nowMs },
            monotonicClockMs = { 10_000L },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
            onSyncEvent = { events += it },
        )

        store.startStopwatch()
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals(listOf(1, 5), putRevs)
        assertEquals("running", remoteStatus)
        assertTrue(store.uiState.value.stopwatch.isRunning)
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun localTickCannotRestartATimerDismissedByNotification() {
        for (alreadyRinging in listOf(false, true)) {
            var now = 1_765_000_000_000L
            val running = TimerRecord(
                id = "bell", durationMs = 10_000L, remainingMs = 1_000L,
                endEpochMs = now + 1_000L, status = TimerStatus.RUNNING,
            )
            val persistence = InMemoryClockPersistence().apply { upsertTimer(running) }
            val store = ClockStore(persistence, wallClockMs = { now })
            now = running.endEpochMs
            persistence.upsertTimer(running.at(now))
            if (alreadyRinging) {
                store.tick()
                assertEquals("bell", store.uiState.value.ringingAlert?.id)
            }
            val receiver = ClockStore(persistence, wallClockMs = { now }, advanceTimersOnOpen = false)
            assertTrue(ClockAlarmReceiver.applyControl(receiver, "bell", "TIMER", now, false))
            store.tick()
            val reset = running.copy(status = TimerStatus.IDLE, remainingMs = running.durationMs, endEpochMs = 0L)
            assertEquals(reset, persistence.loadTimers().single())
            assertEquals(reset, store.uiState.value.timers.single())
            assertNull(store.uiState.value.ringingAlert)
        }
    }

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    @Test
    fun localTickReflectsOnlyTheCurrentOwnersNotificationSnooze() {
        val now = 1_765_000_000_000L
        val ringing = AlarmRecord("wake", 6, 0, nextTriggerEpochMs = now, isRinging = true)
        val persistence = InMemoryClockPersistence().apply { upsertAlarm(ringing) }
        val other = InMemoryClockPersistence().apply { upsertAlarm(ringing) }
        val store = ClockStore(persistence, wallClockMs = { now })
        assertTrue(store.updateAlarmDraftLabel(store.openNewAlarmDraft(), "Unsaved"))
        for (storage in listOf(other, persistence)) {
            val receiver = ClockStore(storage, wallClockMs = { now }, advanceTimersOnOpen = false)
            assertTrue(ClockAlarmReceiver.applyControl(receiver, "wake", "ALARM", now, true))
            store.tick()
            assertEquals(persistence.loadAlarms(), store.uiState.value.alarms)
            assertEquals(storage === other, store.uiState.value.ringingAlert != null)
            assertEquals("Unsaved", store.uiState.value.alarmDraft?.label)
        }
        assertEquals(now + 600_000L, store.uiState.value.alarms.single().nextTriggerEpochMs)
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun anAlarmFiringWhileClockIsOpenShowsItsRingAndCanBeDismissed() {
        var now = 1_765_000_000_000L
        val due = now + 60_000L
        val waiting = AlarmRecord("wake", 6, 0, nextTriggerEpochMs = due)
        val persistence = InMemoryClockPersistence().apply { upsertAlarm(waiting) }
        val store = ClockStore(persistence, wallClockMs = { now }, zoneProvider = { ZoneOffset.UTC })
        now = due
        store.tick()
        assertNull(store.uiState.value.ringingAlert)
        persistence.upsertAlarm(waiting.copy(isRinging = true))
        store.tick()
        assertEquals(due, store.uiState.value.ringingAlert?.occurrenceMs)
        assertTrue(store.dismissAlarm("wake"))
        assertFalse(persistence.loadAlarms().single().enabled)
    }

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    @Test
    fun notificationEditsSurviveAConcurrentFetchReloadAndOtherPendingWork() = runTest {
        for (intervening in listOf("none", "reload", "write", "tick")) {
            val now = 1_765_000_000_000L
            val alarm = """{"id":"wake","hour":6,"minute":0,"phase":"ringing","fireAtMs":$now}"""
            val bell = """{"id":"bell","durationMs":10000,"status":"ringing","ringStartedAtMs":$now}"""
            val tea = """{"id":"tea","durationMs":60000,"status":"paused","remainingMs":30000}"""
            val remote = """{"version":4,"alarms":[$alarm],"timers":[$bell,$tea],"world":[]}"""
            val release = CompletableDeferred<Unit>()
            var wait = false
            val probe = FakeClockBrokerProbe { frame ->
                val reply = when (frame.method) {
                    "GET" -> {
                        if (wait) release.await()
                        remote
                    }
                    "PUT" -> frame.bodyJson.withWorld()
                    else -> error(frame.method)
                }
                BrokerResponseFrame(frame.callId, 200, reply)
            }
            val persistence = InMemoryClockPersistence()
            val store = ClockStore(persistence, wallClockMs = { now }, agentClient = ClockAgentClient(probe))
            fun receiver() = ClockStore(persistence, wallClockMs = { now }, advanceTimersOnOpen = false)
            assertTrue(store.syncWithAgent())
            assertTrue(store.addMinuteToTimer("tea"))
            assertTrue(store.updateAlarmDraftLabel(store.openNewAlarmDraft(), "Unsaved"))
            wait = true
            val fetch = async(start = CoroutineStart.UNDISPATCHED) { store.syncWithAgent() }
            assertFalse(fetch.isCompleted)
            assertTrue(ClockAlarmReceiver.applyControl(receiver(), "wake", "ALARM", now, true))
            assertTrue(ClockAlarmReceiver.applyControl(receiver(), "bell", "TIMER", now, false))
            when (intervening) {
                "reload" -> store.reloadFromPersistence()
                "tick" -> store.tick()
                "write" -> assertTrue(store.addMinuteToTimer("tea"))
            }
            release.complete(Unit)
            assertTrue(fetch.await())
            val sent = requireNotNull(ClockJsonCodec.parseSnapshot(probe.requests.single { it.method == "PUT" }.bodyJson.withWorld()))
            assertEquals("snoozed", sent.alarms.single().phase)
            assertEquals(now + 600_000L, sent.alarms.single().snoozeUntilMs)
            assertEquals("ready", sent.timers.single { it.id == "bell" }.status)
            assertEquals(if (intervening == "write") 150_000L else 90_000L, sent.timers.single { it.id == "tea" }.remainingMs)
            assertNull(store.uiState.value.ringingAlert)
            assertEquals("Unsaved", store.uiState.value.alarmDraft?.label)
        }
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun aNotificationDismissalInvalidatesOnlyItsOwnStoresOutstandingWrite() = runTest {
        for (method in listOf("PATCH", "PUT")) for (sameOwner in listOf(false, true)) {
            val now = 1_765_000_000_000L
            val bell = """{"id":"bell","durationMs":10000,"status":"ringing","ringStartedAtMs":$now}"""
            val remote = pausedClock(60_000L).replace(""""timers":[""", """"timers":[$bell,""")
            val release = CompletableDeferred<Unit>()
            val probe = FakeClockBrokerProbe { frame ->
                val reply = when {
                    frame.method == "GET" -> remote
                    !release.isCompleted -> {
                        assertEquals(method, frame.method)
                        release.await()
                        remote.replace(""""version":1""", """"version":2""").replace(""""remainingMs":60000""", """"remainingMs":120000""")
                    }
                    frame.method == "PUT" -> frame.bodyJson.withWorld()
                    else -> error(frame.method)
                }
                BrokerResponseFrame(frame.callId, 200, reply)
            }
            val persistence = InMemoryClockPersistence()
            val events = mutableListOf<ClockSyncEvent>()
            val store = ClockStore(
                persistence, wallClockMs = { now }, agentClient = ClockAgentClient(probe), onSyncEvent = { events += it },
            )
            assertTrue(store.syncWithAgent())
            assertTrue(store.addMinuteToTimer("tea"))
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                if (method == "PATCH") store.pushSyncEvent(events.single()) else store.syncWithAgent()
            }
            assertFalse(pending.isCompleted)
            val storage = if (sameOwner) persistence else InMemoryClockPersistence().apply {
                upsertTimer(persistence.loadTimers().single { it.id == "bell" })
            }
            val receiver = ClockStore(storage, wallClockMs = { now }, advanceTimersOnOpen = false)
            assertTrue(ClockAlarmReceiver.applyControl(receiver, "bell", "TIMER", now, false))
            release.complete(Unit)
            assertEquals(!sameOwner, pending.await())
            if (sameOwner) assertTrue(store.syncWithAgent())
            val kept = persistence.loadTimers()
            assertEquals(if (sameOwner) TimerStatus.IDLE else TimerStatus.RINGING, kept.single { it.id == "bell" }.status)
            assertEquals(120_000L, kept.single { it.id == "tea" }.remainingMs)
        }
    }

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    @Test
    fun anIncompleteAlarmReplyCannotEraseTheLocalSnoozeOrDismissal() = runTest {
        for (snooze in listOf(false, true)) {
            val now = 1_765_000_000_000L
            val alarm = """{"id":"wake","hour":6,"minute":0,"phase":"ringing","fireAtMs":$now}"""
            val probe = FakeClockBrokerProbe { frame ->
                val reply = when (frame.method) {
                    "GET" -> """{"version":4,"alarms":[$alarm],"timers":[],"world":[]}"""
                    "POST" -> """{"version":5,"alarms":[],"timers":[],"world":[]}"""
                    "PUT" -> frame.bodyJson.withWorld()
                    else -> error(frame.method)
                }
                BrokerResponseFrame(frame.callId, 200, reply)
            }
            val events = mutableListOf<ClockSyncEvent>()
            val store = ClockStore(wallClockMs = { now }, agentClient = ClockAgentClient(probe), onSyncEvent = { events += it })
            assertTrue(store.syncWithAgent())
            assertTrue(if (snooze) store.snoozeAlarm("wake") else store.dismissAlarm("wake"))
            val committed = store.uiState.value.alarms.single()
            assertFalse(store.pushSyncEvent(events.single()))
            assertTrue(store.syncWithAgent())
            assertEquals(committed, store.uiState.value.alarms.single())
            assertEquals(listOf("GET", "POST", "GET", "PUT"), probe.requests.map { it.method })
        }
    }

    // spec/app/clock/stopwatch.md, "Start, pause, resume, lap, reset, and reopen keep elapsed time and laps consistent"
    @Test
    fun aMissingOrRejectedStopwatchRetryKeepsTheLocalStartAcrossRelaunch() = runTest {
        for (outcome in listOf("timeout", "missing", "rejected")) {
            val now = 1_765_000_000_000L
            val old = """{"status":"reset","startedAtMs":null,"accumulatedMs":0,"laps":[],"revision":4,"updatedAtMs":$now}"""
            val empty = """{"version":10,"alarms":[],"timers":[],"world":[]}"""
            val prior = empty.dropLast(1) + ""","stopwatch":$old}"""
            var writes = 0
            val probe = FakeClockBrokerProbe request@{ frame ->
                if (frame.method == "PUT") writes++
                val reply = when {
                    frame.method == "GET" || writes == 1 -> prior
                    writes == 3 && outcome == "missing" -> empty.replace("10", "12")
                    writes > 2 -> frame.bodyJson.withWorld()
                    outcome == "timeout" -> return@request null
                    outcome == "missing" -> empty.replace("10", "12")
                    else -> prior.replace(""""version":10""", """"version":12""")
                }
                BrokerResponseFrame(frame.callId, 200, reply)
            }
            val persistence = InMemoryClockPersistence()
            val events = mutableListOf<ClockSyncEvent>()
            fun open() = ClockStore(
                persistence, wallClockMs = { now }, agentClient = ClockAgentClient(probe), onSyncEvent = { events += it },
            )
            val store = open()
            store.startStopwatch()
            assertFalse(store.pushSyncEvent(events.single()))
            assertTrue(store.uiState.value.stopwatch.isRunning)
            val reopened = open()
            if (outcome == "missing") {
                assertFalse(reopened.syncWithAgent())
                assertTrue(reopened.uiState.value.stopwatch.isRunning)
            }
            assertTrue(reopened.syncWithAgent())
            assertTrue(reopened.uiState.value.stopwatch.isRunning)
            assertEquals(if (outcome == "missing") 4 else 3, writes)
        }
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun repeatedInactiveSnapshotsCancelEachDeadlineOnceAndRecheckOnRestart() = runTest {
        val now = 1_765_240_100_000L
        val disk = InMemoryClockPersistence()
        val scheduler = TrackingScheduler()
        var ringing = true
        val probe = FakeClockBrokerProbe { frame ->
            val phase = if (ringing) "ringing" else "idle"
            val alarm = """{"id":"alarm","hour":7,"minute":0,"phase":"$phase","enabled":$ringing,"fireAtMs":$now}"""
            val timer = if (ringing) {
                """{"id":"tea","durationMs":60000,"status":"ringing","endAtMs":$now,"ringStartedAtMs":$now}"""
            } else {
                """{"id":"tea","durationMs":60000,"status":"ready"}"""
            }
            val body = """{"version":2,"alarms":[$alarm],"timers":[$timer],"world":[]}"""
            BrokerResponseFrame(frame.callId, 200, body)
        }
        fun open() = ClockStore(disk, scheduler, wallClockMs = { now }, agentClient = ClockAgentClient(probe))
        val store = open()
        assertTrue(store.syncWithAgent())
        assertTrue(store.uiState.value.alarms.single().isRinging)
        assertEquals(TimerStatus.RINGING, store.uiState.value.timers.single().status)
        ringing = false
        repeat(3) { assertTrue(store.syncWithAgent()) }
        assertEquals(listOf("alarm"), scheduler.canceledAlarms)
        assertEquals(listOf("tea"), scheduler.canceledTimers)
        assertTrue(open().syncWithAgent())
        assertEquals(listOf("alarm", "alarm"), scheduler.canceledAlarms)
        assertEquals(listOf("tea", "tea"), scheduler.canceledTimers)
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test
    fun remoteDismissStopsPlaybackAndOldAlarmsSettleWithoutSilencingTimers() = runTest {
        val nowMs = 1_765_240_100_000L
        val staleMs = nowMs - ClockStore.MAX_RINGING_AGE_MS - 60_000L
        var remotePhase = "ringing"
        var remoteTimerId = "agent-t1"
        var remoteRingAtMs = nowMs - 5_000L
        var includeOneShotStale = false
        var deleteTimer = false
        val scheduledAlarms = mutableListOf<AlarmRecord>()
        val canceledAlarmIds = mutableListOf<String>()
        val canceledTimerIds = mutableListOf<String>()
        val scheduler = object : ClockAlertScheduler {
            override fun canScheduleExactAlarms(): Boolean = true
            override fun scheduleAlarm(alarm: AlarmRecord) {
                scheduledAlarms += alarm
            }
            override fun cancelAlarm(alarmId: String) {
                canceledAlarmIds += alarmId
            }
            override fun scheduleTimer(timer: TimerRecord) {}
            override fun cancelTimer(timerId: String) {
                canceledTimerIds += timerId
            }
        }
        val probe = FakeClockBrokerProbe(connected = true) { frame ->
            val alarmsJson = buildString {
                append("""[{"id":"agent-a1","hour":7,"minute":0,"daysMask":62,"label":"Morning","sound":"radar","vibrate":true,"enabled":true,"snoozeMinutes":10,"phase":"$remotePhase","fireAtMs":$remoteRingAtMs,"snoozeUntilMs":null,"missed":false,"revision":2,"updatedAtMs":$remoteRingAtMs}""")
                if (includeOneShotStale) {
                    append(',')
                    append("""{"id":"agent-a2","hour":8,"minute":0,"daysMask":0,"label":"OneShot","sound":"radar","vibrate":true,"enabled":true,"snoozeMinutes":10,"phase":"ringing","fireAtMs":$staleMs,"snoozeUntilMs":null,"missed":false,"revision":2,"updatedAtMs":$staleMs}""")
                }
                append("]")
            }
            val timersJson = if (deleteTimer) {
                "[]"
            } else {
                """[{"id":"$remoteTimerId","label":"Brew","durationMs":60000,"remainingMs":0,"status":"ringing","startedAtMs":${remoteRingAtMs - 60_000L},"endAtMs":$remoteRingAtMs,"ringStartedAtMs":$remoteRingAtMs,"revision":2,"updatedAtMs":$remoteRingAtMs}]"""
            }
            val delTimersJson = if (deleteTimer) """["agent-t1"]""" else "[]"
            val body = """{"version":2,"updatedAtMs":$nowMs,"alarms":$alarmsJson,"timers":$timersJson,"world":[],"deletedAlarmIds":[],"deletedTimerIds":$delTimersJson}"""
            BrokerResponseFrame(frame.callId, 200, body)
        }
        val store = ClockStore(
            persistence = InMemoryClockPersistence(),
            scheduler = scheduler,
            wallClockMs = { nowMs },
            zoneProvider = { ZoneOffset.UTC },
            agentClient = ClockAgentClient(probe),
        )

        assertTrue(store.syncWithAgent())
        assertEquals("agent-a1", store.uiState.value.ringingAlert?.id)
        assertFalse(canceledTimerIds.contains("agent-t1"))
        assertTrue(scheduledAlarms.none { it.id == "agent-a1" })

        remotePhase = "idle"
        deleteTimer = true
        scheduledAlarms.clear()
        canceledAlarmIds.clear()
        canceledTimerIds.clear()
        assertTrue(store.syncWithAgent())
        assertNull(store.uiState.value.ringingAlert)
        assertTrue(canceledAlarmIds.contains("agent-a1"))
        assertTrue(canceledTimerIds.contains("agent-t1"))
        val overdueIdle = store.uiState.value.alarms.first { it.id == "agent-a1" }
        assertTrue(overdueIdle.enabled)
        assertTrue(overdueIdle.nextTriggerEpochMs > nowMs)
        assertEquals(overdueIdle.nextTriggerEpochMs, scheduledAlarms.single { it.id == "agent-a1" }.nextTriggerEpochMs)

        deleteTimer = false
        includeOneShotStale = true
        remotePhase = "ringing"
        remoteTimerId = "agent-t2"
        remoteRingAtMs = staleMs
        scheduledAlarms.clear()
        canceledAlarmIds.clear()
        canceledTimerIds.clear()
        assertTrue(store.syncWithAgent())
        assertEquals("agent-t2", store.uiState.value.ringingAlert?.id)
        assertEquals(staleMs, store.uiState.value.ringingAlert?.occurrenceMs)
        assertEquals("agent-t2", store.uiState.value.timers.single().id)
        assertEquals(TimerStatus.RINGING, store.uiState.value.timers.single().status)
        assertFalse(canceledTimerIds.contains("agent-t2"))

        val repeatingSettled = store.uiState.value.alarms.first { it.id == "agent-a1" }
        assertFalse(repeatingSettled.isRinging)
        assertTrue(repeatingSettled.missed)
        assertTrue(repeatingSettled.enabled)
        assertTrue(repeatingSettled.nextTriggerEpochMs > nowMs)
        val scheduledRepeating = scheduledAlarms.first { it.id == "agent-a1" }
        assertTrue(scheduledRepeating.nextTriggerEpochMs > nowMs)

        val oneShotSettled = store.uiState.value.alarms.first { it.id == "agent-a2" }
        assertFalse(oneShotSettled.isRinging)
        assertTrue(oneShotSettled.missed)
        assertFalse(oneShotSettled.enabled)
        assertEquals(0L, oneShotSettled.nextTriggerEpochMs)
        assertTrue(scheduledAlarms.none { it.id == "agent-a2" })
        assertTrue(canceledAlarmIds.contains("agent-a2"))
    }
}

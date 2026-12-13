package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import java.io.File
import java.nio.file.Files
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockAgentSyncTest {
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


    private class FakeClockBrokerProbe(
        var connected: Boolean = true,
        var handler: (BrokerRequestFrame) -> BrokerResponseFrame? = { null },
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

    @Test
    fun localTimerAlarmAndWorldMutationsPushToAgentRoutes() = runTest {
        val nowMs = 1_765_240_000_000L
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
                    val status = if (body.contains("\"pause\"")) "paused" else "running"
                    remoteTimers[id] = """{"id":"$id","label":"Eggs","durationMs":240000,"remainingMs":240000,"status":"$status","startedAtMs":$nowMs,"endAtMs":${nowMs + 240_000L},"ringStartedAtMs":null,"revision":2,"updatedAtMs":$nowMs}"""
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
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("PATCH", probe.requests.last().method)
        assertEquals(ClockApiRoutes.timer(timer.id), probe.requests.last().path)
        assertTrue(probe.requests.last().bodyJson.orEmpty().contains("\"pause\""))

        assertTrue(store.addMinuteToTimer(timer.id))
        assertTrue(store.pushSyncEvent(events.last()))
        assertTrue(probe.requests.last().bodyJson.orEmpty().contains("\"add_time\""))

        assertTrue(store.deleteTimer(timer.id))
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("DELETE", probe.requests.last().method)
        assertEquals(ClockApiRoutes.timer(timer.id), probe.requests.last().path)

        val alarm = store.createAlarmDirectly(hour = 6, minute = 30, label = "Flight")
        assertTrue(store.pushSyncEvent(events.last()))
        assertEquals("POST", probe.requests.last().method)
        assertEquals(ClockApiRoutes.ALARMS, probe.requests.last().path)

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
                    val parsed = requireNotNull(ClockJsonCodec.parseSnapshot(frame.bodyJson))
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
                    putPayload = frame.bodyJson
                    BrokerResponseFrame(frame.callId, 200, frame.bodyJson.orEmpty())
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
                    putPayload = frame.bodyJson
                    BrokerResponseFrame(frame.callId, 200, frame.bodyJson.orEmpty())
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
    fun remoteDismissStopsPlaybackAndOldAlarmsSettleWithoutSilencingTimers() = runTest {
        val nowMs = 1_765_240_100_000L
        val staleMs = nowMs - ClockStore.MAX_RINGING_AGE_MS - 60_000L
        var remotePhase = "ringing"
        var remoteTimerStatus = "ringing"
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
                """[{"id":"agent-t1","label":"Brew","durationMs":60000,"remainingMs":0,"status":"$remoteTimerStatus","startedAtMs":${remoteRingAtMs - 60_000L},"endAtMs":$remoteRingAtMs,"ringStartedAtMs":$remoteRingAtMs,"revision":2,"updatedAtMs":$remoteRingAtMs}]"""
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
        remoteTimerStatus = "ringing"
        remoteRingAtMs = staleMs
        scheduledAlarms.clear()
        canceledAlarmIds.clear()
        canceledTimerIds.clear()
        assertTrue(store.syncWithAgent())
        assertEquals("agent-t1", store.uiState.value.ringingAlert?.id)
        assertEquals(staleMs, store.uiState.value.ringingAlert?.occurrenceMs)
        assertEquals(TimerStatus.RINGING, store.uiState.value.timers.single().status)
        assertFalse(canceledTimerIds.contains("agent-t1"))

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

package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.provider.AlarmClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import java.time.Duration
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClockActivityTest {
    private fun ClockActivity.clockTask() = ViewModelProvider(this)[ClockTask::class.java]

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun nextAlarmShortcutsWithCollidingRequestCodesKeepTheirOwnStorageSource() {
        val app = RuntimeEnvironment.getApplication()
        val device = AndroidClockAlertScheduler(app)
        val owner = "a".repeat(64)
        val account = AndroidClockAlertScheduler(app, owner)
        val local = "431eacd5-4e9f-5785-b6ec-2cef18863be8"
        val scoped = "1c08fd07-4dc6-52d4-bdc3-535dd31c43ef"
        assertEquals(
            AndroidClockAlertScheduler.requestCodeFor("show:${device.wireId(local)}"),
            AndroidClockAlertScheduler.requestCodeFor("show:${account.wireId(scoped)}"),
        )
        val first = requireNotNull(device.alarmShortcut(local))
        val second = requireNotNull(account.alarmShortcut(scoped))
        try {
            assertFalse(first == second)
            assertEquals(first, device.alarmShortcut(local))
            val localTap = requireNotNull(shadowOf(first).savedIntent)
            val scopedTap = requireNotNull(shadowOf(second).savedIntent)
            assertFalse(localTap.filterEquals(scopedTap))
            assertEquals(AlertAddress(null, local), AlertAddress.parse(localTap.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID)))
            assertEquals(AlertAddress(owner, scoped), AlertAddress.parse(scopedTap.getStringExtra(ClockAlertContract.EXTRA_ALERT_ID)))
        } finally {
            first.cancel()
            second.cancel()
        }
    }

    // spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"
    @Test
    fun alarmSurvivesHomeAndRecreationWithNestedSnoozeAndOneRingtoneResult() {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
        Robolectric.buildActivity(ClockActivity::class.java, intent).setup().use { controller ->
            val task = controller.get().clockTask()
            val store = task.storage.value.store
            val visit = requireNotNull(store.uiState.value.alarmDraft).visit
            assertTrue(store.updateAlarmDraftLabel(visit, "Morning"))
            assertTrue(store.updateAlarmDraftTime(visit, 8, 35))
            assertTrue(store.openSnooze(visit))
            val draft = requireNotNull(store.uiState.value.alarmDraft)
            controller.pause().stop().restart().start().resume().postResume()
            assertEquals(draft, store.uiState.value.alarmDraft)
            controller.recreate()
            assertSame(task, controller.get().clockTask())
            assertEquals(draft, task.storage.value.store.uiState.value.alarmDraft)
            assertTrue(task.storage.value.isCurrent)
            assertFalse(controller.get().isFinishing)
            assertNull(store.uiState.value.ringingAlert)
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(Duration.ofMillis(100))
            val back = controller.get().onBackPressedDispatcher
            assertTrue("The snooze picker handles Back", back.hasEnabledCallbacks())
            back.onBackPressed()
            main.idleFor(Duration.ofMillis(100))
            assertEquals(draft.copy(snoozeVisit = null), store.uiState.value.alarmDraft)

            assertTrue(task.beginRingtone(store, visit))
            controller.recreate()
            assertEquals(visit, controller.get().clockTask().takeRingtone())
            assertNull(task.takeRingtone())
            assertTrue(task.beginRingtone(store, visit))
            assertTrue(store.closeAlarmDraft(visit))
            val next = store.openNewAlarmDraft()
            assertFalse(task.beginRingtone(store, next))
            assertNull(task.takeRingtone())
            assertTrue(task.beginRingtone(store, next))
            assertEquals(next, task.takeRingtone())
            assertTrue(store.uiState.value.alarms.isEmpty())
        }
    }

    // spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"
    @Test
    fun recreationKeepsCityAndTimerVisitsButANewTaskOnlyRestoresTheSavedTab() {
        val saved = Bundle()
        val previous = Robolectric.buildActivity(ClockActivity::class.java).setup().use { controller ->
            val storage = controller.get().clockTask().storage.value
            val store = storage.store
            store.selectTab(ClockTab.WORLD)
            val picker = store.openAddCitySheet()
            store.updateCitySearch("Rio")
            controller.recreate()
            val city = controller.get().clockTask().storage.value.store.uiState.value
            assertEquals(picker, city.cityPickerVisit)
            assertEquals("Rio", city.citySearchQuery)
            store.closeAddCitySheet()
            store.selectTab(ClockTab.TIMER)
            val visit = store.openTimerCreator()
            store.updateTimerCreator(hours = 1, minutes = 2, seconds = 3, label = "Kitchen")
            controller.recreate()
            val timer = controller.get().clockTask().storage.value.store.uiState.value
            assertEquals(visit, timer.timerCreatorVisit)
            assertEquals(1, timer.timerCreatorHours)
            assertEquals(2, timer.timerCreatorMinutes)
            assertEquals(3, timer.timerCreatorSeconds)
            assertEquals("Kitchen", timer.timerCreatorLabel)
            assertTrue(timer.timers.isEmpty())
            controller.pause().stop().saveInstanceState(saved)
            storage
        }
        assertFalse(previous.isCurrent)
        Robolectric.buildActivity(ClockActivity::class.java).setup(saved).use { controller ->
            val active = controller.get().clockTask().storage.value
            assertNotSame(previous, active)
            val restored = active.store.uiState.value
            assertEquals(ClockTab.TIMER, restored.selectedTab)
            assertNull(restored.timerCreatorVisit)
            assertEquals("", restored.timerCreatorLabel)
            assertNull(restored.cityPickerVisit)
            assertEquals("", restored.citySearchQuery)
            val visit = active.store.openNewAlarmDraft()
            assertFalse(controller.get().clockTask().beginRingtone(previous.store, visit))
        }
    }

    // spec/app/clock/world.md, "Story: Track times around the world"
    @Test
    fun worldClockFollowsThePhoneIntoANewZoneWhileItStaysOpen() {
        val home = TimeZone.getDefault()
        val frames = BroadcastFrameClock()
        val context = Dispatchers.Main.immediate + frames
        val recomposer = Recomposer(context)
        val runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            Robolectric.buildActivity(ClockActivity::class.java).create().use { controller ->
                val root = controller.get().window.decorView
                root.compositionContext = recomposer
                controller.start().postCreate(null).resume().visible()
                val store = controller.get().clockTask().storage.value.store
                store.selectTab(ClockTab.WORLD)
                val main = shadowOf(Looper.getMainLooper())
                var nanos = 0L
                fun assertLocalLineIn(zone: String) {
                    store.tick()
                    repeat(3) {
                        Snapshot.sendApplyNotifications()
                        main.idle()
                        nanos += 16_666_667L
                        frames.sendFrame(nanos)
                        main.idle()
                        root.composedTexts()
                    }
                    val line = AlarmScheduleCalculator.formatLocalHeroDateAndZone(store.uiState.value.nowEpochMs, ZoneId.of(zone))
                    val shown = root.composedTexts()
                    assertTrue("$line in $shown", line in shown)
                }
                assertLocalLineIn("America/New_York")
                controller.pause().stop()
                TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
                controller.restart().start().resume().postResume()
                assertLocalLineIn("Asia/Tokyo")
            }
        } finally {
            recomposer.cancel()
            runner.cancel()
            TimeZone.setDefault(home)
        }
    }

    private fun View.composedTexts(): List<String> = when (this) {
        is ViewRootForTest -> {
            measureAndLayoutForTest()
            semanticsOwner.unmergedRootSemanticsNode.texts()
        }
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).composedTexts() }
        else -> emptyList()
    }

    private fun SemanticsNode.texts(): List<String> =
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + children.flatMap { it.texts() }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun backDoesNotTargetAnAlarmDraftCoveredByARing() {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
        Robolectric.buildActivity(ClockActivity::class.java, intent).setup().use { controller ->
            val activity = controller.get()
            val store = activity.clockTask().storage.value.store
            val draft = requireNotNull(store.uiState.value.alarmDraft)
            val tab = store.uiState.value.selectedTab
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue(activity.onBackPressedDispatcher.hasEnabledCallbacks())
            AlphaClockDatabase(activity.clockTask().getApplication<Application>()).use { database ->
                val disk = SqliteClockPersistence(database)
                val alarm = AlarmRecord("wake", 7, 15, nextTriggerEpochMs = System.currentTimeMillis(), isRinging = true)
                disk.upsertAlarm(alarm)
                try {
                    store.reloadFromPersistence()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                    assertEquals(alarm.id, store.uiState.value.ringingAlert?.id)
                    assertEquals(draft, store.uiState.value.alarmDraft)
                    activity.onBackPressedDispatcher.onBackPressed()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                    assertFalse(activity.isFinishing)
                    assertEquals(alarm.id, store.uiState.value.ringingAlert?.id)
                    assertTrue(store.respondToRing(store.uiState.value.ringingAlert, false))
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                    assertNull(store.uiState.value.ringingAlert)
                    assertEquals(tab, store.uiState.value.selectedTab)
                    assertEquals(draft, store.uiState.value.alarmDraft)
                    activity.onBackPressedDispatcher.onBackPressed()
                    assertNull(store.uiState.value.alarmDraft)
                } finally {
                    disk.deleteAlarm(alarm.id)
                }
            }
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun switchingStoresRequiresTheExactPostedOccurrenceAndStillCurrentOwner() {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
        Robolectric.buildActivity(ClockActivity::class.java, intent).setup().use { controller ->
            val task = controller.get().clockTask()
            val app = task.getApplication<Application>()
            val origin = task.storage.value
            assertNull(origin.source)
            val draft = requireNotNull(origin.store.uiState.value.alarmDraft)
            val remote = AlertAddress("a".repeat(64), "daybreak")
            val now = origin.store.uiState.value.nowEpochMs
            val posted = Intent().putExtra(ClockAlertContract.EXTRA_ALERT_KIND, RingingAlert.Kind.ALARM.name)
                .putExtra(ClockAlertContract.EXTRA_OCCURRENCE, now)
            val target = ClockAlertTarget(remote, posted)
            AlphaClockDatabase(app, remote.ownerScope).use { database ->
                val disk = SqliteClockPersistence(database)
                val alarm = AlarmRecord(remote.itemId, 8, 0, isRinging = true, nextTriggerEpochMs = now)
                disk.upsertAlarm(alarm)
                try {
                    runBlocking {
                        assertTrue(target.canSwitch(app) { true })
                        assertFalse(ClockAlertTarget(AlertAddress(null, remote.itemId), posted).canSwitch(app) { true })
                        assertFalse(target.canSwitch(app) { Looper.myLooper() != Looper.getMainLooper() })
                        task.openAlert(origin, null, remote, posted)
                        assertSame(origin, task.storage.value)
                        assertEquals(draft, origin.store.uiState.value.alarmDraft)
                        val store = ClockStore(disk)
                        disk.upsertAlarm(alarm.copy(nextTriggerEpochMs = now + 1L))
                        assertFalse(target.open(store))
                        assertFalse(target.canSwitch(app) { true })
                        assertTrue(ClockAlertTarget(remote, Intent()).canSwitch(app) { true })
                        disk.upsertAlarm(alarm.copy(isRinging = false, enabled = false))
                        assertFalse(ClockAlertTarget(remote, Intent()).canSwitch(app) { true })
                    }
                } finally {
                    disk.deleteAlarm(remote.itemId)
                }
            }
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun timerNotificationCannotSwitchForAnAlarmOrAPausedTimerWithTheSameId() {
        Robolectric.buildActivity(ClockActivity::class.java).setup().use { controller ->
            val task = controller.get().clockTask()
            val app = task.getApplication<Application>()
            val remote = AlertAddress("b".repeat(64), "shared")
            val now = task.storage.value.store.uiState.value.nowEpochMs
            val intent = Intent().putExtra(ClockAlertContract.EXTRA_ALERT_KIND, RingingAlert.Kind.TIMER.name)
            val timer = TimerRecord(
                remote.itemId, durationMs = 1_000L, remainingMs = 0L, endEpochMs = now, status = TimerStatus.RINGING,
            )
            AlphaClockDatabase(app, remote.ownerScope).use { database ->
                val disk = SqliteClockPersistence(database)
                disk.upsertAlarm(AlarmRecord(remote.itemId, 8, 0, isRinging = true, nextTriggerEpochMs = now))
                try {
                    runBlocking {
                        assertFalse(ClockAlertTarget(remote, intent).canSwitch(app) { true })
                        val target = ClockAlertTarget(remote, intent.putExtra(ClockAlertContract.EXTRA_OCCURRENCE, now))
                        assertFalse(target.canSwitch(app) { true })
                        disk.upsertTimer(timer)
                        assertTrue(target.canSwitch(app) { true })
                        val store = ClockStore(disk)
                        assertTrue(target.open(store))
                        assertTrue(store.uiState.value.isSelectedRing(remote.itemId, RingingAlert.Kind.TIMER.name, now))
                        disk.upsertTimer(timer.copy(status = TimerStatus.PAUSED, remainingMs = 500L))
                        assertFalse(target.canSwitch(app) { true })
                        assertFalse(target.open(store))
                    }
                } finally {
                    disk.deleteAlarm(remote.itemId)
                    disk.deleteTimer(remote.itemId)
                }
            }
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun muteSurvivesRecreationButCannotFollowAnOccurrenceOrEditItsSound() {
        Robolectric.buildActivity(ClockActivity::class.java).setup().use { controller ->
            val task = controller.get().clockTask()
            val storage = task.storage.value
            assertNull(storage.source)
            val store = storage.store
            AlphaClockDatabase(task.getApplication<Application>()).use { database ->
                val disk = SqliteClockPersistence(database)
                val now = store.uiState.value.nowEpochMs
                val alarm = AlarmRecord(
                    "wake-mute", 7, 15, ringtoneUri = "content://media/internal/audio/media/9",
                    nextTriggerEpochMs = now, isRinging = true,
                )
                disk.upsertAlarm(alarm)
                try {
                    assertEquals(alarm, disk.loadAlarms().singleOrNull { it.id == alarm.id })
                    store.reloadFromPersistence()
                    assertEquals(alarm, store.uiState.value.alarms.singleOrNull { it.id == alarm.id })
                    val stale = requireNotNull(store.uiState.value.ringingAlert)
                    val current = alarm.copy(nextTriggerEpochMs = now + 1L)
                    disk.upsertAlarm(current)
                    storage.mute(stale)
                    assertNull(ClockRingerController.mutedAlert.value)
                    val shown = requireNotNull(store.uiState.value.ringingAlert)
                    assertEquals(current.nextTriggerEpochMs, shown.occurrenceMs)
                    storage.mute(shown)
                    controller.recreate()
                    val active = controller.get().clockTask().storage.value
                    assertEquals(shown, active.store.uiState.value.ringingAlert)
                    assertEquals(active.audioRequest(shown).identity, ClockRingerController.mutedAlert.value)
                    assertEquals(current, disk.loadAlarms().single { it.id == alarm.id })
                    assertTrue(active.store.respondToRing(shown, snooze = true))
                    assertNull(ClockRingerController.mutedAlert.value)
                    assertNull(active.store.uiState.value.ringingAlert)
                    assertEquals(alarm.ringtoneUri, disk.loadAlarms().single { it.id == alarm.id }.ringtoneUri)
                } finally {
                    ClockRingerController.stopAlertInProcess(alarm.id)
                    disk.deleteAlarm(alarm.id)
                }
            }
        }
    }
}

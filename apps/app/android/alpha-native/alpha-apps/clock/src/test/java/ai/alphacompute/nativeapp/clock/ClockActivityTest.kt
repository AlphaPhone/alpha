package ai.alphacompute.nativeapp.clock

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.provider.AlarmClock
import androidx.lifecycle.ViewModelProvider
import java.time.Duration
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClockActivityTest {
    private fun ClockActivity.clockTask() = ViewModelProvider(this)[ClockTask::class.java]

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
}

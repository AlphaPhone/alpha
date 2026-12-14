// spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.screen.ScreenActions
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarSnoozeTest {
    private val day = LocalDate.of(2028, 2, 29)
    private val zone = ZoneId.of("Asia/Kathmandu")
    private val now = day.atTime(23, 56, 25).atZone(zone).toInstant().toEpochMilli()
    private val until = now + 600_000L
    private val item = CalendarReminder("rem-a", "Private", day, 1439, alertMinutes = 0, recurrence = "daily", revision = 3)
    private val next = item.copy(revision = 4, snoozedUntilMs = until)
    private class Owner(var rows: List<CalendarReminder>) : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {
        var reads = 0
        var incomplete = false
        override suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId): CalendarRemoteSnapshot {
            reads++
            return CalendarRemoteSnapshot(agentConnected = true, reminders = rows, remindersIncomplete = incomplete)
        }
    }

    private val owner = Owner(listOf(item))
    private val requests = mutableListOf<Pair<CalendarReminder, Long>>()
    private var receipt = CompletableDeferred<Boolean>()
    private val store = CalendarStore(
        remoteSyncClient = owner, zoneProvider = { zone }, todayProvider = { day }, nowMs = { now },
        requestSnooze = { row, time ->
            requests += row to time
            receipt.await()
        },
    )
    private val shown get() = store.uiState.value
    private suspend fun detail(): CalendarUiState {
        val fresh = requireNotNull(store.syncRemoteSources())
        assertTrue(store.openReminder(fresh, fresh.reminders.first()))
        return shown
    }

    @Test fun oneTapSavesOnlyTheSelectedRevisionAndKeepsTheOriginalDueTimeAcrossMidnight() = runTest {
        val sibling = item.copy(id = "other")
        owner.rows = listOf(item, sibling)
        val first = detail()
        assertEquals("Snooze reminder 10 minutes", first.snoozeLabel)
        val saving = async(start = CoroutineStart.UNDISPATCHED) { store.snoozeReminder(first) }
        assertSame(item, requests.single().first)
        assertEquals(until, requests.single().second)
        assertEquals("Saving snooze…", shown.snoozeLabel)
        assertFalse(store.snoozeReminder(first))
        assertFalse(store.snoozeReminder(shown))
        assertFalse(store.closeReminder(shown))
        val frame = CalendarScreenFrame(shown, day, emptySet(), setOf(CLOSE_REMINDER_LABEL, "Snooze reminder 10 minutes"))
        val controls = ScreenActions<Any, CalendarScreenFrame> { store.calendarScreenSurface(it) { null } }
        assertNull(controls.offer(this, frame))
        assertTrue(CalendarContextBuilder.fromState(shown, zone).sensitive)
        owner.rows = listOf(sibling, next)
        receipt.complete(true)
        assertTrue(saving.await())
        assertEquals(2, owner.reads)
        assertSame(next, shown.selectedReminder)
        assertNull(shown.snoozing)
        assertEquals("Snoozed", next.status(day, 1436, zone))
        assertEquals(item.dueAt(zone), next.dueAt(zone))
        assertEquals("Snooze saved for 10 minutes.", shown.statusBanner)
        assertFalse(store.snoozeReminder(first))
        assertEquals(1, requests.size)
    }

    @Test fun unalertedCompletedAndStaleSelectionsDoNotSend() = runTest {
        val previous = detail()
        receipt.complete(false)
        for (invalid in listOf(item.copy(alertMinutes = null), item.copy(completedAtMs = now), item.copy(revision = Int.MAX_VALUE.toLong()))) {
            owner.rows = listOf(invalid)
            val opened = detail()
            assertNull(opened.snoozeLabel)
            assertFalse(store.snoozeReminder(opened))
        }
        assertFalse(store.snoozeReminder(previous))
        assertTrue(requests.isEmpty())
    }

    @Test fun anUnknownResultRefreshesAndNeverInventsOrRetargetsAnAlert() = runTest {
        val selected = detail()
        owner.rows = listOf(item.copy(id = "other"))
        receipt.complete(false)
        assertFalse(store.snoozeReminder(selected))
        assertEquals(2, owner.reads)
        assertNull(shown.selectedReminder)
        assertNull(shown.snoozing)
        assertNull(shown.reminders.single().snoozedUntilMs)
        assertEquals("Couldn’t confirm snooze. Check Reminders before trying again.", shown.statusBanner)
    }

    @Test fun acceptedWithMissingFeedAcknowledgesTheSaveWithoutReusingAnOldRow() = runTest {
        val selected = detail()
        owner.incomplete = true
        receipt.complete(true)
        assertTrue(store.snoozeReminder(selected))
        assertTrue(shown.syncStatus.remindersIncomplete)
        assertNull(shown.selectedReminder)
        assertTrue(shown.reminders.isEmpty())
        assertEquals("Snooze saved for 10 minutes.", shown.statusBanner)
    }

    @Test fun aLaggingFeedCannotReofferTheRevisionAlreadySaved() = runTest {
        val selected = detail()
        receipt.complete(true)
        assertTrue(store.snoozeReminder(selected))
        assertTrue(shown.syncStatus.remindersIncomplete)
        assertNull(shown.selectedReminder)
        assertTrue(shown.reminders.isEmpty())
        assertFalse(store.snoozeReminder(selected))
        assertEquals(1, requests.size)
    }

    @Test fun anOldOwnersReplyOrAnExitCannotClearANewerAttemptOrReopenThePage() = runTest {
        val first = detail()
        val old = async(start = CoroutineStart.UNDISPATCHED) { store.snoozeReminder(first) }
        val oldAnswer = receipt
        store.setRemoteClient(Owner(listOf(item.copy())))
        assertNull(shown.snoozing)
        val replacement = detail()
        receipt = CompletableDeferred()
        val active = async(start = CoroutineStart.UNDISPATCHED) { store.snoozeReminder(replacement) }
        val current = shown
        oldAnswer.complete(true)
        assertFalse(old.await())
        assertSame(current, shown)
        store.leaveCalendar()
        receipt.complete(true)
        assertFalse(active.await())
        assertNull(shown.snoozing)
        assertNull(shown.statusBanner)
        assertTrue(shown.reminders.isEmpty())
        assertEquals(2, requests.size)
    }

    @Test fun cancellationRetiresTheAttemptAndItsStaleSelection() = runTest {
        val selected = detail()
        val active = async(start = CoroutineStart.UNDISPATCHED) { store.snoozeReminder(selected) }
        active.cancelAndJoin()
        assertNull(shown.snoozing)
        assertNull(shown.selectedReminder)
        assertFalse(store.snoozeReminder(selected))
        assertEquals(1, requests.size)
    }
}

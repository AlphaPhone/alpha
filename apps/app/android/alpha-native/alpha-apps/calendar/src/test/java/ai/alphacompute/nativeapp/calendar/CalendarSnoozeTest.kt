package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.CalendarReminderRequest
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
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

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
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
        fun detailFrame(vararg labels: String) = CalendarScreenFrame(shown, day, emptySet(), setOf(CLOSE_REMINDER_LABEL, *labels))
        val controls = ScreenActions<Any, CalendarScreenFrame> { current ->
            store.calendarScreenSurface(current) { matches -> true.takeIf { matches(detailFrame()) } }
        }
        assertNull(controls.offer(this, detailFrame("Snooze reminder 10 minutes")))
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
        assertEquals(CLOSE_REMINDER_LABEL, requireNotNull(controls.offer(this, detailFrame())).targets.single().label)
        val banner = detailFrame(DISMISS_CALENDAR_STATUS_LABEL, "Snooze reminder 10 minutes")
        val offer = requireNotNull(controls.offer(this, banner))
        assertEquals(listOf(CLOSE_REMINDER_LABEL, DISMISS_CALENDAR_STATUS_LABEL), offer.targets.map { it.label })
        assertFalse(offer.toString().contains(item.title))
        val dismiss = offer.targets.last()
        assertEquals(true, controls.perform(this, banner, dismiss.id, ScreenInput.Press))
        assertNull(shown.statusBanner)
        assertSame(next, shown.selectedReminder)
        assertEquals(false, controls.perform(this, banner, dismiss.id, ScreenInput.Press))
        assertFalse(store.snoozeReminder(first))
        assertEquals(1, requests.size)
    }

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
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

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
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

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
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

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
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

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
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

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    @Test fun cancellationRetiresTheAttemptAndItsStaleSelection() = runTest {
        val selected = detail()
        val active = async(start = CoroutineStart.UNDISPATCHED) { store.snoozeReminder(selected) }
        active.cancelAndJoin()
        assertNull(shown.snoozing)
        assertNull(shown.selectedReminder)
        assertFalse(store.snoozeReminder(selected))
        assertEquals(1, requests.size)
    }

    private fun calendarOwner(epoch: Long = 5L) = requireNotNull(ResidentSession.read(
        """{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":$epoch}""",
    ))

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun onlyTheReviewedAttemptCanOfferUndoForFiveSecondsOfTheSameVisit() = runTest {
        assertTrue(store.startChange(detail()))
        val first = shown
        val frame = CalendarScreenFrame(first, day, emptySet(), setOf(CLOSE_REMINDER_LABEL, "Mark complete"))
        val controls = ScreenActions<Any, CalendarScreenFrame> { store.calendarScreenSurface(it) { null } }
        assertNull(controls.offer(this, frame))
        assertTrue(CalendarContextBuilder.fromState(first, zone).sensitive)
        assertFalse(store.startChange(first))
        assertFalse(store.snoozeReminder(first))
        assertTrue(store.submitChange(first, calendarOwner(), 100L) { request, _ ->
            assertFalse(request.argument.contains(item.title))
            assertFalse(request.matches(calendarOwner(6)))
            assertNull(CalendarReminderRequest.read(request.argument, now, 99L, zone))
            assertNull(CalendarReminderRequest.read(request.argument, now + 15_001L, 100L, zone))
            assertNull(CalendarReminderRequest.read(request.argument, now, 100L, ZoneId.of("UTC")))
            assertNull(request.answer(request.receipt(3, true)))
            request.receipt(4, true)
        })
        val offer = requireNotNull(shown.changing?.undo)
        assertEquals(1L, offer.remaining(now + 4_999L, 100L))
        assertEquals(0L, offer.remaining(now, 5_100L))
        assertEquals(0L, offer.remaining(now - 1, 100L))
        assertFalse(store.submitChange(first, calendarOwner(), 100L) { _, _ -> error("duplicate attempt") })
        assertTrue(store.submitChange(shown, calendarOwner(), 101L) { request, _ ->
            assertEquals(4, request.revision)
            assertEquals(offer.request.attempt, request.undo)
            assertNull(request.answer(request.receipt(5, true)))
            request.receipt(5, false)
        })
        assertNull(shown.changing)
        assertNull(shown.selectedReminder)
        assertEquals("Completion undone.", shown.statusBanner)
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun cancelOwnerSwitchAndLostReceiptRetireTheAttemptWithoutRetry() = runTest {
        assertTrue(store.startChange(detail()))
        val wait = CompletableDeferred<Unit>()
        val sending = async(start = CoroutineStart.UNDISPATCHED) {
            store.submitChange(shown, calendarOwner(), 100L) { _, _ -> wait.await(); null }
        }
        sending.cancelAndJoin()
        assertNull(shown.changing)
        assertNull(shown.selectedReminder)
        assertTrue(store.startChange(detail()))
        var sends = 0
        val stale = shown
        assertFalse(store.submitChange(stale, calendarOwner(), 100L) { request, _ ->
            sends++
            request.receipt(4, true) + "bad"
        })
        assertNull(shown.changing)
        assertNull(shown.selectedReminder)
        assertTrue(shown.statusBanner.orEmpty().contains("confirm"))
        assertFalse(store.submitChange(stale, calendarOwner(), 100L) { _, _ -> error("retry") })
        assertEquals(1, sends)
        assertTrue(store.startChange(detail()))
        val visit = shown
        val late = async(start = CoroutineStart.UNDISPATCHED) {
            store.submitChange(visit, calendarOwner(), 100L) { request, _ ->
                wait.await()
                request.receipt(4, true)
            }
        }
        assertFalse(store.submitChange(shown, calendarOwner(), 100L) { _, _ -> error("second send") })
        store.setRemoteClient(Owner(listOf(item.copy())))
        assertTrue(store.startChange(detail()))
        val replacement = shown
        wait.complete(Unit)
        assertFalse(late.await())
        assertSame(replacement, shown)
        assertNull(shown.changing?.undo)
        assertNull(shown.statusBanner)
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun aTimeInTheSpringGapOrTheRepeatedFallHourCannotReachTheConfirmation() {
        val ny = ZoneId.of("America/New_York")
        val change = ReminderChange(item.copy(completedAtMs = now, recurrence = "none"), ny)
        assertNull(change.chosen("2028-03-12", "02:30"))
        assertNull(change.chosen("2028-11-05", "01:30"))
        assertNull(change.chosen("2028-04-31", "10:30"))
        assertEquals(LocalDate.of(2028, 3, 12).atTime(3, 30).atZone(ny).toInstant().toEpochMilli(),
            change.chosen("2028-03-12", "03:30"))
    }

    // spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
    @Test fun aCompletedReminderNeedsASeparateFutureTimeAndFinalOwnerReview() = runTest {
        owner.rows = listOf(item.copy(completedAtMs = now, recurrence = "none", alertMinutes = 10))
        assertTrue(store.startChange(detail()))
        assertFalse(store.submitChange(shown, calendarOwner(), 100L) { _, _ -> error("no target") })
        store.reviewTime(shown, item.dueAt(zone) + 60_000L)
        assertNull(shown.changing?.target)
        assertTrue(shown.changing?.error != null)
        val target = item.dueAt(zone) + 86_400_000L
        store.reviewTime(shown, target)
        val first = shown
        store.cancelChange(first)
        assertNull(shown.changing?.target)
        assertFalse(store.submitChange(first, calendarOwner(), 100L) { _, _ -> error("cancelled") })
        store.reviewTime(shown, target)
        assertTrue(store.submitChange(shown, calendarOwner(), 100L) { request, _ ->
            assertEquals(target, request.target)
            assertNull(request.answer(request.receipt(5, true)))
            request.receipt(5, false)
        })
        assertNull(shown.selectedReminder)
        assertEquals("Reminder rescheduled.", shown.statusBanner)
    }
}

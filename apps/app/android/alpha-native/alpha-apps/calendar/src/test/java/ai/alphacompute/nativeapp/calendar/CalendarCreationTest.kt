// spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.CalendarCreateRequest
import ai.alphacompute.nativeapp.common.ipc.CalendarCreation
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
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
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarCreationTest {
    private val zone = ZoneId.of("America/New_York")
    private val day = LocalDate.of(2028, 3, 12)
    private val now = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private val session = requireNotNull(ResidentSession.read(
        """{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":5}""",
    ))
    private val form = CalendarCreation(day.toString(), "09:30", "Family | 🥞", lead = 30, repeat = "weekly")
    private val initial = KeptCreation(form)
    private class Slot(var saved: KeptCreation?) : CreationSlot {
        var broken = false
        override suspend fun read(): KeptCreation? {
            check(!broken)
            return saved?.let { KeptCreation.decode(it.encode()) }
        }
        override suspend fun replace(expected: KeptCreation?, next: KeptCreation?) {
            check(read() == expected)
            saved = next
        }
    }

    @Test fun theWireRejectsAmbiguousFieldsAndDoesNotCarryNotesOrSessionAuthorityIntoStorage() {
        val raw = requireNotNull(CalendarCreateRequest.create(session, form, false, now, 10L, zone))
        val read = requireNotNull(CalendarCreateRequest.read(raw.argument, now, 10L, zone))
        assertTrue(read.matches(session))
        assertEquals(form, read.form)
        assertEquals(raw.receipt, read.receipt)
        assertFalse(raw.receipt.contains(form.title))
        assertFalse(initial.encode().toString(Charsets.UTF_8).contains(session.ownerScope))
        assertEquals(initial, KeptCreation.decode(initial.encode()))
        assertTrue(runCatching { KeptCreation.decode(initial.encode().copyOf(6)) }.isFailure)
        assertNull(CalendarCreateRequest.read(raw.argument + "|other", now, 10L, zone))
        assertNull(CalendarCreateRequest.read(raw.argument, now, 9L, zone))
        assertNull(CalendarCreateRequest.read(raw.argument, now, 15_011L, zone))
        assertNull(CalendarCreateRequest.read(raw.argument, now, 10L, ZoneId.of("UTC")))
        assertNull(CalendarCreateRequest.create(session, form.copy(title = "x".repeat(241)), false, now, 10L, zone))
        assertNull(CalendarCreateRequest.create(session, form.copy(time = "02:30"), false, now, 10L, zone))
        assertNull(CalendarCreateRequest.create(session, form.copy(time = "00:30"), false, now, 10L, zone))
        assertNull(CalendarCreateRequest.create(session, form.copy(repeat = "unknown"), false, now, 10L, zone))
    }

    @Test fun aRestartAfterUncertaintyCanOnlyReadAndCannotSilentlyReuseTheCreation() = runTest {
        val slot = Slot(initial)
        val editor = ReminderComposer(slot, session, day, initial, zone)
        var sends = 0
        assertFalse(editor.submit(initial, now, 10L, { true }) {
            assertTrue(slot.read()?.pending == true)
            assertFalse(it.checking)
            sends++
            null
        })
        val restored = requireNotNull(slot.read())
        val next = ReminderComposer(slot, session, day, restored, zone)
        next.edit(this, form.copy(title = "Other"))
        assertEquals(form, next.draft.form)
        assertFalse(next.submit(restored, now, 10L, { true }) {
            assertTrue(it.checking)
            it.receipt + "wrong"
        })
        assertEquals(restored, slot.read())
        assertTrue(next.submit(restored, now, 10L, { true }) {
            assertTrue(it.checking)
            assertEquals(form.id, it.form.id)
            it.receipt
        })
        assertNull(slot.read())
        assertEquals(1, sends)
    }

    @Test fun ownerChangeCancellationAndDoubleTapNeverConsumeAnotherCopy() = runTest {
        for (cancel in listOf(false, true)) {
            val slot = Slot(initial)
            val editor = ReminderComposer(slot, session, day, initial, zone)
            val deferred = CompletableDeferred<Unit>()
            var foreground = true
            val saving = async(start = CoroutineStart.UNDISPATCHED) {
                editor.submit(initial, now, 10L, { foreground }) {
                    deferred.await()
                    it.receipt
                }
            }
            assertTrue(editor.busy)
            assertFalse(editor.submit(editor.draft, now, 10L, { true }) { error("second submit") })
            assertFalse(editor.discard(editor.draft) { true })
            if (cancel) saving.cancelAndJoin() else {
                foreground = false
                deferred.complete(Unit)
                assertFalse(saving.await())
            }
            assertTrue(slot.read()?.pending == true)
            val replacement = KeptCreation(form.copy(title = "Other"))
            slot.saved = replacement
            assertFalse(editor.discard(editor.draft) { true })
            assertEquals(replacement, slot.read())
        }
    }

    @Test fun failedOrSupersededStorageNeverCrossesTheWriteBoundary() = runTest {
        val slot = Slot(null)
        val editor = ReminderComposer(slot, session, day, null, zone)
        assertNull(slot.read())
        val first = editor.draft
        editor.edit(this, first.form.copy(title = "First"))
        editor.edit(this, editor.draft.form.copy(title = "Second"))
        testScheduler.runCurrent()
        assertEquals("Second", slot.read()?.form?.title)
        assertFalse(editor.submit(first, now, 10L, { true }) { error("old review") })
        slot.broken = true
        assertFalse(editor.submit(editor.draft, now, 10L, { true }) { error("not durable") })
        assertFalse(slot.saved?.pending == true)
        slot.broken = false
        assertFalse(editor.discard(first) { true })
        assertTrue(editor.discard(editor.draft) { true })
        assertNull(slot.read())
    }

    @Test fun noAssistantControlsOrSelectionsSurviveThePrivateForm() = runTest {
        val owner = object : CalendarRemoteSyncClient by NoOpCalendarRemoteSyncClient {}
        val store = CalendarStore(remoteSyncClient = owner, zoneProvider = { zone }, todayProvider = { day })
        assertTrue(store.startCreation(store.uiState.value))
        val shown = store.uiState.value
        assertFalse(store.startCreation(shown))
        val controls = ScreenActions<Any, CalendarScreenFrame> { store.calendarScreenSurface(it) { null } }
        assertNull(controls.offer(this, CalendarScreenFrame(shown, day, emptySet(), emptySet())))
        assertTrue(CalendarContextBuilder.fromState(shown, zone).sensitive)
        store.setRemoteClient(NoOpCalendarRemoteSyncClient)
        store.endCreation(requireNotNull(shown.creating), true)
        assertNull(store.uiState.value.creating)
        assertNull(store.uiState.value.statusBanner)
    }
}

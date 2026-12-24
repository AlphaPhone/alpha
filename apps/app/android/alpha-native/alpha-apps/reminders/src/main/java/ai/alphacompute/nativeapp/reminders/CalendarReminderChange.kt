// spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.CalendarReminderRequest
import ai.alphacompute.nativeapp.reminders.RemindersAgentClient.CompletionResult
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A lost receipt may follow a successful write. Never retry it or manufacture a local success. */
internal suspend fun changeFromCalendar(
    request: CalendarReminderRequest,
    persistence: RemindersPersistence,
    agent: RemindersAgentClient,
    scheduler: ReminderAlarmScheduler,
    now: () -> Long,
    elapsed: () -> Long,
    zone: () -> ZoneId,
    current: () -> Boolean,
): String? {
    val context = currentCoroutineContext()
    fun live(): Boolean {
        context.ensureActive()
        return current() && agent.isLive && zone() == request.zone && request.fresh(now(), elapsed())
    }
    if (!live()) return null
    val id = request.id
    val (local, known) = persistence.atomic { persistence.selected(id) to persistence.loadRevisions() }
    if (known.items[id] != local?.revision || local != null && (known.version < 0 || local.revision > request.revision)) return null
    val target = request.target?.let { Instant.ofEpochMilli(it).atZone(request.zone) }
    val first = if (local?.revision == request.revision) null else {
        if (request.undo != null) return null
        agent.calendarSnapshot(id, completed = target != null) ?: return null
    }
    val before = if (first == null) local ?: return null else first.items.singleOrNull { it.id == id } ?: return null
    val list = first?.lists?.singleOrNull { it.id == before.listId }
    if (before.revision != request.revision || before.alertMinutes?.let { it !in 0..1440 } == true ||
        before.completed != (before.completedAtMs != null) || before.dueDate == null ||
        first != null && (first.version < persistence.revisionsBefore(first).version || before.agentTaskId in first.deletedAgentTaskIds ||
            before.listId != DEFAULT_REMINDER_LIST_ID && list == null)
    ) return null
    if (!live() || !persistence.atomic {
            persistence.selected(id) == local && persistence.loadRevisions() == known &&
                (before.listId !in known.lists || persistence.loadLists().any { it.id == before.listId })
        }) return null

    fun occurrence(row: ReminderItem) = ReminderTimeMath.dueEpochMs(row.copy(snoozedUntilMs = null), request.zone)
    val receipt: CompletionResult
    val expected: ReminderItem
    when {
        request.undo != null -> {
            val (prior, key) = persistence.atomic {
                val hold = persistence.loadUndo(UndoSource.CALENDAR) ?: return@atomic null
                val token = hold.key ?: return@atomic null
                if (hold.owner != request.owner || hold.epoch != request.epoch || hold.offer.visit != request.undo.toString() ||
                    !hold.matches(before) || persistence.selected(id) != before || persistence.loadRevisions() != known
                ) return@atomic null
                val restored = hold.prior(before, now())
                if (occurrence(restored) != request.due || !live() || !hold.offer.live(now(), elapsed())) return@atomic null
                persistence.saveUndo(null, UndoSource.CALENDAR)
                restored to token
            } ?: return null
            expected = prior
            if (!live()) return null
            receipt = agent.undoCompletion(id, before.revision, key, calendar = true)
        }
        target != null -> {
            val at = target.toInstant().toEpochMilli()
            if (!before.completed || before.recurrence != ReminderRecurrence.NONE || occurrence(before) != request.due ||
                at - (before.alertMinutes ?: 0) * 60_000L <= now() || !live()) return null
            val minute = target.hour * 60 + target.minute
            expected = before.copy(
                dueDate = target.toLocalDate().toString(), dueMinute = minute,
                completed = false, completedAtMs = null, snoozedUntilMs = null, notifiedAtMs = null,
            )
            receipt = agent.rescheduleFromCalendar(before, target.toLocalDate(), minute)
        }
        else -> {
            if (before.completed || occurrence(before) != request.due || !live()) return null
            receipt = agent.completeItem(id, before.revision, calendar = true)
            if (receipt !is CompletionResult.Confirmed) return null
            val run = receipt.item.history.lastOrNull() ?: return null
            if (run.revision != before.revision || run.dueAtMs != request.due ||
                run.completedAtMs !in request.started..now()) return null
            val done = ReminderAlarmContract.complete(before, run.completedAtMs, request.zone)
            expected = if (done.completed) done.copy(notifiedAtMs = before.notifiedAtMs) else done
        }
    }
    if (!live() || receipt !is CompletionResult.Confirmed || receipt.version <= (first?.version ?: known.version)) return null
    val saved = receipt.item
    if (saved != expected.copy(revision = saved.revision, updatedAtMs = saved.updatedAtMs, agentTaskId = saved.agentTaskId) ||
        target != null && saved.alertMinutes == null && saved.agentTaskId != null) return null
    val offer = CompletionOffer(request.attempt.toString(), request.started, request.elapsed)
    val held = if (target == null && request.undo == null && receipt.undo != null && saved.revision < Int.MAX_VALUE &&
        offer.live(now(), elapsed())
    ) CompletionUndo.create(offer, before, saved, request.owner, request.epoch, receipt.undo) else null
    if (!persistence.commitCalendarRow(local, first, saved, receipt.version, ::live, held) ||
        !live() || persistence.selected(id) != saved) return null
    if (saved.notifiedAtMs != null) scheduler.cancel(saved)
    else scheduler.sync(saved, now(), request.zone)
    return if (live()) request.receipt(saved.revision, held != null) else null
}

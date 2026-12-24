// spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.CalendarCreateRequest
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun ReminderItem.matchesCreation(expected: ReminderItem): Boolean =
    createdAtMs > 0L && updatedAtMs >= createdAtMs && revision == (if (agentTaskId == null) 1 else 2) &&
        this == expected.copy(revision = revision, agentTaskId = agentTaskId,
            createdAtMs = createdAtMs, updatedAtMs = updatedAtMs)

/** Nothing on a lookup may fall back to POST, even when both stores are empty. */
internal suspend fun createFromCalendar(
    request: CalendarCreateRequest, disk: RemindersPersistence, agent: RemindersAgentClient,
    alarms: ReminderAlarmScheduler, now: () -> Long, elapsed: () -> Long, zone: () -> ZoneId, current: () -> Boolean,
): String? {
    val context = currentCoroutineContext()
    fun live(): Boolean {
        context.ensureActive()
        return current() && agent.isLive && request.live(now(), elapsed(), zone())
    }
    val form = request.form
    if (!live()) return null
    val expected = ReminderItem(
        id = form.id, title = form.title, dueDate = form.day, dueMinute = LocalTime.parse(form.time).toSecondOfDay() / 60,
        alertMinutes = form.lead, recurrence = ReminderRecurrence.entries.single { it.wire == form.repeat },
    )
    val (local, known) = disk.atomic { disk.selected(form.id) to disk.loadRevisions() }
    if (local?.revision != known.items[form.id] || local != null && !request.checking ||
        !live() || !form.valid(request.zone, now(), request.checking)) return null
    val snapshot = (if (request.checking) agent.calendarSnapshot(form.id) else agent.createItem(expected, timeoutMs = 5_000L)) ?: return null
    val saved = snapshot.items.singleOrNull { it.id == form.id } ?: return null
    if (!live() || !saved.matchesCreation(expected) ||
        saved.agentTaskId in snapshot.deletedAgentTaskIds || request.checking && saved.agentTaskId == null
    ) return null
    if (local == null) {
        if (!disk.commitCalendarRow(null, snapshot, saved, snapshot.version, ::live)) return null
    } else if (saved != local || snapshot.version < known.version) return null
    if (!live() || disk.selected(form.id) != saved) return null
    alarms.sync(saved, now(), request.zone)
    return if (live()) request.receipt else null
}

package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.CalendarSnoozeRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
internal fun RemindersPersistence.selected(id: String) =
    if (this is SqliteRemindersPersistence) loadItem(id) else loadItems().singleOrNull { it.id == id }

// spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
internal suspend fun snoozeFromCalendar(
    id: String,
    revision: Int,
    untilMs: Long,
    persistence: RemindersPersistence,
    agent: RemindersAgentClient,
    scheduler: ReminderAlarmScheduler,
    now: () -> Long,
    current: () -> Boolean,
): Boolean {
    val context = currentCoroutineContext()
    fun live(): Boolean {
        context.ensureActive()
        return current() && agent.isLive && untilMs - now() in 1L..600_000L
    }
    if (!CalendarSnoozeRequest.supports(id) || revision !in 1 until Int.MAX_VALUE ||
        !ReminderTimeMath.isValidSnooze(untilMs) || !live()
    ) return false

    return try {
        val (local, prior) = persistence.atomic { persistence.selected(id) to persistence.loadRevisions() }
        if (prior.items[id] != local?.revision || local != null && (prior.version < 0 || local.revision != revision)) return false
        val first = if (local == null) agent.calendarSnapshot(id) ?: return false else null
        val saved = local ?: first?.items?.singleOrNull { it.id == id } ?: return false
        if (!live() || saved.revision != revision || saved.completed || saved.completedAtMs != null ||
            saved.alertMinutes == null || saved.alertMinutes !in 0..1440 || saved.notifiedAtMs?.let { it >= untilMs } == true ||
            ReminderTimeMath.parseCivilDate(saved.dueDate) == null || saved.dueMinute?.let { it !in 0..1439 } == true
        ) return false
        val list = first?.lists?.singleOrNull { it.id == saved.listId }
        if (first != null && (first.version < persistence.revisionsBefore(first).version || saved.agentTaskId in first.deletedAgentTaskIds ||
                saved.listId != DEFAULT_REMINDER_LIST_ID && list == null ||
                !persistence.atomic {
                    persistence.selected(id) == null && persistence.loadRevisions() == prior &&
                        (saved.listId !in prior.lists || persistence.loadLists().any { it.id == saved.listId })
                })
        ) return false

        val next = saved.copy(revision = revision + 1, snoozedUntilMs = untilMs, notifiedAtMs = null)
        if (!live()) return false
        val receipt = agent.syncBanner(ReminderBannerAction.SNOOZE, saved, next) ?: return false
        if (!live() || receipt.version <= (first?.version ?: prior.version)) return false
        val committed = persistence.commitCalendarRow(local, first, receipt.item, receipt.version, ::live)
        if (!committed || persistence.selected(id) != receipt.item || !live()) return false
        scheduler.schedule(receipt.item, untilMs)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}

internal fun RemindersPersistence.commitCalendarRow(
    local: ReminderItem?, first: RemindersSnapshot?, item: ReminderItem, version: Int,
    live: () -> Boolean, undo: CompletionUndo? = null,
): Boolean {
    val id = item.id
    return atomic {
        val known = revisionsBefore(first)
        if (!live() || known.items[id] != local?.revision || version <= known.version || selected(id) != local) return@atomic false
        if (local != null && local.listId == item.listId) {
            if (!replaceCurrentItem(local, item, version)) return@atomic false
        } else {
            // A newer acknowledged revision may have moved to a list absent from this device.
            val items = loadItems()
            if (local == null && items.any { it.id == id }) return@atomic false
            val lists = loadLists()
            val added = if (lists.any { it.id == item.listId }) null else {
                if (item.listId in known.lists) return@atomic false
                first?.lists?.singleOrNull { it.id == item.listId } ?: return@atomic false
            }
            commitSnapshot(lists + listOfNotNull(added), items.filterNot { it.id == id } + item, known.copy(
                version = version,
                items = known.items + (id to item.revision),
                lists = if (added == null) known.lists else known.lists + (added.id to added.updatedAtMs),
            ))
        }
        if (loadUndo()?.itemId == id) saveUndo(null)
        if (undo != null || loadUndo(UndoSource.CALENDAR)?.itemId == id) saveUndo(undo, UndoSource.CALENDAR)
        true
    }
}

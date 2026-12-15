package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.CancellationException

object RemindersApiRoutes {
    const val BASE = "/api/alpha/reminders"
    const val ITEMS = "/api/alpha/reminders/items"
    const val LISTS = "/api/alpha/reminders/lists"
    const val SCHEDULED_TASKS = "/api/scheduled-tasks?ownerVisibleOnly=1"

    fun item(id: String): String = "$ITEMS/${encodeSegment(id)}"
    fun list(id: String): String = "$LISTS/${encodeSegment(id)}"
    fun complete(id: String): String = "${item(id)}/complete"
    fun reopen(id: String): String = "${item(id)}/reopen"
    fun snooze(id: String): String = "${item(id)}/snooze"
    fun restore(id: String): String = "${item(id)}/restore"

    private fun encodeSegment(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")
}

data class RemindersSyncResult(
    val snapshot: RemindersSnapshot?,
    val scheduledTasks: List<ScheduledReminderTask>,
    val ok: Boolean,
    val error: String? = null,
    val tasksAvailable: Boolean = false,
) {
    internal fun offersAccountLists(): Boolean {
        val data = snapshot ?: return true
        return !tasksAvailable || data.items.isNotEmpty() || data.lists.any { it.id != DEFAULT_REMINDER_LIST_ID } ||
            scheduledTasks.any { task ->
                task.ownerVisible && task.kind.contains("reminder", ignoreCase = true) &&
                    task.status != "dismissed" && task.taskId !in data.deletedAgentTaskIds
            }
    }
}

class RemindersAgentClient(
    private val probe: BinderBrokerProbe,
) {
    val isLive: Boolean
        get() = probe.isConnected

    suspend fun fetchSnapshotAndTasks(): RemindersSyncResult {
        if (!probe.isConnected) {
            return RemindersSyncResult(snapshot = null, scheduledTasks = emptyList(), ok = false, error = "Agent offline")
        }
        val remResp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-get"),
                method = "GET",
                path = RemindersApiRoutes.BASE,
            ),
        )
        val tasksResp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-tasks"),
                method = "GET",
                path = RemindersApiRoutes.SCHEDULED_TASKS,
            ),
        )
        val snapshot = if (remResp?.isSuccess == true) {
            RemindersJsonCodec.parseSnapshot(remResp.bodyJson)
        } else {
            null
        }
        val tasks = if (tasksResp?.isSuccess == true) {
            RemindersJsonCodec.parseScheduledTasks(tasksResp.bodyJson)
        } else {
            emptyList()
        }
        val ok = snapshot != null || tasksResp?.isSuccess == true
        val error = if (ok) null else remResp?.errorMessage ?: "Could not reach Alpha reminders"
        return RemindersSyncResult(
            snapshot = snapshot, scheduledTasks = tasks, ok = ok, error = error,
            tasksAvailable = tasksResp?.isSuccess == true,
        )
    }

    // spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
    internal suspend fun createForCalendar(item: ReminderItem): RemindersSnapshot? {
        if (!isLive) return null
        val frame = BrokerRequestFrame(nextId("rem-calendar-add"), "POST", RemindersApiRoutes.ITEMS,
            bodyJson = RemindersJsonCodec.encodeCreateItemBody(item, createOnly = true))
        val reply = probe.request(frame, timeoutMs = 5_000L) ?: return null
        if (!isLive || !reply.isSuccess || reply.callId != frame.callId || reply.status != 201 || reply.errorMessage != null) return null
        val root = RemindersJsonParser.parse(reply.bodyJson) as? RJsonValue.Obj ?: return null
        if (!RemindersJsonCodec.calendarReceipt(root)) return null
        val (saved, snapshot) = RemindersJsonCodec.parseItemResponse(reply.bodyJson)
        return snapshot?.takeIf { saved?.id == item.id && it.items.singleOrNull { row -> row.id == item.id } == saved }
    }

    suspend fun createItem(item: ReminderItem): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-add"),
                method = "POST",
                path = RemindersApiRoutes.ITEMS,
                bodyJson = RemindersJsonCodec.encodeCreateItemBody(item, createOnly = true),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseItemResponse(resp.bodyJson).second
    }

    suspend fun updateItem(item: ReminderItem, expectedRevision: Int? = null): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-upd"),
                method = "PATCH",
                path = RemindersApiRoutes.item(item.id),
                bodyJson = RemindersJsonCodec.encodeUpdateItemBody(item, expectedRevision),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseItemResponse(resp.bodyJson).second
    }

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    internal suspend fun calendarSnapshot(id: String, completed: Boolean = false): RemindersSnapshot? {
        if (!isLive) return null
        val frame = BrokerRequestFrame(nextId("rem-calendar"), "GET", RemindersApiRoutes.BASE)
        val response = probe.request(frame, timeoutMs = 3_000L) ?: return null
        if (!isLive || response.status != 200 || !response.isSuccess || response.errorMessage != null ||
            response.callId != frame.callId) return null
        return RemindersJsonCodec.parseSnapshot(response.bodyJson, calendarId = id, completed = completed)
    }

    internal data class BannerReceipt(val item: ReminderItem, val version: Int)

    internal suspend fun syncBanner(
        action: ReminderBannerAction,
        before: ReminderItem,
        after: ReminderItem,
    ): BannerReceipt? {
        if (!probe.isConnected) return null
        val attempt = "rem-banner-${UUID.randomUUID()}"
        val path = when (action) {
            ReminderBannerAction.COMPLETE -> RemindersApiRoutes.complete(before.id)
            ReminderBannerAction.SNOOZE -> RemindersApiRoutes.snooze(before.id)
            ReminderBannerAction.DISMISS -> RemindersApiRoutes.item(before.id)
        }
        val body = buildString {
            append("""{"expectedRevision":${before.revision},"idempotencyKey":"$attempt"""")
            when (action) {
                ReminderBannerAction.COMPLETE -> Unit
                ReminderBannerAction.SNOOZE -> append(""","untilMs":${requireNotNull(after.snoozedUntilMs)}""")
                ReminderBannerAction.DISMISS -> append(""","notifiedAtMs":${requireNotNull(after.notifiedAtMs)}""")
            }
            append('}')
        }
        val frame = BrokerRequestFrame(
            callId = attempt,
            method = if (action == ReminderBannerAction.DISMISS) "PATCH" else "POST",
            path = path,
            bodyJson = body,
        )
        val response = probe.request(frame, timeoutMs = 3_000L) ?: return null
        if (!probe.isConnected || response.status != 200 || !response.isSuccess ||
            response.errorMessage != null || response.callId != attempt
        ) return null
        val (item, snapshot) = RemindersJsonCodec.parseItemResponse(response.bodyJson, snooze = action == ReminderBannerAction.SNOOZE)
        if (item == null || item.id != after.id || item.revision < after.revision ||
            snapshot == null || snapshot.items.singleOrNull { it.id == item.id } != item
        ) return null
        return item.takeIf {
            when (action) {
                ReminderBannerAction.COMPLETE -> if (after.completed) it.completed else
                    !it.completed && after.dueDate != null && it.dueDate != null && it.dueDate >= after.dueDate &&
                        it.snoozedUntilMs == null && it.notifiedAtMs == null
                ReminderBannerAction.SNOOZE -> !it.completed && it.revision == before.revision + 1 &&
                    it == after.copy(updatedAtMs = it.updatedAtMs)
                ReminderBannerAction.DISMISS -> !it.completed && it.notifiedAtMs == after.notifiedAtMs
            }
        }?.let { BannerReceipt(it, snapshot.version) }
    }

    internal sealed interface CompletionResult {
        data object Unknown : CompletionResult
        data object Refused : CompletionResult
        data class Confirmed(val item: ReminderItem, val version: Int, val undo: String?) : CompletionResult
    }

    // spec/agent/index.md, "Standalone Reminders can undo only its exact confirmed completion within five seconds"
    internal suspend fun completeItem(itemId: String, expectedRevision: Int, calendar: Boolean = false): CompletionResult =
        completionChange(itemId, expectedRevision, RemindersApiRoutes.complete(itemId), """"offerUndo":true""", calendar = calendar)

    internal suspend fun undoCompletion(itemId: String, expectedRevision: Int, key: String, calendar: Boolean = false): CompletionResult {
        if (!validKey(key)) return CompletionResult.Refused
        return completionChange(itemId, expectedRevision, RemindersApiRoutes.restore(itemId), """"undoCompletion":"$key"""", calendar = calendar)
    }

    private fun validKey(value: String) = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    internal suspend fun rescheduleFromCalendar(item: ReminderItem, day: java.time.LocalDate, minute: Int): CompletionResult {
        if (!item.completed || item.recurrence != ReminderRecurrence.NONE || minute !in 0..1439) return CompletionResult.Refused
        val fields = """"rescheduleCompleted":true,"dueDate":"$day","dueMinute":$minute,"alertMinutes":${item.alertMinutes},"recurrence":"none""""
        return completionChange(item.id, item.revision, RemindersApiRoutes.item(item.id), fields, "PATCH", calendar = true)
    }

    private suspend fun completionChange(
        id: String, revision: Int, path: String, field: String, method: String = "POST", calendar: Boolean = false,
    ): CompletionResult {
        if (!probe.isConnected) return CompletionResult.Refused
        val frame = BrokerRequestFrame(
            callId = nextId("rem-completion"), method = method, path = path,
            bodyJson = """{"expectedRevision":$revision,$field}""",
        )
        val reply = try {
            probe.request(frame)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (reply == null || reply.callId != frame.callId || !probe.isConnected) return CompletionResult.Unknown
        val root = RemindersJsonParser.parse(reply.bodyJson) as? RJsonValue.Obj ?: return CompletionResult.Unknown
        if (!reply.isSuccess) {
            val error = (root.entries["error"] as? RJsonValue.Str)?.value
            return if (reply.status in listOf(400, 404, 409) && error in setOf(
                    "invalid_reminder_revision", "reminder_not_found", "reminder_revision_changed",
                    "reminder_completion_changed", "invalid_reminder_undo", "scheduled_task_unavailable",
                )
            ) CompletionResult.Refused else CompletionResult.Unknown
        }
        if (calendar && (reply.status != 200 || reply.errorMessage != null || !RemindersJsonCodec.calendarReceipt(root))) {
            return CompletionResult.Unknown
        }
        val (item, snapshot) = RemindersJsonCodec.parseItemResponse(reply.bodyJson)
        if (item == null || item.id != id || item.revision <= revision || snapshot == null ||
            snapshot.items.singleOrNull { it.id == id } != item
        ) return CompletionResult.Unknown
        val key = (root.entries["undoCompletion"] as? RJsonValue.Str)?.value?.takeIf(::validKey)
        return CompletionResult.Confirmed(item, snapshot.version, key)
    }

    suspend fun reopenItem(itemId: String): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-open"),
                method = "POST",
                path = RemindersApiRoutes.reopen(itemId),
                bodyJson = "{}",
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseItemResponse(resp.bodyJson).second
    }

    suspend fun snoozeItem(itemId: String, minutes: Int, snoozedUntilMs: Long): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-snz"),
                method = "POST",
                path = RemindersApiRoutes.snooze(itemId),
                bodyJson = RemindersJsonCodec.encodeSnoozeBody(minutes, snoozedUntilMs),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseItemResponse(resp.bodyJson).second
    }

    suspend fun deleteItem(itemId: String): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-del"),
                method = "DELETE",
                path = RemindersApiRoutes.item(itemId),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseItemResponse(resp.bodyJson).second
    }

    suspend fun restoreItem(item: ReminderItem): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-rst"),
                method = "POST",
                path = RemindersApiRoutes.restore(item.id),
                bodyJson = RemindersJsonCodec.encodeRestoreBody(item),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseItemResponse(resp.bodyJson).second
    }

    suspend fun createList(list: ReminderList): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-lst"),
                method = "POST",
                path = RemindersApiRoutes.LISTS,
                bodyJson = RemindersJsonCodec.encodeCreateListBody(list),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseSnapshot(resp.bodyJson)
    }

    suspend fun updateList(list: ReminderList): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-lupd"),
                method = "PATCH",
                path = RemindersApiRoutes.list(list.id),
                bodyJson = RemindersJsonCodec.encodeUpdateListBody(list),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseSnapshot(resp.bodyJson)
    }

    suspend fun deleteList(listId: String, mode: ListDeleteMode): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val wireMode = when (mode) {
            ListDeleteMode.REASSIGN_TO_DEFAULT -> "reassign"
            ListDeleteMode.CASCADE_ITEMS -> "cascade"
        }
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-ldel"),
                method = "DELETE",
                path = "${RemindersApiRoutes.list(listId)}?mode=$wireMode",
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseSnapshot(resp.bodyJson)
    }

    private fun nextId(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"
}

package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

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

    internal suspend fun syncBanner(
        action: ReminderBannerAction,
        before: ReminderItem,
        after: ReminderItem,
    ): ReminderItem? {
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
        if (!probe.isConnected || !response.isSuccess || response.callId != attempt) return null
        val (item, snapshot) = RemindersJsonCodec.parseItemResponse(response.bodyJson)
        if (item == null || item.id != after.id || item.revision < after.revision ||
            snapshot?.items?.singleOrNull { it.id == item.id } != item
        ) return null
        return item.takeIf {
            when (action) {
                ReminderBannerAction.COMPLETE -> it.completed ||
                    (before.recurrence != ReminderRecurrence.NONE && before.dueDate != null &&
                        it.dueDate != null && it.dueDate > before.dueDate)
                ReminderBannerAction.SNOOZE -> !it.completed && it.snoozedUntilMs == after.snoozedUntilMs
                ReminderBannerAction.DISMISS -> !it.completed && it.notifiedAtMs == after.notifiedAtMs
            }
        }
    }

    suspend fun completeItem(itemId: String): RemindersSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("rem-done"),
                method = "POST",
                path = RemindersApiRoutes.complete(itemId),
                bodyJson = "{}",
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return RemindersJsonCodec.parseItemResponse(resp.bodyJson).second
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

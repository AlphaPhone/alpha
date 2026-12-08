package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class RemindersStore(
    private val persistence: RemindersPersistence,
    private val agentClient: RemindersAgentClient,
    private val alarmScheduler: ReminderAlarmScheduler,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    private val _uiState: MutableStateFlow<RemindersUiState>

    init {
        val lists = persistence.loadLists()
        val items = persistence.loadItems()
        val now = nowProvider()
        val zone = zoneProvider()
        _uiState = MutableStateFlow(
            RemindersUiState(
                lists = lists,
                items = items,
                agentLive = agentClient.isLive,
                tabCounts = RemindersOrganizer.computeTabCounts(items, null, now, zone),
            ),
        )
        alarmScheduler.syncAll(items, now, zone)
    }

    val uiState: StateFlow<RemindersUiState> = _uiState.asStateFlow()

    fun setAgentLive(live: Boolean) {
        _uiState.update { it.copy(agentLive = live) }
    }

    fun selectTab(tab: ReminderTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun selectList(listId: String?) {
        val now = nowProvider()
        val zone = zoneProvider()
        _uiState.update { state ->
            state.copy(
                selectedListId = listId,
                tabCounts = RemindersOrganizer.computeTabCounts(state.items, listId, now, zone),
            )
        }
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun updateQuickTitle(text: String) {
        _uiState.update { it.copy(quickTitle = text) }
    }

    fun clearStatusNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun openNewEditor(
        initialTitle: String = "",
        initialDueDate: String? = null,
        initialDueMinute: Int? = null,
    ) {
        val now = nowProvider()
        val zone = zoneProvider()
        val defaultDue = initialDueDate ?: when (_uiState.value.activeTab) {
            ReminderTab.TODAY, ReminderTab.OVERDUE -> ReminderTimeMath.todayCivilDate(now, zone)
            ReminderTab.UPCOMING -> ReminderTimeMath.addDays(ReminderTimeMath.todayCivilDate(now, zone), 1)
            ReminderTab.COMPLETED -> null
        }
        val activeList = _uiState.value.selectedListId ?: DEFAULT_REMINDER_LIST_ID
        _uiState.update {
            it.copy(
                editorDraft = ReminderEditorDraft(
                    editingItemId = null,
                    title = initialTitle,
                    listId = activeList,
                    dueDate = defaultDue,
                    dueMinute = initialDueMinute,
                    alertMinutes = if (defaultDue != null) 0 else null,
                ),
            )
        }
    }

    fun openEditEditor(itemId: String): Boolean {
        val item = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        _uiState.update {
            it.copy(
                editorDraft = ReminderEditorDraft(
                    editingItemId = item.id,
                    title = item.title,
                    notes = item.notes,
                    listId = item.listId,
                    dueDate = item.dueDate,
                    dueMinute = item.dueMinute,
                    alertMinutes = item.alertMinutes,
                    recurrence = item.recurrence,
                    priority = item.priority,
                    flagged = item.flagged,
                    subtasks = item.subtasks,
                ),
            )
        }
        return true
    }

    fun updateEditorDraft(transform: (ReminderEditorDraft) -> ReminderEditorDraft) {
        _uiState.update { state ->
            val current = state.editorDraft ?: return@update state
            state.copy(editorDraft = transform(current))
        }
    }

    fun closeEditor() {
        _uiState.update { it.copy(editorDraft = null) }
    }

    suspend fun quickCreateFromInput(): ReminderItem? {
        val title = _uiState.value.quickTitle.trim()
        if (title.isEmpty()) return null
        val now = nowProvider()
        val zone = zoneProvider()
        val dueDate = when (_uiState.value.activeTab) {
            ReminderTab.TODAY, ReminderTab.OVERDUE -> ReminderTimeMath.todayCivilDate(now, zone)
            ReminderTab.UPCOMING -> ReminderTimeMath.addDays(ReminderTimeMath.todayCivilDate(now, zone), 1)
            ReminderTab.COMPLETED -> ReminderTimeMath.todayCivilDate(now, zone)
        }
        val created = createReminder(
            title = title,
            notes = "",
            listId = _uiState.value.selectedListId ?: DEFAULT_REMINDER_LIST_ID,
            dueDate = dueDate,
            dueMinute = null,
            alertMinutes = 0,
            recurrence = ReminderRecurrence.NONE,
            priority = ReminderPriority.NONE,
            flagged = false,
            subtasks = emptyList(),
        )
        _uiState.update { it.copy(quickTitle = "") }
        return created
    }

    suspend fun saveEditorDraft(): ReminderItem? {
        val draft = _uiState.value.editorDraft ?: return null
        val cleanTitle = draft.title.trim()
        if (cleanTitle.isEmpty()) return null
        val saved = if (draft.editingItemId == null) {
            createReminder(
                title = cleanTitle,
                notes = draft.notes.trim(),
                listId = draft.listId,
                dueDate = draft.dueDate,
                dueMinute = if (draft.dueDate == null) null else draft.dueMinute,
                alertMinutes = if (draft.dueDate == null) null else (draft.alertMinutes ?: 0),
                recurrence = if (draft.dueDate == null) ReminderRecurrence.NONE else draft.recurrence,
                priority = draft.priority,
                flagged = draft.flagged,
                subtasks = draft.subtasks.filter { it.title.isNotBlank() },
            )
        } else {
            updateReminder(
                itemId = draft.editingItemId,
                title = cleanTitle,
                notes = draft.notes.trim(),
                listId = draft.listId,
                dueDate = draft.dueDate,
                dueMinute = if (draft.dueDate == null) null else draft.dueMinute,
                alertMinutes = if (draft.dueDate == null) null else (draft.alertMinutes ?: 0),
                recurrence = if (draft.dueDate == null) ReminderRecurrence.NONE else draft.recurrence,
                priority = draft.priority,
                flagged = draft.flagged,
                subtasks = draft.subtasks.filter { it.title.isNotBlank() },
            )
        }
        _uiState.update { it.copy(editorDraft = null) }
        return saved
    }

    suspend fun createReminder(
        title: String,
        notes: String = "",
        listId: String = DEFAULT_REMINDER_LIST_ID,
        dueDate: String? = null,
        dueMinute: Int? = null,
        alertMinutes: Int? = if (dueDate != null) 0 else null,
        recurrence: ReminderRecurrence = ReminderRecurrence.NONE,
        priority: ReminderPriority = ReminderPriority.NONE,
        flagged: Boolean = false,
        subtasks: List<ReminderSubtask> = emptyList(),
    ): ReminderItem {
        val now = nowProvider()
        val zone = zoneProvider()
        val item = ReminderItem(
            id = "rem-${UUID.randomUUID().toString().take(8)}",
            listId = listId.ifBlank { DEFAULT_REMINDER_LIST_ID },
            title = title.trim(),
            notes = notes,
            dueDate = dueDate,
            dueMinute = if (dueDate == null) null else dueMinute,
            alertMinutes = if (dueDate == null) null else alertMinutes,
            recurrence = if (dueDate == null) ReminderRecurrence.NONE else recurrence,
            priority = priority,
            flagged = flagged,
            subtasks = subtasks,
            completed = false,
            revision = 1,
            createdAtMs = now,
            updatedAtMs = now,
        )
        persistence.upsertItem(item)
        scheduleAlarmForItem(item, now, zone)
        refreshFromPersistence(notice = null)
        val remoteSnapshot = agentClient.createItem(item)
        if (remoteSnapshot != null) {
            applyRemoteSnapshot(remoteSnapshot, emptyList())
        }
        return _uiState.value.items.firstOrNull { it.id == item.id } ?: item
    }

    suspend fun updateReminder(
        itemId: String,
        title: String,
        notes: String,
        listId: String,
        dueDate: String?,
        dueMinute: Int?,
        alertMinutes: Int?,
        recurrence: ReminderRecurrence,
        priority: ReminderPriority,
        flagged: Boolean,
        subtasks: List<ReminderSubtask>,
    ): ReminderItem? {
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return null
        val now = nowProvider()
        val zone = zoneProvider()
        val timingChanged = existing.dueDate != dueDate ||
            existing.dueMinute != dueMinute ||
            existing.alertMinutes != alertMinutes ||
            existing.recurrence != recurrence
        val updated = existing.copy(
            title = title,
            notes = notes,
            listId = listId.ifBlank { DEFAULT_REMINDER_LIST_ID },
            dueDate = dueDate,
            dueMinute = if (dueDate == null) null else dueMinute,
            alertMinutes = if (dueDate == null) null else alertMinutes,
            recurrence = if (dueDate == null) ReminderRecurrence.NONE else recurrence,
            priority = priority,
            flagged = flagged,
            subtasks = subtasks,
            snoozedUntilMs = if (timingChanged) null else existing.snoozedUntilMs,
            notifiedAtMs = if (timingChanged) null else existing.notifiedAtMs,
            revision = existing.revision + 1,
            updatedAtMs = now,
        )
        persistence.upsertItem(updated)
        scheduleAlarmForItem(updated, now, zone)
        refreshFromPersistence(notice = null)
        val remoteSnapshot = agentClient.updateItem(updated, expectedRevision = existing.revision)
        if (remoteSnapshot != null) {
            applyRemoteSnapshot(remoteSnapshot, emptyList())
        }
        return _uiState.value.items.firstOrNull { it.id == itemId } ?: updated
    }

    suspend fun toggleComplete(itemId: String): Boolean {
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        val now = nowProvider()
        val zone = zoneProvider()
        if (!existing.completed) {
            val nextDate = existing.dueDate?.let { ReminderTimeMath.advanceRecurrenceDate(it, existing.recurrence) }
            val nextItem = if (nextDate != null) {
                existing.copy(
                    dueDate = nextDate,
                    snoozedUntilMs = null,
                    notifiedAtMs = null,
                    revision = existing.revision + 1,
                    updatedAtMs = now,
                )
            } else {
                existing.copy(
                    completed = true,
                    completedAtMs = now,
                    snoozedUntilMs = null,
                    revision = existing.revision + 1,
                    updatedAtMs = now,
                )
            }
            persistence.upsertItem(nextItem)
            scheduleAlarmForItem(nextItem, now, zone)
            val notice = if (nextDate != null) "Scheduled next occurrence for $nextDate" else null
            refreshFromPersistence(notice = notice)
            val remote = agentClient.completeItem(itemId)
            if (remote != null) applyRemoteSnapshot(remote, emptyList())
        } else {
            val reopened = existing.copy(
                completed = false,
                completedAtMs = null,
                revision = existing.revision + 1,
                updatedAtMs = now,
            )
            persistence.upsertItem(reopened)
            scheduleAlarmForItem(reopened, now, zone)
            refreshFromPersistence(notice = null)
            val remote = agentClient.reopenItem(itemId)
            if (remote != null) applyRemoteSnapshot(remote, emptyList())
        }
        return true
    }

    suspend fun snoozeReminder(itemId: String, minutes: Int): Boolean {
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        val clampedMinutes = minutes.coerceIn(1, 7 * 24 * 60)
        val now = nowProvider()
        val zone = zoneProvider()
        val untilMs = now + clampedMinutes * 60_000L
        val snoozed = existing.copy(
            completed = false,
            completedAtMs = null,
            snoozedUntilMs = untilMs,
            notifiedAtMs = null,
            revision = existing.revision + 1,
            updatedAtMs = now,
        )
        persistence.upsertItem(snoozed)
        scheduleAlarmForItem(snoozed, now, zone)
        refreshFromPersistence(notice = "Snoozed for ${formatSnoozeDuration(clampedMinutes)}")
        val remote = agentClient.snoozeItem(itemId, clampedMinutes, untilMs)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    suspend fun toggleFlag(itemId: String): Boolean {
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        val now = nowProvider()
        val updated = existing.copy(
            flagged = !existing.flagged,
            revision = existing.revision + 1,
            updatedAtMs = now,
        )
        persistence.upsertItem(updated)
        refreshFromPersistence(notice = null)
        val remote = agentClient.updateItem(updated, expectedRevision = existing.revision)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    suspend fun toggleSubtask(itemId: String, subtaskId: String): Boolean {
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        val now = nowProvider()
        val updatedSubtasks = existing.subtasks.map { sub ->
            if (sub.id == subtaskId) sub.copy(done = !sub.done) else sub
        }
        val updated = existing.copy(
            subtasks = updatedSubtasks,
            revision = existing.revision + 1,
            updatedAtMs = now,
        )
        persistence.upsertItem(updated)
        refreshFromPersistence(notice = null)
        val remote = agentClient.updateItem(updated, expectedRevision = existing.revision)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    suspend fun deleteReminder(itemId: String): Boolean {
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        persistence.deleteItem(itemId)
        alarmScheduler.cancel(itemId)
        refreshFromPersistence(notice = null, recentlyDeleted = existing)
        val remote = agentClient.deleteItem(itemId)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    suspend fun undoDelete(): Boolean {
        val deleted = _uiState.value.recentlyDeleted ?: return false
        val now = nowProvider()
        val zone = zoneProvider()
        persistence.upsertItem(deleted)
        scheduleAlarmForItem(deleted, now, zone)
        refreshFromPersistence(notice = "Reminder restored", recentlyDeleted = null)
        val remote = agentClient.restoreItem(deleted)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    fun dismissUndoDelete() {
        _uiState.update { it.copy(recentlyDeleted = null) }
    }

    suspend fun createList(name: String): ReminderList? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val now = nowProvider()
        val list = ReminderList(
            id = "list-${UUID.randomUUID().toString().take(8)}",
            name = trimmed,
            color = "accent",
            icon = "list",
            isDefault = false,
            order = _uiState.value.lists.size,
            createdAtMs = now,
            updatedAtMs = now,
        )
        persistence.upsertList(list)
        refreshFromPersistence(notice = "Created list $trimmed")
        val remote = agentClient.createList(list)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return list
    }

    suspend fun syncWithAgent(): Boolean {
        _uiState.update { it.copy(isSyncing = true, agentLive = agentClient.isLive) }
        val result = agentClient.fetchSnapshotAndTasks()
        if (!result.ok) {
            _uiState.update {
                it.copy(
                    isSyncing = false,
                    agentLive = agentClient.isLive,
                )
            }
            return false
        }
        if (result.snapshot != null) {
            applyRemoteSnapshot(result.snapshot, result.scheduledTasks)
        } else if (result.scheduledTasks.isNotEmpty()) {
            mergeScheduledTasksOnly(result.scheduledTasks)
        }
        _uiState.update {
            it.copy(
                isSyncing = false,
                agentLive = true,
                lastSyncedAtMs = nowProvider(),
            )
        }
        return true
    }

    fun reloadLocal() {
        refreshFromPersistence(notice = null)
    }

    private fun applyRemoteSnapshot(
        snapshot: RemindersSnapshot,
        scheduledTasks: List<ScheduledReminderTask>,
    ) {
        val now = nowProvider()
        val zone = zoneProvider()
        val mergedLists = if (snapshot.lists.isNotEmpty()) snapshot.lists else persistence.loadLists()
        val localItems = persistence.loadItems()
        val deletedTaskIds = snapshot.deletedAgentTaskIds.toSet()
        val byId = LinkedHashMap<String, ReminderItem>()
        for (item in snapshot.items) {
            byId[item.id] = item
        }
        for (local in localItems) {
            val remote = byId[local.id]
            if (remote == null) {
                if (local.updatedAtMs > snapshot.updatedAtMs && snapshot.version > 0) {
                    byId[local.id] = local
                }
            } else if (local.revision > remote.revision && local.updatedAtMs > remote.updatedAtMs) {
                byId[local.id] = local
            }
        }
        mergeTasksIntoMap(byId, scheduledTasks, deletedTaskIds, now, zone)
        val mergedItems = byId.values.toList()
        persistence.replaceAllLists(mergedLists)
        persistence.replaceAllItems(mergedItems)
        alarmScheduler.syncAll(mergedItems, now, zone)
        _uiState.update { state ->
            state.copy(
                lists = persistence.loadLists(),
                items = mergedItems,
                tabCounts = RemindersOrganizer.computeTabCounts(mergedItems, state.selectedListId, now, zone),
            )
        }
    }

    private fun mergeScheduledTasksOnly(tasks: List<ScheduledReminderTask>) {
        val now = nowProvider()
        val zone = zoneProvider()
        val byId = LinkedHashMap<String, ReminderItem>()
        persistence.loadItems().forEach { byId[it.id] = it }
        mergeTasksIntoMap(byId, tasks, emptySet(), now, zone)
        val mergedItems = byId.values.toList()
        persistence.replaceAllItems(mergedItems)
        alarmScheduler.syncAll(mergedItems, now, zone)
        _uiState.update { state ->
            state.copy(
                items = mergedItems,
                tabCounts = RemindersOrganizer.computeTabCounts(mergedItems, state.selectedListId, now, zone),
            )
        }
    }

    private fun mergeTasksIntoMap(
        byId: MutableMap<String, ReminderItem>,
        tasks: List<ScheduledReminderTask>,
        deletedTaskIds: Set<String>,
        now: Long,
        zone: ZoneId,
    ) {
        for (task in tasks) {
            if (!task.ownerVisible) continue
            if (!task.kind.contains("reminder", ignoreCase = true)) continue
            if (task.taskId in deletedTaskIds) continue
            if (task.status == "dismissed") continue
            val existing = byId.values.firstOrNull {
                it.agentTaskId == task.taskId || (task.alphaReminderId != null && it.id == task.alphaReminderId)
            }
            if (existing != null) continue
            val parsedTiming = ReminderTimeMath.parseIsoToLocalDateAndMinute(task.triggerAtIso, zone)
            val id = task.alphaReminderId ?: "task-${task.taskId}"
            byId[id] = ReminderItem(
                id = id,
                listId = task.listId?.takeIf { it.isNotBlank() } ?: DEFAULT_REMINDER_LIST_ID,
                title = task.title,
                notes = task.notes,
                dueDate = parsedTiming?.first,
                dueMinute = parsedTiming?.second,
                alertMinutes = if (parsedTiming != null) 0 else null,
                priority = task.priority,
                completed = task.status == "completed",
                completedAtMs = if (task.status == "completed") now else null,
                agentTaskId = task.taskId,
                revision = 1,
                createdAtMs = now,
                updatedAtMs = now,
            )
        }
    }

    private fun scheduleAlarmForItem(item: ReminderItem, now: Long, zone: ZoneId) {
        val triggerAt = ReminderTimeMath.alertTriggerMs(item, zone)
        if (triggerAt != null && triggerAt > now && !item.completed) {
            alarmScheduler.schedule(item, triggerAt)
        } else {
            alarmScheduler.cancel(item.id)
        }
    }

    private fun refreshFromPersistence(
        notice: String?,
        recentlyDeleted: ReminderItem? = _uiState.value.recentlyDeleted,
    ) {
        val lists = persistence.loadLists()
        val items = persistence.loadItems()
        val now = nowProvider()
        val zone = zoneProvider()
        _uiState.update { state ->
            state.copy(
                lists = lists,
                items = items,
                statusNotice = notice ?: state.statusNotice,
                recentlyDeleted = recentlyDeleted,
                tabCounts = RemindersOrganizer.computeTabCounts(items, state.selectedListId, now, zone),
            )
        }
    }

    private fun formatSnoozeDuration(minutes: Int): String = when {
        minutes >= 1440 -> "${minutes / 1440}d"
        minutes >= 60 && minutes % 60 == 0 -> "${minutes / 60}h"
        else -> "${minutes}m"
    }
}

object RemindersContextBuilder {
    fun fromState(state: RemindersUiState): ForegroundContextSnapshot {
        val draft = state.editorDraft
        if (draft != null) {
            val label = draft.title.trim().ifEmpty { "New reminder" }
            return ForegroundContextSnapshot(
                view = "reminders",
                route = if (draft.editingItemId == null) "/reminders/new" else "/reminders/item/${draft.editingItemId}",
                screen = "reminders-editor",
                focusedEntityId = draft.editingItemId,
                summary = AlphaContextContract.sanitizeSummary("Editing reminder: $label"),
                metadata = buildMap {
                    put("mode", if (draft.editingItemId == null) "create" else "edit")
                    draft.dueDate?.let { put("dueDate", it) }
                    put("priority", draft.priority.wire)
                },
            )
        }
        return ForegroundContextSnapshot(
            view = "reminders",
            route = "/reminders/${state.activeTab.name.lowercase()}",
            screen = "reminders-list",
            summary = AlphaContextContract.sanitizeSummary(
                "Reminders (${state.activeTab.label}): ${state.tabCounts.today} today, ${state.tabCounts.overdue} overdue, ${state.tabCounts.upcoming} upcoming",
            ),
            metadata = mapOf(
                "tab" to state.activeTab.name.lowercase(),
                "todayCount" to state.tabCounts.today.toString(),
                "overdueCount" to state.tabCounts.overdue.toString(),
                "upcomingCount" to state.tabCounts.upcoming.toString(),
                "completedCount" to state.tabCounts.completed.toString(),
            ),
        )
    }
}

object RemindersAgentOpenHandler {
    fun apply(store: RemindersStore, verified: VerifiedAgentOpen): Boolean {
        val target = verified.parseTarget()
        if (target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "reminders")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        val segment = target.firstSegment()?.lowercase()
        when (segment) {
            "new", "create" -> {
                val title = target.queryOrPayload("title").orEmpty()
                val dueDate = target.queryOrPayload("dueDate", "due")
                val dueMinute = target.queryOrPayload("dueMinute", "time")?.let { raw ->
                    raw.toIntOrNull() ?: ReminderTimeMath.parseTimeInput(raw)
                }
                store.openNewEditor(initialTitle = title, initialDueDate = dueDate, initialDueMinute = dueMinute)
                verified.reply(true, """{"screen":"reminders-editor"}""")
                return true
            }
            "tab" -> {
                val tabName = target.secondSegment()?.lowercase()
                val tab = ReminderTab.entries.firstOrNull { it.name.equals(tabName, ignoreCase = true) }
                    ?: ReminderTab.TODAY
                store.closeEditor()
                store.selectTab(tab)
                verified.reply(true, """{"tab":"${tab.name.lowercase()}"}""")
                return true
            }
            "item" -> {
                val itemId = target.secondSegment()
                val opened = itemId != null && store.openEditEditor(itemId)
                if (opened) {
                    verified.reply(true, """{"itemId":"${BinderJsonCodec.escape(itemId!!)}"}""")
                } else {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                }
                return opened
            }
            "search" -> {
                val q = target.queryOrPayload("q", "query").orEmpty()
                store.closeEditor()
                store.updateSearch(q)
                verified.reply(true, """{"query":"${BinderJsonCodec.escape(q)}"}""")
                return true
            }
            else -> {
                store.closeEditor()
                verified.reply(true, """{"screen":"reminders-list"}""")
                return true
            }
        }
    }
}

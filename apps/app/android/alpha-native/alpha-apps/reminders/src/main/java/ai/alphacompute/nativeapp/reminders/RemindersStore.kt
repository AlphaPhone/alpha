package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.reminders.RemindersAgentClient.CompletionResult
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal fun RemindersUiState.canLeaveReminderOverview() =
    navView == ReminderNavView.Overview && searchQuery.isBlank() && editorDraft == null && listDraft == null &&
        quickTitle.isBlank() && !sortMenuOpen && recentlyDeleted == null

// spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"
private fun RemindersUiState.leavingMissingList(known: List<ReminderList>): RemindersUiState {
    if (selectedListId == null || known.any { it.id == selectedListId }) return this
    return if (navView is ReminderNavView.CustomList) {
        copy(selectedListId = null, navView = ReminderNavView.Overview, sortMenuOpen = false)
    } else copy(selectedListId = null)
}

class RemindersStore(
    private val persistence: RemindersPersistence,
    private val agentClient: RemindersAgentClient,
    private val alarmScheduler: ReminderAlarmScheduler,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val ownerScope: String? = null,
    internal val sourceCurrent: () -> Boolean = { true },
    scheduleOnCreate: Boolean = true,
    private val epoch: Long? = null,
    private val elapsedProvider: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val _uiState: MutableStateFlow<RemindersUiState>
    private var completionAttempt: CompletionOffer? = null
    private var deletionAnswered: CompletableDeferred<Unit>? = null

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
                completionOffer = activeUndo(items)?.offer,
                tabCounts = RemindersOrganizer.computeTabCounts(items, null, now, zone),
                smartCounts = RemindersOrganizer.computeSmartCounts(items, now, zone),
            ),
        )
        if (scheduleOnCreate && sourceCurrent()) alarmScheduler.syncAll(items, now, zone)
    }

    val uiState: StateFlow<RemindersUiState> = _uiState.asStateFlow()

    internal fun restoreInteraction(previous: RemindersStore) {
        if (!sourceCurrent() || ownerScope != previous.ownerScope) return
        val before = previous.uiState.value
        nextEditorVisit = previous.nextEditorVisit
        _uiState.update { fresh ->
            val list = before.selectedListId?.takeIf { selected -> fresh.lists.any { it.id == selected } }
            fresh.copy(
                activeTab = before.activeTab,
                selectedListId = list,
                navView = if (before.navView is ReminderNavView.CustomList && list == null) {
                    ReminderNavView.Overview
                } else before.navView,
                sortKey = before.sortKey,
                sortAscending = before.sortAscending,
                showCompleted = before.showCompleted,
                priorityFilter = before.priorityFilter,
                searchQuery = before.searchQuery,
                quickTitle = before.quickTitle,
                quickPreset = before.quickPreset,
                completionProblem = before.completionProblem,
                editorDraft = before.editorDraft,
                editorPage = before.editorPage,
                listDraft = before.listDraft,
                tabCounts = RemindersOrganizer.computeTabCounts(fresh.items, list, nowProvider(), zoneProvider()),
            )
        }
    }

    internal fun canOpenOtherLists(shown: RemindersUiState): Boolean =
        sourceCurrent() && uiState.value === shown && shown.canLeaveReminderOverview()

    internal fun hasActiveDraft(): Boolean {
        val state = uiState.value
        val editor = state.editorDraft
        return state.quickTitle.isNotBlank() || state.listDraft != null ||
            (editor != null && (editor.changed || editor.title.isNotBlank()))
    }

    fun updateQuickPreset(preset: QuickReminderDay?) {
        _uiState.update { it.copy(quickPreset = preset) }
    }

    fun setAgentLive(live: Boolean) {
        _uiState.update { it.copy(agentLive = live) }
    }

    fun selectTab(tab: ReminderTab) {
        val mappedSmart = when (tab) {
            ReminderTab.TODAY -> ReminderSmartView.TODAY
            ReminderTab.OVERDUE -> ReminderSmartView.OVERDUE
            ReminderTab.UPCOMING -> ReminderSmartView.SCHEDULED
            ReminderTab.COMPLETED -> ReminderSmartView.COMPLETED
        }
        _uiState.update {
            it.copy(
                activeTab = tab,
                navView = ReminderNavView.Smart(mappedSmart),
                sortMenuOpen = false,
            )
        }
    }

    fun selectList(listId: String?) {
        val now = nowProvider()
        val zone = zoneProvider()
        _uiState.update { state ->
            state.copy(
                selectedListId = listId,
                navView = if (listId == null) ReminderNavView.Overview else ReminderNavView.CustomList(listId),
                sortMenuOpen = false,
                tabCounts = RemindersOrganizer.computeTabCounts(state.items, listId, now, zone),
            )
        }
    }

    fun openSmartView(view: ReminderSmartView) {
        val mappedTab = when (view) {
            ReminderSmartView.TODAY -> ReminderTab.TODAY
            ReminderSmartView.OVERDUE -> ReminderTab.OVERDUE
            ReminderSmartView.SCHEDULED, ReminderSmartView.ALL -> ReminderTab.UPCOMING
            ReminderSmartView.COMPLETED -> ReminderTab.COMPLETED
        }
        _uiState.update {
            it.copy(
                activeTab = mappedTab,
                selectedListId = null,
                navView = ReminderNavView.Smart(view),
                searchQuery = "",
                sortMenuOpen = false,
            )
        }
    }

    fun openCustomList(listId: String) {
        val now = nowProvider()
        val zone = zoneProvider()
        _uiState.update { state ->
            state.copy(
                selectedListId = listId,
                navView = ReminderNavView.CustomList(listId),
                searchQuery = "",
                sortMenuOpen = false,
                tabCounts = RemindersOrganizer.computeTabCounts(state.items, listId, now, zone),
            )
        }
    }

    fun navigateToOverview() {
        val now = nowProvider()
        val zone = zoneProvider()
        _uiState.update { state ->
            state.copy(
                selectedListId = null,
                navView = ReminderNavView.Overview,
                quickTitle = "",
                quickPreset = null,
                sortMenuOpen = false,
                tabCounts = RemindersOrganizer.computeTabCounts(state.items, null, now, zone),
            )
        }
    }

    fun setSortKey(sortKey: ReminderSortKey) {
        _uiState.update { state ->
            val nextAscending = if (state.sortKey == sortKey) !state.sortAscending else sortKey.defaultAscending
            state.copy(sortKey = sortKey, sortAscending = nextAscending, sortMenuOpen = false)
        }
    }

    fun toggleShowCompleted() {
        _uiState.update { it.copy(showCompleted = !it.showCompleted, sortMenuOpen = false) }
    }

    fun setPriorityFilter(priority: ReminderPriority) {
        _uiState.update { it.copy(priorityFilter = priority, sortMenuOpen = false) }
    }

    fun setSortMenuOpen(open: Boolean) {
        _uiState.update {
            val eligible = it.navView != ReminderNavView.Overview && it.searchQuery.isBlank() && it.editorDraft == null
            it.copy(sortMenuOpen = open && eligible)
        }
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query, sortMenuOpen = false) }
    }

    fun updateQuickTitle(text: String) {
        _uiState.update { it.copy(quickTitle = text) }
    }

    fun clearStatusNotice() {
        _uiState.update { it.copy(statusNotice = null, completionProblem = null) }
    }

    internal fun displayedItems(state: RemindersUiState) =
        state.displayGroups(nowProvider(), zoneProvider()).flatMap { it.items }

    internal fun editorToday() = ReminderTimeMath.todayCivilDate(nowProvider(), zoneProvider())

    private var nextEditorVisit = 1L

    internal fun openListEditor(initial: ReminderList?) {
        val draft = ReminderListDraft(
            nextEditorVisit++, initial?.id, initial?.name.orEmpty(), initial?.color ?: "blue", initial?.icon ?: "list",
        )
        _uiState.update { state ->
            if (state.listDraft != null || state.editorDraft != null || state.sortMenuOpen ||
                (initial == null && (state.navView != ReminderNavView.Overview || state.searchQuery.isNotBlank()))
            ) state else state.copy(listDraft = draft)
        }
    }

    internal fun updateListDraft(visit: Long, transform: (ReminderListDraft) -> ReminderListDraft) {
        _uiState.update { state ->
            val draft = state.listDraft ?: return@update state
            if (draft.visit == visit) state.copy(listDraft = transform(draft)) else state
        }
    }

    internal fun closeListEditor(draft: ReminderListDraft) {
        _uiState.update { if (it.listDraft === draft) it.copy(listDraft = null) else it }
    }

    internal suspend fun saveListDraft(draft: ReminderListDraft): ReminderList? {
        if (!sourceCurrent() || _uiState.value.listDraft !== draft || draft.name.isBlank()) return null
        closeListEditor(draft)
        val id = draft.editingListId
        return if (id == null) createList(draft.name, draft.color, draft.icon)
        else updateList(id, draft.name, draft.color, draft.icon)
    }

    fun openNewEditor(
        initialTitle: String = "",
        initialDueDate: String? = null,
        initialDueMinute: Int? = null,
    ) {
        val state = _uiState.value
        val timeOnlyDate = initialDueMinute?.let { editorToday() }
        val defaultDue = initialDueDate ?: timeOnlyDate ?: when (val nav = state.navView) {
            is ReminderNavView.Smart -> when (nav.view) {
                ReminderSmartView.TODAY, ReminderSmartView.SCHEDULED, ReminderSmartView.OVERDUE ->
                    editorToday()
                ReminderSmartView.ALL, ReminderSmartView.COMPLETED -> null
            }
            is ReminderNavView.CustomList -> null
            ReminderNavView.Overview -> null
        }
        val activeList = when (val nav = state.navView) {
            is ReminderNavView.CustomList -> nav.listId
            else -> state.selectedListId ?: DEFAULT_REMINDER_LIST_ID
        }
        val visit = nextEditorVisit++
        _uiState.update {
            it.copy(
                editorDraft = ReminderEditorDraft(
                    visit = visit,
                    editingItemId = null,
                    title = initialTitle,
                    listId = activeList,
                    dueDate = defaultDue,
                    dueMinute = initialDueMinute,
                    alertMinutes = if (defaultDue != null) 0 else null,
                ),
                editorPage = ReminderEditorPage.FORM,
                sortMenuOpen = false,
            )
        }
    }

    internal fun startAlerts() {
        if (!sourceCurrent()) return
        val saved = persistence.loadItems()
        if (sourceCurrent()) alarmScheduler.syncAll(saved, nowProvider(), zoneProvider())
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    internal fun openBanner(saved: ReminderItem): Boolean {
        if (!sourceCurrent() || hasActiveDraft() || saved.completed || saved.notifiedAtMs == null) return false
        val shown = uiState.value.items.firstOrNull { it.id == saved.id } ?: return false
        if (shown != saved) {
            if (shown.notifiedAtMs != null || shown.copy(notifiedAtMs = saved.notifiedAtMs) != saved) return false
            _uiState.update { state -> state.copy(items = state.items.map { if (it.id == saved.id) saved else it }) }
        }
        return openEditEditor(saved.id)
    }

    fun openEditEditor(itemId: String): Boolean {
        val item = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        val visit = nextEditorVisit++
        _uiState.update {
            it.copy(
                editorDraft = ReminderEditorDraft(
                    visit = visit,
                    editingItemId = item.id,
                    originalRevision = item.revision,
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
                editorPage = ReminderEditorPage.FORM,
                sortMenuOpen = false,
            )
        }
        return true
    }

    fun updateEditorDraft(transform: (ReminderEditorDraft) -> ReminderEditorDraft) {
        _uiState.update { state ->
            val current = state.editorDraft ?: return@update state
            state.copy(editorDraft = current.edited(transform))
        }
    }

    fun closeEditor() {
        _uiState.update { it.copy(editorDraft = null, editorPage = ReminderEditorPage.FORM) }
    }

    fun setEditorPage(page: ReminderEditorPage) {
        _uiState.update { if (it.editorDraft == null) it else it.copy(editorPage = page) }
    }

    suspend fun quickCreateFromInput(explicitDueDate: String? = null): ReminderItem? {
        if (!sourceCurrent()) return null
        val state = _uiState.value
        val title = state.quickTitle.trim()
        if (title.isEmpty()) return null
        val today = editorToday()
        val explicit = explicitDueDate?.let { ReminderTimeMath.parseCivilDate(it)?.toString() ?: return null }
        val preset = when (state.quickPreset) {
            QuickReminderDay.TODAY -> today
            QuickReminderDay.TOMORROW -> ReminderTimeMath.addDays(today, 1)
            null -> null
        }
        val dueDate = explicit ?: preset ?: when (val nav = state.navView) {
            is ReminderNavView.Smart -> when (nav.view) {
                ReminderSmartView.TODAY, ReminderSmartView.SCHEDULED, ReminderSmartView.OVERDUE -> today
                ReminderSmartView.ALL, ReminderSmartView.COMPLETED -> null
            }
            is ReminderNavView.CustomList -> null
            ReminderNavView.Overview -> when (state.activeTab) {
                ReminderTab.TODAY, ReminderTab.OVERDUE, ReminderTab.COMPLETED -> today
                ReminderTab.UPCOMING -> ReminderTimeMath.addDays(today, 1)
            }
        }
        val targetListId = when (val nav = state.navView) {
            is ReminderNavView.CustomList -> nav.listId
            else -> state.selectedListId ?: DEFAULT_REMINDER_LIST_ID
        }
        val created = createReminder(
            title = title,
            notes = "",
            listId = targetListId,
            dueDate = dueDate,
            dueMinute = null,
            alertMinutes = if (dueDate != null) 0 else null,
            recurrence = ReminderRecurrence.NONE,
            priority = ReminderPriority.NONE,
            flagged = false,
            subtasks = emptyList(),
            onPersisted = { _uiState.update { it.copy(quickTitle = "", quickPreset = null) } },
        )
        return created
    }

    suspend fun saveEditorDraft(): ReminderItem? {
        if (!sourceCurrent()) return null
        val draft = _uiState.value.editorDraft ?: return null
        val cleanTitle = draft.title.trim()
        if (cleanTitle.isEmpty()) return null
        fun reject(message: String): ReminderItem? {
            _uiState.update { it.copy(editorDraft = draft.copy(error = message)) }
            return null
        }
        if (draft.editingItemId != null) {
            val item = persistence.loadItems().firstOrNull { it.id == draft.editingItemId }
            if (item == null || item.revision != draft.originalRevision) {
                refreshFromPersistence(notice = null)
                return reject("This reminder changed. Copy your edits and reopen the latest version.")
            }
        }
        if (draft.listId != DEFAULT_REMINDER_LIST_ID && persistence.loadLists().none { it.id == draft.listId }) {
            return reject("This list no longer exists. Choose a different list.")
        }
        val dueDate = draft.dueDate?.let {
            ReminderTimeMath.parseCivilDate(it)?.toString() ?: return reject("Choose a valid due date.")
        }
        if (draft.dueMinute != null && (dueDate == null || draft.dueMinute !in 0..1439)) {
            return reject("Choose a valid due date and time.")
        }
        val saved = if (draft.editingItemId == null) {
            createReminder(
                title = cleanTitle,
                notes = draft.notes.trim(),
                listId = draft.listId,
                dueDate = dueDate,
                dueMinute = draft.dueMinute,
                alertMinutes = if (dueDate == null) null else draft.alertMinutes,
                recurrence = if (dueDate == null) ReminderRecurrence.NONE else draft.recurrence,
                priority = draft.priority,
                flagged = draft.flagged,
                subtasks = draft.subtasks.filter { it.title.isNotBlank() },
                onPersisted = ::closeEditor,
            )
        } else {
            updateReminder(
                itemId = draft.editingItemId,
                title = cleanTitle,
                notes = draft.notes.trim(),
                listId = draft.listId,
                dueDate = dueDate,
                dueMinute = draft.dueMinute,
                alertMinutes = if (dueDate == null) null else draft.alertMinutes,
                recurrence = if (dueDate == null) ReminderRecurrence.NONE else draft.recurrence,
                priority = draft.priority,
                flagged = draft.flagged,
                subtasks = draft.subtasks.filter { it.title.isNotBlank() },
                onPersisted = ::closeEditor,
            )
        }
        return saved ?: reject("This reminder could not be saved. Reopen the latest version.")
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
        onPersisted: () -> Unit = {},
    ): ReminderItem {
        if (!sourceCurrent()) throw CancellationException("Reminder source changed")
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
        persistence.atomic { settleCompletion(); persistence.upsertItem(item) }
        alarmScheduler.sync(item, now, zone)
        refreshFromPersistence(notice = null)
        onPersisted()
        val remoteSnapshot = agentClient.createItem(item)
        if (remoteSnapshot != null) {
            applyRemoteSnapshot(remoteSnapshot, emptyList(), created = item.takeIf { it.dueDate != null })
        }
        return _uiState.value.items.firstOrNull { it.id == item.id } ?: item
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    private fun commitChange(before: ReminderItem, after: ReminderItem, undo: CompletionUndo? = null): Boolean {
        val changed = persistence.atomic {
            if (!persistence.replaceCurrentItem(before, after)) return@atomic false
            persistence.saveUndo(undo)
            true
        }
        if (!changed) {
            refreshFromPersistence(notice = "This reminder changed. Review the latest version.")
            return false
        }
        completionAttempt = null
        retireBanner(before, after)
        return true
    }

    private fun keepLocalFiring(local: ReminderItem, remote: ReminderItem, zone: ZoneId): Boolean {
        if (local.notifiedAtMs == null) return false
        if (local.revision == remote.revision) {
            return ReminderTimeMath.alertTriggerMs(local, zone) == ReminderTimeMath.alertTriggerMs(remote, zone)
        }
        return remote.notifiedAtMs == null && !local.completed && !remote.completed &&
            local.createdAtMs == remote.createdAtMs && local.history == remote.history &&
            local.dueDate == remote.dueDate && local.dueMinute == remote.dueMinute &&
            local.alertMinutes == remote.alertMinutes && local.recurrence == remote.recurrence &&
            local.snoozedUntilMs == remote.snoozedUntilMs
    }

    private fun retireBanner(before: ReminderItem, after: ReminderItem?) {
        val occurrence = before.notifiedAtMs
        val replaced = occurrence != null && after?.notifiedAtMs != null &&
            !ReminderAlarmContract.matchesBanner(after, before.revision, occurrence)
        if (after == null) alarmScheduler.cancel(before.id)
        else if (replaced) alarmScheduler.cancel(after)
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
        onPersisted: () -> Unit = {},
    ): ReminderItem? {
        if (!sourceCurrent()) return null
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
        if (!commitChange(existing, updated)) return null
        alarmScheduler.sync(updated, now, zone)
        refreshFromPersistence(notice = null)
        onPersisted()
        val remoteSnapshot = agentClient.updateItem(updated, expectedRevision = existing.revision)
        if (remoteSnapshot != null) {
            applyRemoteSnapshot(remoteSnapshot, emptyList())
        }
        return _uiState.value.items.firstOrNull { it.id == itemId } ?: updated
    }

    suspend fun toggleComplete(itemId: String): Boolean {
        if (!sourceCurrent()) return false
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        val now = nowProvider()
        val zone = zoneProvider()
        if (!existing.completed) {
            if (existing.revision >= Int.MAX_VALUE - 1) return false
            val offer = CompletionOffer(UUID.randomUUID().toString(), now, elapsedProvider())
            val next = ReminderAlarmContract.complete(existing, now, zone)
            val local = !agentClient.isLive
            val hold = if (local) CompletionUndo.create(offer, existing, next, ownerScope) else null
            if (!commitChange(existing, next, hold)) return false
            alarmScheduler.sync(next, now, zone)
            _uiState.update { it.copy(completionProblem = null, statusNotice = null) }
            refreshFromPersistence(notice = null, recentlyDeleted = null)
            if (local) return true
            completionAttempt = offer
            val result = agentClient.completeItem(itemId, existing.revision)
            val latest = if (result != CompletionResult.Refused ||
                persistence.loadRevisions().items[itemId] == existing.revision
            ) null else try {
                agentClient.fetchSnapshotAndTasks().snapshot
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (!sourceCurrent() || completionAttempt != offer) return false
            completionAttempt = null
            if (result == CompletionResult.Refused) {
                if (persistence.replaceCurrentItem(next, existing)) restoreSchedule(existing)
                if (latest != null) {
                    applyRemoteSnapshot(latest, emptyList())
                    if (latest.items.none { it.id == itemId && it.revision >= existing.revision } &&
                        commitChange(existing, next, CompletionUndo.create(offer, existing, next, ownerScope))
                    ) {
                        alarmScheduler.sync(next, now, zone)
                        refreshFromPersistence(notice = null)
                        return true
                    }
                }
                return completionFailed("Completion refused. Check the latest reminder.")
            }
            if (result !is CompletionResult.Confirmed || result.item.completed != next.completed ||
                (!next.completed && (result.item.dueDate ?: "") < (next.dueDate ?: ""))
            ) return completionFailed("Completion unconfirmed. Check again before retrying.")
            val remote = result.item
            val held = if (result.undo != null && ownerScope != null && epoch != null &&
                offer.live(nowProvider(), elapsedProvider())
            ) CompletionUndo.create(offer, existing, remote, ownerScope, epoch, result.undo) else null
            val accepted = persistence.atomic {
                if (!persistence.replaceCurrentItem(next, remote, result.version)) return@atomic false
                persistence.saveUndo(held)
                true
            }
            if (!accepted) return completionFailed("Reminder changed. Check the latest version.")
            if (ReminderTimeMath.alertTriggerMs(next, zone) != ReminderTimeMath.alertTriggerMs(remote, zone)) {
                alarmScheduler.sync(remote, nowProvider(), zone)
            }
            refreshFromPersistence(if (held == null) "Completed. Undo unavailable." else null)
        } else {
            val reopened = existing.copy(
                completed = false,
                completedAtMs = null,
                notifiedAtMs = null,
                revision = existing.revision + 1,
                updatedAtMs = now,
            )
            if (!commitChange(existing, reopened)) return false
            alarmScheduler.sync(reopened, now, zone)
            refreshFromPersistence(notice = null)
            val remote = agentClient.reopenItem(itemId)
            if (remote != null) applyRemoteSnapshot(remote, emptyList())
        }
        return true
    }

    private fun settleCompletion() {
        completionAttempt = null
        persistence.saveUndo(null)
    }

    private fun activeUndo(items: List<ReminderItem>): CompletionUndo? {
        if (!sourceCurrent()) return null
        val held = persistence.loadUndo() ?: return null
        if (held.owner != ownerScope) return null
        if (!held.offer.live(nowProvider(), elapsedProvider()) ||
            (held.key != null && epoch != null && held.epoch != epoch) || items.none(held::matches)
        ) {
            persistence.atomic {
                if (persistence.loadUndo()?.offer == held.offer) persistence.saveUndo(null)
            }
            return null
        }
        if (held.key != null && (epoch == null || !agentClient.isLive)) return null
        return held
    }

    private fun completionFailed(message: String): Boolean {
        if (sourceCurrent()) {
            refreshFromPersistence(notice = null)
            _uiState.update { it.copy(completionProblem = message) }
        }
        return false
    }

    private fun restoreSchedule(item: ReminderItem) {
        if (item.notifiedAtMs != null) alarmScheduler.cancel(item.id)
        else alarmScheduler.sync(item, nowProvider(), zoneProvider())
    }

    internal fun expireCompletion(offer: CompletionOffer) {
        if (!sourceCurrent() || uiState.value.completionOffer != offer) return
        persistence.atomic {
            if (persistence.loadUndo()?.offer == offer) persistence.saveUndo(null)
        }
        _uiState.update { it.copy(completionOffer = null) }
    }

    // spec/app/reminders/index.md, "Undo within five seconds restores a hidden deletion or reverts the completed reminder's exact prior state"
    internal suspend fun undoCompletion(offer: CompletionOffer): Boolean {
        if (!sourceCurrent() || uiState.value.completionOffer != offer) return false
        val (held, current, prior) = persistence.atomic {
            val items = persistence.loadItems()
            val hold = activeUndo(items)?.takeIf { it.offer == offer } ?: return@atomic null
            val row = items.singleOrNull { it.id == hold.itemId } ?: return@atomic null
            if (row.revision == Int.MAX_VALUE) return@atomic null
            val previous = hold.prior(row, nowProvider())
            if (hold.key == null && !persistence.replaceCurrentItem(row, previous)) return@atomic null
            persistence.saveUndo(null)
            Triple(hold, row, previous)
        } ?: return completionFailed("Undo expired or the reminder changed.")
        _uiState.update { it.copy(completionOffer = null) }
        val restored = if (held.key == null) prior else {
            completionAttempt = offer
            val result = agentClient.undoCompletion(current.id, current.revision, held.key)
            if (!sourceCurrent() || completionAttempt != offer) return false
            completionAttempt = null
            if (result == CompletionResult.Refused) return completionFailed("Undo refused. Check the latest reminder.")
            if (result !is CompletionResult.Confirmed || result.item.completed ||
                result.item.dueDate != prior.dueDate || result.item.history != prior.history ||
                result.item.snoozedUntilMs != prior.snoozedUntilMs || result.item.subtasks != prior.subtasks
            ) return completionFailed("Undo unconfirmed. Check the latest reminder.")
            val saved = result.item.copy(notifiedAtMs = prior.notifiedAtMs)
            if (!persistence.replaceCurrentItem(current, saved, result.version)) {
                return completionFailed("Reminder changed during Undo. Check the latest version.")
            }
            saved
        }
        restoreSchedule(restored)
        refreshFromPersistence("Completion undone.")
        return true
    }

    suspend fun snoozeReminder(itemId: String, minutes: Int): Boolean {
        if (!sourceCurrent()) return false
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        val clampedMinutes = minutes.coerceIn(1, 7 * 24 * 60)
        val now = nowProvider()
        val zone = zoneProvider()
        val snoozed = ReminderAlarmContract.snooze(existing, now, clampedMinutes)
        val untilMs = requireNotNull(snoozed.snoozedUntilMs)
        if (!commitChange(existing, snoozed)) return false
        alarmScheduler.sync(snoozed, now, zone)
        refreshFromPersistence(notice = "Snoozed for ${formatSnoozeDuration(clampedMinutes)}")
        val remote = agentClient.snoozeItem(itemId, clampedMinutes, untilMs)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    suspend fun toggleFlag(itemId: String): Boolean {
        if (!sourceCurrent()) return false
        val existing = _uiState.value.items.firstOrNull { it.id == itemId } ?: return false
        val now = nowProvider()
        val updated = existing.copy(
            flagged = !existing.flagged,
            revision = existing.revision + 1,
            updatedAtMs = now,
        )
        if (!commitChange(existing, updated)) return false
        alarmScheduler.sync(updated, now, zoneProvider())
        refreshFromPersistence(notice = null)
        val remote = agentClient.updateItem(updated, expectedRevision = existing.revision)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    suspend fun toggleSubtask(itemId: String, subtaskId: String): Boolean {
        if (!sourceCurrent()) return false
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
        if (!commitChange(existing, updated)) return false
        alarmScheduler.sync(updated, now, zoneProvider())
        refreshFromPersistence(notice = null)
        val remote = agentClient.updateItem(updated, expectedRevision = existing.revision)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    suspend fun deleteReminder(itemId: String): Boolean {
        if (!sourceCurrent()) return false
        val existing = _uiState.value.items.firstOrNull { it.id == itemId }
        val draft = uiState.value.editorDraft
        if (draft != null && draft.editingItemId != itemId) return false
        if (existing == null || (draft != null && draft.originalRevision != existing.revision) ||
            !persistence.atomic {
                persistence.deleteCurrentItem(existing).also { if (it) settleCompletion() }
            }
        ) {
            val message = "This reminder changed. Review the latest version before deleting."
            refreshFromPersistence(notice = message)
            if (draft != null) _uiState.update { it.copy(editorDraft = draft.copy(error = message)) }
            return false
        }
        if (draft != null) closeEditor()
        alarmScheduler.cancel(itemId)
        val answered = CompletableDeferred<Unit>()
        deletionAnswered = answered.takeIf { agentClient.isLive }
        refreshFromPersistence(notice = null, recentlyDeleted = existing)
        try {
            val remote = agentClient.deleteItem(itemId)
            if (remote != null && persistence.selected(itemId) == null) applyRemoteSnapshot(remote, emptyList())
        } finally {
            answered.complete(Unit)
        }
        return true
    }

    suspend fun undoDelete(): Boolean {
        if (!sourceCurrent()) return false
        val deleted = _uiState.value.recentlyDeleted ?: return false
        val now = nowProvider()
        val zone = zoneProvider()
        persistence.atomic { settleCompletion(); persistence.upsertItem(deleted) }
        alarmScheduler.sync(deleted, now, zone)
        refreshFromPersistence(notice = null, recentlyDeleted = null)
        val sentDeletion = deletionAnswered
        sentDeletion?.await()
        val remote = agentClient.restoreItem(deleted)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        else if (sentDeletion != null) return completionFailed("Undo unconfirmed. Check the latest reminder.")
        return true
    }

    fun dismissUndoDelete() {
        _uiState.update { it.copy(recentlyDeleted = null) }
    }

    suspend fun createList(
        name: String,
        color: String = "blue",
        icon: String = "list",
    ): ReminderList? {
        if (!sourceCurrent()) return null
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val now = nowProvider()
        val list = ReminderList(
            id = "list-${UUID.randomUUID().toString().take(8)}",
            name = trimmed,
            color = color.ifBlank { "blue" },
            icon = icon.ifBlank { "list" },
            isDefault = false,
            order = _uiState.value.lists.size,
            createdAtMs = now,
            updatedAtMs = now,
        )
        persistence.atomic { settleCompletion(); persistence.upsertList(list) }
        refreshFromPersistence(notice = null)
        val remote = agentClient.createList(list)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return list
    }

    suspend fun updateList(
        listId: String,
        name: String,
        color: String,
        icon: String,
    ): ReminderList? {
        if (!sourceCurrent()) return null
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val existing = _uiState.value.lists.firstOrNull { it.id == listId } ?: return null
        val updated = existing.copy(
            name = trimmed,
            color = color.ifBlank { existing.color },
            icon = icon.ifBlank { existing.icon },
            updatedAtMs = nowProvider(),
        )
        persistence.atomic { settleCompletion(); persistence.upsertList(updated) }
        refreshFromPersistence(notice = null)
        val remote = agentClient.updateList(updated)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return updated
    }

    suspend fun deleteList(listId: String, mode: ListDeleteMode): Boolean {
        if (!sourceCurrent()) return false
        val shown = uiState.value
        val target = shown.lists.firstOrNull { it.id == listId } ?: return false
        if (target.isDefault || target.id == DEFAULT_REMINDER_LIST_ID) return false
        val now = nowProvider()
        val affected = persistence.atomic {
            val current = persistence.loadItems()
            val members = current.filter { it.listId == listId }
            if (!sourceCurrent() || persistence.loadLists().firstOrNull { it.id == listId } != target ||
                members.toSet() != shown.items.filter { it.listId == listId }.toSet()
            ) return@atomic null
            val updated = when (mode) {
                ListDeleteMode.REASSIGN_TO_DEFAULT -> current.map { item ->
                    if (item.listId != listId) item else item.copy(
                        listId = DEFAULT_REMINDER_LIST_ID, revision = item.revision + 1, updatedAtMs = now,
                    )
                }
                ListDeleteMode.CASCADE_ITEMS -> current.filterNot { it.listId == listId }
            }
            settleCompletion()
            persistence.deleteList(listId)
            if (members.isNotEmpty()) persistence.replaceAllItems(updated)
            members
        } ?: run {
            if (sourceCurrent()) refreshFromPersistence("This list changed. Review the latest version before deleting.")
            return false
        }
        for (item in affected) {
            if (mode == ListDeleteMode.CASCADE_ITEMS || item.notifiedAtMs != null) alarmScheduler.cancel(item.id)
        }
        if ((_uiState.value.navView as? ReminderNavView.CustomList)?.listId == listId) {
            _uiState.update { it.copy(navView = ReminderNavView.Overview, selectedListId = null) }
        }
        refreshFromPersistence(notice = null)
        val remote = agentClient.deleteList(listId, mode)
        if (remote != null) applyRemoteSnapshot(remote, emptyList())
        return true
    }

    suspend fun clearCompleted(): Int {
        if (!sourceCurrent()) return 0
        val completed = uiState.value.items.filter { it.completed }
        if (completed.isEmpty()) return 0
        val cleared = persistence.atomic {
            val current = persistence.loadItems()
            if (!sourceCurrent() || current.filter { it.completed }.toSet() != completed.toSet()) return@atomic false
            settleCompletion()
            persistence.replaceAllItems(current.filterNot { it.completed })
            true
        }
        if (!cleared) {
            if (sourceCurrent()) refreshFromPersistence("Completed reminders changed. Review them before clearing.")
            return 0
        }
        completed.forEach { alarmScheduler.cancel(it.id) }
        refreshFromPersistence(notice = null)
        var latestRemote: RemindersSnapshot? = null
        val failedRemoteIds = LinkedHashSet<String>()
        for (item in completed) {
            if (!sourceCurrent()) break
            val remote = try {
                agentClient.deleteItem(item.id)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (remote != null) {
                latestRemote = remote
            } else if (agentClient.isLive) {
                failedRemoteIds += item.id
            }
        }
        if (latestRemote != null) {
            val clearedSet = completed.mapTo(HashSet()) { it.id } - failedRemoteIds
            val pruned = latestRemote.copy(
                items = latestRemote.items.filterNot { it.id in clearedSet },
            )
            applyRemoteSnapshot(pruned, emptyList())
        }
        return completed.size
    }

    suspend fun syncWithAgent(): Boolean {
        if (!sourceCurrent() || uiState.value.isSyncing) return false
        _uiState.update { it.copy(isSyncing = true, agentLive = agentClient.isLive) }
        val result = try {
            agentClient.fetchSnapshotAndTasks()
        } catch (e: CancellationException) {
            _uiState.update { it.copy(isSyncing = false) }
            throw e
        } catch (_: Throwable) {
            _uiState.update {
                it.copy(
                    isSyncing = false,
                    agentLive = agentClient.isLive,
                )
            }
            return false
        }
        if (!sourceCurrent() || !result.ok) {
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
        if (!sourceCurrent()) return
        refreshFromPersistence(notice = null)
        retryDueAlerts(uiState.value.items)
    }

    fun retryDueAlerts() {
        if (sourceCurrent()) retryDueAlerts(persistence.loadItems())
    }

    private fun retryDueAlerts(saved: List<ReminderItem>) {
        val now = nowProvider()
        val zone = zoneProvider()
        for (item in saved) {
            if (!sourceCurrent()) return
            if (ReminderAlarmContract.canFire(item, now, zone)) alarmScheduler.rearm(item, now)
        }
    }

    private fun applyRemoteSnapshot(
        snapshot: RemindersSnapshot,
        scheduledTasks: List<ScheduledReminderTask>,
        created: ReminderItem? = null,
    ) {
        if (!sourceCurrent()) return
        val now = nowProvider()
        val zone = zoneProvider()
        val (localItems, byId) = persistence.atomic {
            commitRemote(snapshot, scheduledTasks, now, zone, created)
        } ?: run {
            if (sourceCurrent()) refreshFromPersistence(notice = null)
            return
        }
        if (!sourceCurrent()) return
        for (local in localItems.values) retireBanner(local, byId[local.id])
        val mergedItems = byId.values.toList()
        for (item in mergedItems) {
            val old = localItems[item.id]
            if (old == null || old.notifiedAtMs != item.notifiedAtMs ||
                ReminderTimeMath.alertTriggerMs(old, zone) != ReminderTimeMath.alertTriggerMs(item, zone)
            ) alarmScheduler.sync(item, now, zone)
        }
        val lists = persistence.loadLists()
        _uiState.update { shown ->
            val state = shown.leavingMissingList(lists)
            state.copy(
                lists = lists,
                items = mergedItems,
                completionOffer = activeUndo(mergedItems)?.offer,
                tabCounts = RemindersOrganizer.computeTabCounts(mergedItems, state.selectedListId, now, zone),
                smartCounts = RemindersOrganizer.computeSmartCounts(mergedItems, now, zone),
            )
        }
    }

    // spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
    private fun commitRemote(
        snapshot: RemindersSnapshot,
        scheduledTasks: List<ScheduledReminderTask>,
        now: Long,
        zone: ZoneId,
        created: ReminderItem?,
    ): Pair<Map<String, ReminderItem>, Map<String, ReminderItem>>? {
        val prior = persistence.revisionsBefore(snapshot)
        if (snapshot.version < prior.version) return null
        val localLists = persistence.loadLists().associateBy { it.id }
        val lists = snapshot.lists.associateByTo(linkedMapOf()) { it.id }
        for ((id, updated) in prior.lists) {
            if (id !in localLists && lists[id]?.updatedAtMs == updated) lists.remove(id)
        }
        for ((id, local) in localLists) {
            val acknowledged = prior.lists[id]
            val remote = lists[id]
            if (remote == null && (acknowledged == null || local.updatedAtMs > acknowledged) ||
                acknowledged != null && local.updatedAtMs > acknowledged && remote?.updatedAtMs == acknowledged
            ) lists[id] = local
        }
        val localItems = persistence.loadItems().associateBy { it.id }
        if (created != null && (created.id in prior.items ||
                localItems[created.id]?.copy(notifiedAtMs = null) != created ||
                snapshot.items.singleOrNull { it.id == created.id }?.matchesCreation(created) != true)
        ) return null
        val deletedTaskIds = snapshot.deletedAgentTaskIds.toSet()
        val byId = LinkedHashMap<String, ReminderItem>()
        for (item in snapshot.items) {
            if (item.id !in localItems && prior.items[item.id] == item.revision) continue
            byId[item.id] = item
        }
        for (local in localItems.values) {
            val remote = byId[local.id]
            if (remote == null) {
                val acknowledged = prior.items[local.id]
                if (local.agentTaskId !in deletedTaskIds &&
                    ((acknowledged == null && local.agentTaskId == null) ||
                        (acknowledged != null && local.revision > acknowledged))
                ) byId[local.id] = local
            } else if (local.revision > remote.revision) {
                byId[local.id] = local
            } else if ((created?.id == local.id && local.notifiedAtMs != null) || keepLocalFiring(local, remote, zone)) {
                byId[local.id] = remote.copy(notifiedAtMs = local.notifiedAtMs)
            }
        }
        mergeTasksIntoMap(byId, scheduledTasks, deletedTaskIds, now, zone)
        if (!sourceCurrent()) return null
        persistence.commitSnapshot(lists.values.toList(), byId.values.toList(), ReminderRevisions(snapshot))
        return localItems to byId
    }

    private fun mergeScheduledTasksOnly(tasks: List<ScheduledReminderTask>) {
        if (!sourceCurrent()) return
        val now = nowProvider()
        val zone = zoneProvider()
        val (mergedItems, added) = persistence.atomic {
            val byId = persistence.loadItems().associateByTo(linkedMapOf()) { it.id }
            val existing = byId.size
            mergeTasksIntoMap(byId, tasks, emptySet(), now, zone)
            if (!sourceCurrent()) return@atomic null
            val additions = byId.values.drop(existing)
            additions.forEach(persistence::upsertItem)
            byId.values.toList() to additions
        } ?: return
        if (!sourceCurrent()) return
        alarmScheduler.syncAll(added, now, zone)
        _uiState.update { state ->
            state.copy(
                items = mergedItems,
                completionOffer = activeUndo(mergedItems)?.offer,
                tabCounts = RemindersOrganizer.computeTabCounts(mergedItems, state.selectedListId, now, zone),
                smartCounts = RemindersOrganizer.computeSmartCounts(mergedItems, now, zone),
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
        // spec/agent/index.md, "A reminder with a due time keeps one scheduled task, and the task follows what the owner does to the reminder"
        val linked = byId.values.mapNotNullTo(mutableSetOf()) { it.agentTaskId }
        for (task in tasks) {
            if (!task.ownerVisible || task.kind != "personal-assistant.reminder" || task.alphaReminderId != null) continue
            if (task.taskId in deletedTaskIds || task.taskId in linked) continue
            when (task.status) {
                "scheduled", "completed", "fired", "acknowledged" -> Unit
                else -> continue
            }
            val parsedTiming = ReminderTimeMath.parseIsoToLocalDateAndMinute(task.triggerAtIso, zone)
            if (task.triggerAtIso != null && parsedTiming == null) continue
            val id = "task-${task.taskId}"
            if (id in byId) continue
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

    private fun refreshFromPersistence(
        notice: String?,
        recentlyDeleted: ReminderItem? = _uiState.value.recentlyDeleted,
    ) {
        val lists = persistence.loadLists()
        val items = persistence.loadItems()
        val now = nowProvider()
        val zone = zoneProvider()
        _uiState.update { shown ->
            val state = shown.leavingMissingList(lists)
            state.copy(
                lists = lists,
                items = items,
                statusNotice = notice ?: state.statusNotice,
                recentlyDeleted = recentlyDeleted,
                completionOffer = activeUndo(items)?.offer,
                tabCounts = RemindersOrganizer.computeTabCounts(items, state.selectedListId, now, zone),
                smartCounts = RemindersOrganizer.computeSmartCounts(items, now, zone),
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
        state.listDraft?.let {
            return ForegroundContextSnapshot(
                view = "reminders",
                route = "/reminders",
                screen = if (it.editingListId == null) REMINDERS_NEW_LIST_LAYER else "reminders",
                summary = if (it.editingListId == null) REMINDERS_NEW_LIST_LABEL else "Reminders",
            )
        }
        val draft = state.editorDraft
        if (draft != null) {
            val creating = draft.editingItemId == null
            return ForegroundContextSnapshot(
                view = "reminders",
                route = if (creating) "/reminders/new" else "/reminders",
                screen = state.editorPage.layer,
                summary = state.editorPage.title.ifEmpty { if (creating) "New reminder" else "Edit reminder" },
                metadata = mapOf("mode" to if (creating) "create" else "edit"),
            )
        }
        if (state.searchQuery.isNotBlank()) {
            return ForegroundContextSnapshot("reminders", "/reminders", "reminders-search", summary = REMINDERS_SEARCH_LABEL)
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
        if (store.uiState.value.listDraft != null || target == null || !AlphaAgentOpenRouter.hostMatchesView(target.host, "reminders")) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return false
        }
        if (!store.sourceCurrent() || store.hasActiveDraft()) {
            verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return false
        }
        val segment = target.firstSegment()?.lowercase()
        when (segment) {
            "new", "create" -> {
                val title = target.queryOrPayload("title").orEmpty()
                val rawDate = target.queryOrPayload("dueDate", "due")
                val dueDate = ReminderTimeMath.parseCivilDate(rawDate)?.toString()
                val rawMinute = target.queryOrPayload("dueMinute")
                val rawTime = target.queryOrPayload("dueTime", "time")
                val dueMinute = if (rawMinute != null) {
                    rawMinute.trim().toIntOrNull()?.takeIf { it in 0..1439 }
                } else ReminderTimeMath.parseTimeInput(rawTime)
                if ((rawDate != null && dueDate == null) ||
                    ((rawMinute != null || rawTime != null) && dueMinute == null)
                ) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                    return false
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

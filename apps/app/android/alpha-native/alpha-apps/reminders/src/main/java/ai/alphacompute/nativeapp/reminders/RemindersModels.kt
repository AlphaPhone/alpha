package ai.alphacompute.nativeapp.reminders

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ReminderTab(val label: String) {
    TODAY("Today"),
    OVERDUE("Overdue"),
    UPCOMING("Upcoming"),
    COMPLETED("Completed"),
}

enum class ReminderSmartView(val label: String) {
    TODAY("Today"),
    SCHEDULED("Scheduled"),
    ALL("All"),
    OVERDUE("Overdue"),
    COMPLETED("Completed"),
}

sealed interface ReminderNavView {
    data object Overview : ReminderNavView
    data class Smart(val view: ReminderSmartView) : ReminderNavView
    data class CustomList(val listId: String) : ReminderNavView
}

enum class ReminderSortKey(val label: String, val defaultAscending: Boolean) {
    DUE("Due date", true),
    PRIORITY("Priority", false),
    TITLE("Title", true),
    CREATED("Created", false),
}

enum class ListDeleteMode {
    REASSIGN_TO_DEFAULT,
    CASCADE_ITEMS,
}

enum class ScheduledBucket(val label: String) {
    OVERDUE("Overdue"),
    TODAY("Today"),
    TOMORROW("Tomorrow"),
    UPCOMING("Upcoming"),
}

enum class ReminderPriority(val wire: String, val label: String) {
    NONE("none", "None"),
    LOW("low", "Low"),
    MEDIUM("medium", "Medium"),
    HIGH("high", "High"),
    ;

    companion object {
        fun fromWire(raw: String?): ReminderPriority =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: NONE
    }
}

enum class ReminderRecurrence(val wire: String, val label: String, val ogLabel: String) {
    NONE("none", "Does not repeat", "Never"),
    DAILY("daily", "Daily", "Daily"),
    WEEKDAYS("weekdays", "Weekdays", "Weekdays"),
    WEEKENDS("weekends", "Weekends", "Weekends"),
    WEEKLY("weekly", "Weekly", "Weekly"),
    BIWEEKLY("biweekly", "Every 2 weeks", "Biweekly"),
    MONTHLY("monthly", "Monthly", "Monthly"),
    QUARTERLY("quarterly", "Quarterly", "Every 3 months"),
    HALFYEARLY("halfyearly", "Every 6 months", "Every 6 months"),
    YEARLY("yearly", "Yearly", "Yearly"),
    ;

    companion object {
        fun fromWire(raw: String?): ReminderRecurrence =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: NONE
    }
}

data class ReminderSubtask(
    val id: String,
    val title: String,
    val done: Boolean = false,
)

data class ReminderList(
    val id: String,
    val name: String,
    val color: String = "accent",
    val icon: String = "list",
    val isDefault: Boolean = false,
    val order: Int = 0,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

data class ReminderCompletion(
    val revision: Int,
    val dueAtMs: Long,
    val completedAtMs: Long,
    val skippedDates: Int = 0,
)

data class ReminderItem(
    val id: String,
    val listId: String = DEFAULT_REMINDER_LIST_ID,
    val title: String,
    val notes: String = "",
    val dueDate: String? = null,
    val dueMinute: Int? = null,
    val alertMinutes: Int? = 0,
    val recurrence: ReminderRecurrence = ReminderRecurrence.NONE,
    val priority: ReminderPriority = ReminderPriority.NONE,
    val flagged: Boolean = false,
    val subtasks: List<ReminderSubtask> = emptyList(),
    val completed: Boolean = false,
    val completedAtMs: Long? = null,
    val snoozedUntilMs: Long? = null,
    val notifiedAtMs: Long? = null,
    val agentTaskId: String? = null,
    val revision: Int = 1,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val history: List<ReminderCompletion> = emptyList(),
)

data class RemindersSnapshot(
    val version: Int = 0,
    val updatedAtMs: Long = 0L,
    val lists: List<ReminderList> = emptyList(),
    val items: List<ReminderItem> = emptyList(),
    val deletedAgentTaskIds: List<String> = emptyList(),
)

data class ScheduledReminderTask(
    val taskId: String,
    val kind: String,
    val ownerVisible: Boolean,
    val title: String,
    val notes: String,
    val status: String,
    val triggerAtIso: String?,
    val alphaReminderId: String?,
    val listId: String?,
    val priority: ReminderPriority,
)

data class ReminderListDraft(
    val visit: Long,
    val editingListId: String?,
    val name: String,
    val color: String,
    val icon: String,
)

data class ReminderEditorDraft(
    val visit: Long,
    val editingItemId: String? = null,
    val title: String = "",
    val notes: String = "",
    val listId: String = DEFAULT_REMINDER_LIST_ID,
    val dueDate: String? = null,
    val dueMinute: Int? = null,
    val alertMinutes: Int? = 0,
    val recurrence: ReminderRecurrence = ReminderRecurrence.NONE,
    val priority: ReminderPriority = ReminderPriority.NONE,
    val flagged: Boolean = false,
    val subtasks: List<ReminderSubtask> = emptyList(),
    val originalRevision: Int? = null,
    val changed: Boolean = false,
    val error: String? = null,
) {
    internal fun edited(transform: (ReminderEditorDraft) -> ReminderEditorDraft): ReminderEditorDraft {
        val next = transform(this)
        return next.copy(changed = changed || this != next, error = null)
    }
}

enum class ReminderEditorPage(val title: String) {
    FORM(""),
    REPEAT("Repeat"),
    ALERT("Alert"),
    LIST("List"),
    PRIORITY("Priority");

    internal val layer get() = if (this == FORM) "reminders-editor" else "reminders-editor-${name.lowercase()}"
}

data class RemindersTabCounts(
    val today: Int = 0,
    val overdue: Int = 0,
    val upcoming: Int = 0,
    val completed: Int = 0,
)

data class RemindersSmartCounts(
    val today: Int = 0,
    val scheduled: Int = 0,
    val all: Int = 0,
    val overdue: Int = 0,
    val completed: Int = 0,
) {
    fun countFor(view: ReminderSmartView): Int = when (view) {
        ReminderSmartView.TODAY -> today
        ReminderSmartView.SCHEDULED -> scheduled
        ReminderSmartView.ALL -> all
        ReminderSmartView.OVERDUE -> overdue
        ReminderSmartView.COMPLETED -> completed
    }
}

data class ReminderItemsGroup(
    val key: String,
    val heading: String? = null,
    val items: List<ReminderItem>,
)

enum class QuickReminderDay(val label: String) {
    TODAY("Today"),
    TOMORROW("Tomorrow");

    fun toggled(current: QuickReminderDay?) = takeUnless { it == current }
}

data class RemindersUiState(
    val lists: List<ReminderList> = emptyList(),
    val items: List<ReminderItem> = emptyList(),
    val activeTab: ReminderTab = ReminderTab.TODAY,
    val selectedListId: String? = null,
    val navView: ReminderNavView = ReminderNavView.Overview,
    val sortKey: ReminderSortKey = ReminderSortKey.DUE,
    val sortAscending: Boolean = ReminderSortKey.DUE.defaultAscending,
    val showCompleted: Boolean = false,
    val priorityFilter: ReminderPriority = ReminderPriority.NONE,
    val searchQuery: String = "",
    val quickTitle: String = "",
    val quickPreset: QuickReminderDay? = null,
    val listDraft: ReminderListDraft? = null,
    val editorDraft: ReminderEditorDraft? = null,
    val editorPage: ReminderEditorPage = ReminderEditorPage.FORM,
    val sortMenuOpen: Boolean = false,
    val isSyncing: Boolean = false,
    val agentLive: Boolean = false,
    val lastSyncedAtMs: Long? = null,
    val statusNotice: String? = null,
    val recentlyDeleted: ReminderItem? = null,
    val completionOffer: CompletionOffer? = null,
    val completionProblem: String? = null,
    val tabCounts: RemindersTabCounts = RemindersTabCounts(),
    val smartCounts: RemindersSmartCounts = RemindersSmartCounts(),
)

internal fun RemindersUiState.displayGroups(nowMs: Long, zone: ZoneId): List<ReminderItemsGroup> {
    if (searchQuery.isNotBlank()) {
        val matches = RemindersOrganizer.searchItems(items, searchQuery, sortKey, sortAscending, zone)
        return listOf(ReminderItemsGroup("search", null, matches))
    }
    if (navView == ReminderNavView.Overview) return emptyList()
    val selected = RemindersOrganizer.selectViewItems(
        items, navView, showCompleted, priorityFilter, sortKey, nowMs, sortAscending, zone,
    )
    return RemindersOrganizer.groupItemsForView(selected, navView, lists, nowMs, zone)
}

const val DEFAULT_REMINDER_LIST_ID = "default"
internal const val DEFAULT_REMINDER_LIST_NAME = "Reminders"

object ReminderTimeMath {
    private val supportedYears = 1970..9999
    private val lastSnoozeMs = Instant.parse("9999-12-31T23:59:59.999Z").toEpochMilli()

    internal fun isValidSnooze(ms: Long): Boolean = ms in 1L..lastSnoozeMs

    private val displayDateFormat = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

    fun todayCivilDate(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toString()

    fun addDays(civilDate: String, days: Long): String {
        val parsed = parseCivilDate(civilDate) ?: return civilDate
        return runCatching { parsed.plusDays(days) }.getOrNull()
            ?.takeIf { it.year in supportedYears }?.toString() ?: civilDate
    }

    fun parseCivilDate(raw: String?): LocalDate? {
        val date = raw?.trim()?.takeIf { it.length == 10 } ?: return null
        return runCatching { LocalDate.parse(date) }.getOrNull()?.takeIf { it.year in supportedYears }
    }

    fun parseIsoToLocalDateAndMinute(iso: String?, zone: ZoneId = ZoneId.systemDefault()): Pair<String, Int>? {
        if (iso.isNullOrBlank()) return null
        val zoned = runCatching { Instant.parse(iso.trim()).atZone(zone) }.getOrNull()
            ?.takeIf { it.year in supportedYears } ?: return null
        val minuteOfDay = zoned.hour * 60 + zoned.minute
        return zoned.toLocalDate().toString() to minuteOfDay
    }

    fun dueEpochMs(item: ReminderItem, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val snoozed = item.snoozedUntilMs
        if (snoozed != null) return snoozed.takeIf(::isValidSnooze)
        val date = parseCivilDate(item.dueDate) ?: return null
        val minuteOfDay = (item.dueMinute ?: (9 * 60)).takeIf { it in 0..1439 } ?: return null
        val zdt = ZonedDateTime.of(
            date.year,
            date.monthValue,
            date.dayOfMonth,
            minuteOfDay / 60,
            minuteOfDay % 60,
            0,
            0,
            zone,
        )
        return zdt.toInstant().toEpochMilli()
    }

    fun alertTriggerMs(item: ReminderItem, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (item.completed) return null
        val snoozed = item.snoozedUntilMs
        if (snoozed != null) return snoozed.takeIf(::isValidSnooze)
        if (item.alertMinutes == null) return null
        val due = dueEpochMs(item, zone) ?: return null
        return due - item.alertMinutes.coerceIn(0, 1440) * 60_000L
    }

    fun isOverdue(item: ReminderItem, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (item.completed) return false
        val snoozed = item.snoozedUntilMs
        if (snoozed != null) return isValidSnooze(snoozed) && snoozed < nowMs
        val dueDate = parseCivilDate(item.dueDate)?.toString() ?: return false
        val today = todayCivilDate(nowMs, zone)
        if (dueDate < today) return true
        if (dueDate > today) return false
        if (item.dueMinute == null) return false
        val dueMs = dueEpochMs(item, zone) ?: return false
        return dueMs < nowMs
    }

    fun isDueToday(item: ReminderItem, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (item.completed) return false
        val today = todayCivilDate(nowMs, zone)
        val snoozed = item.snoozedUntilMs
        if (snoozed != null) {
            val snoozedDay = todayCivilDate(snoozed, zone)
            return snoozedDay == today && snoozed >= nowMs
        }
        val dueDate = item.dueDate ?: return false
        return dueDate == today && !isOverdue(item, nowMs, zone)
    }

    fun isUpcoming(item: ReminderItem, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (item.completed) return false
        if (isOverdue(item, nowMs, zone) || isDueToday(item, nowMs, zone)) return false
        return true
    }

    // spec/app/reminders/index.md, "Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day"
    fun nextFutureDate(item: ReminderItem, now: Long, zone: ZoneId): String? =
        nextOccurrence(item, now, zone)?.first

    internal fun nextOccurrence(item: ReminderItem, now: Long, zone: ZoneId): Pair<String, Int>? {
        val due = parseCivilDate(item.dueDate) ?: return null
        val minute = (item.dueMinute ?: 540).takeIf { it in 0..1439 } ?: return null
        val cutoff = Instant.ofEpochMilli(now).plusSeconds((item.alertMinutes ?: 0).coerceIn(0, 1440) * 60L)
        val today = cutoff.atZone(zone).toLocalDate()
        if (today.year > supportedYears.last) return null
        val step = when (item.recurrence) {
            ReminderRecurrence.DAILY, ReminderRecurrence.WEEKDAYS, ReminderRecurrence.WEEKENDS -> 1L
            ReminderRecurrence.WEEKLY -> 7L
            ReminderRecurrence.BIWEEKLY -> 14L
            else -> null
        }
        val elapsed = (today.toEpochDay() - due.toEpochDay() - 1).coerceAtLeast(0)
        val jumps = if (step == null) 0L else elapsed / step
        var cursor = due.plusDays(jumps * (step ?: 0L))
        var skipped = when (item.recurrence) {
            ReminderRecurrence.WEEKDAYS, ReminderRecurrence.WEEKENDS -> {
                val weekdays = item.recurrence == ReminderRecurrence.WEEKDAYS
                val full = (jumps / 7).toInt() * if (weekdays) 5 else 2
                full + (1L..(jumps % 7)).count { (due.plusDays(it).dayOfWeek.value <= 5) == weekdays }
            }
            else -> jumps.toInt()
        }
        while (true) {
            cursor = advance(cursor, item.recurrence) ?: return null
            if (cursor > today || (cursor == today &&
                    cursor.atTime(minute / 60, minute % 60).atZone(zone).toInstant() > cutoff)
            ) return cursor.toString() to skipped
            skipped++
        }
    }

    fun advanceRecurrenceDate(dueDate: String, recurrence: ReminderRecurrence): String? =
        parseCivilDate(dueDate)?.let { advance(it, recurrence) }?.toString()

    private fun advance(parsed: LocalDate, recurrence: ReminderRecurrence): LocalDate? {
        val next = when (recurrence) {
            ReminderRecurrence.NONE -> return null
            ReminderRecurrence.DAILY -> parsed.plusDays(1)
            ReminderRecurrence.WEEKDAYS -> {
                var candidate = parsed.plusDays(1)
                while (candidate.dayOfWeek.value >= 6) {
                    candidate = candidate.plusDays(1)
                }
                candidate
            }
            ReminderRecurrence.WEEKENDS -> {
                var candidate = parsed.plusDays(1)
                while (candidate.dayOfWeek.value < 6) {
                    candidate = candidate.plusDays(1)
                }
                candidate
            }
            ReminderRecurrence.WEEKLY -> parsed.plusWeeks(1)
            ReminderRecurrence.BIWEEKLY -> parsed.plusWeeks(2)
            ReminderRecurrence.MONTHLY -> parsed.plusMonths(1)
            ReminderRecurrence.QUARTERLY -> parsed.plusMonths(3)
            ReminderRecurrence.HALFYEARLY -> parsed.plusMonths(6)
            ReminderRecurrence.YEARLY -> parsed.plusYears(1)
        }
        return next.takeIf { it.year in supportedYears }
    }

    fun formatMinute(minuteOfDay: Int): String {
        val clamped = minuteOfDay.coerceIn(0, 1439)
        val hour24 = clamped / 60
        val minute = clamped % 60
        val suffix = if (hour24 >= 12) "PM" else "AM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return "%d:%02d %s".format(Locale.US, hour12, minute, suffix)
    }

    fun formatDueBadge(item: ReminderItem, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        val snoozed = item.snoozedUntilMs
        if (snoozed != null && !item.completed) {
            val zdt = Instant.ofEpochMilli(snoozed).atZone(zone)
            val minute = zdt.hour * 60 + zdt.minute
            val today = todayCivilDate(nowMs, zone)
            val dayLabel = when (zdt.toLocalDate().toString()) {
                today -> "Today"
                addDays(today, 1) -> "Tomorrow"
                else -> zdt.toLocalDate().format(displayDateFormat)
            }
            return "Snoozed $dayLabel ${formatMinute(minute)}"
        }
        val dateStr = item.dueDate ?: return null
        val today = todayCivilDate(nowMs, zone)
        val dayLabel = when (dateStr) {
            today -> "Today"
            addDays(today, 1) -> "Tomorrow"
            addDays(today, -1) -> "Yesterday"
            else -> parseCivilDate(dateStr)?.format(displayDateFormat) ?: dateStr
        }
        return if (item.dueMinute != null) {
            "$dayLabel, ${formatMinute(item.dueMinute)}"
        } else {
            dayLabel
        }
    }

    fun parseTimeInput(raw: String?): Int? {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val match = Regex("""^(\d{1,2})(?::(\d{2}))?\s*(am|pm)?$""", RegexOption.IGNORE_CASE).matchEntire(cleaned)
            ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        val meridiem = match.groupValues[3].lowercase(Locale.ROOT)
        if (meridiem.isNotEmpty() && hour !in 1..12) return null
        if (meridiem == "pm" && hour in 1..11) hour += 12
        if (meridiem == "am" && hour == 12) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }
}

object RemindersOrganizer {
    fun computeTabCounts(
        items: List<ReminderItem>,
        selectedListId: String?,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): RemindersTabCounts {
        val scoped = if (selectedListId.isNullOrBlank()) items else items.filter { it.listId == selectedListId }
        var today = 0
        var overdue = 0
        var upcoming = 0
        var completed = 0
        for (item in scoped) {
            when {
                item.completed -> completed += 1
                ReminderTimeMath.isOverdue(item, nowMs, zone) -> overdue += 1
                ReminderTimeMath.isDueToday(item, nowMs, zone) -> today += 1
                else -> upcoming += 1
            }
        }
        return RemindersTabCounts(
            today = today,
            overdue = overdue,
            upcoming = upcoming,
            completed = completed,
        )
    }

    fun filterForTab(
        items: List<ReminderItem>,
        tab: ReminderTab,
        selectedListId: String?,
        query: String,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ReminderItem> {
        val normalizedQuery = query.trim().lowercase(Locale.ROOT)
        val filtered = items.filter { item ->
            if (!selectedListId.isNullOrBlank() && item.listId != selectedListId) return@filter false
            if (normalizedQuery.isNotEmpty()) {
                val hay = buildString {
                    append(item.title).append(' ')
                    append(item.notes).append(' ')
                    item.subtasks.forEach { append(it.title).append(' ') }
                }.lowercase(Locale.ROOT)
                if (!hay.contains(normalizedQuery)) return@filter false
            }
            when (tab) {
                ReminderTab.COMPLETED -> item.completed
                ReminderTab.OVERDUE -> !item.completed && ReminderTimeMath.isOverdue(item, nowMs, zone)
                ReminderTab.TODAY -> !item.completed && (
                    ReminderTimeMath.isDueToday(item, nowMs, zone) ||
                        (item.dueDate == null && item.flagged)
                    )
                ReminderTab.UPCOMING -> !item.completed && ReminderTimeMath.isUpcoming(item, nowMs, zone)
            }
        }
        return when (tab) {
            ReminderTab.COMPLETED -> filtered.sortedByDescending { it.completedAtMs ?: it.updatedAtMs }
            else -> filtered.sortedWith(
                compareByDescending<ReminderItem> { it.flagged }
                    .thenBy { ReminderTimeMath.dueEpochMs(it, zone) ?: Long.MAX_VALUE }
                    .thenByDescending { priorityRank(it.priority) }
                    .thenByDescending { it.updatedAtMs },
            )
        }
    }

    fun computeSmartCounts(
        items: List<ReminderItem>,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): RemindersSmartCounts {
        val today = ReminderTimeMath.todayCivilDate(nowMs, zone)
        var todayCount = 0
        var scheduledCount = 0
        var allCount = 0
        var overdueCount = 0
        var completedCount = 0
        for (item in items) {
            if (item.completed) {
                completedCount += 1
            } else {
                allCount += 1
                val due = item.dueDate
                if (due != null) {
                    scheduledCount += 1
                    if (due <= today) {
                        todayCount += 1
                    }
                    if (isOgOverdue(item, nowMs, zone)) {
                        overdueCount += 1
                    }
                }
            }
        }
        return RemindersSmartCounts(
            today = todayCount,
            scheduled = scheduledCount,
            all = allCount,
            overdue = overdueCount,
            completed = completedCount,
        )
    }

    fun isOgOverdue(
        item: ReminderItem,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (item.completed) return false
        val snoozed = item.snoozedUntilMs
        if (snoozed != null && snoozed > nowMs) return false
        val dueDate = item.dueDate ?: return false
        val today = ReminderTimeMath.todayCivilDate(nowMs, zone)
        if (dueDate < today) return true
        if (dueDate > today) return false
        if (item.dueMinute == null) return false
        val dueMs = ReminderTimeMath.dueEpochMs(item, zone) ?: return false
        return dueMs <= nowMs
    }

    fun inSmartView(
        item: ReminderItem,
        view: ReminderSmartView,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean = when (view) {
        ReminderSmartView.OVERDUE -> isOgOverdue(item, nowMs, zone)
        ReminderSmartView.TODAY -> !item.completed && item.dueDate != null && item.dueDate <= ReminderTimeMath.todayCivilDate(nowMs, zone)
        ReminderSmartView.SCHEDULED -> !item.completed && item.dueDate != null
        ReminderSmartView.ALL -> !item.completed
        ReminderSmartView.COMPLETED -> item.completed
    }

    fun listActiveCount(items: List<ReminderItem>, listId: String): Int =
        items.count { !it.completed && it.listId == listId }

    fun searchItems(
        items: List<ReminderItem>,
        query: String,
        sortKey: ReminderSortKey,
        sortAscending: Boolean = sortKey.defaultAscending,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ReminderItem> {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return emptyList()
        val matches = items.filter { item ->
            item.title.lowercase(Locale.ROOT).contains(needle) ||
                item.notes.lowercase(Locale.ROOT).contains(needle) ||
                item.subtasks.any { it.title.lowercase(Locale.ROOT).contains(needle) }
        }
        return sortItems(matches, sortKey, sortAscending, zone)
    }

    fun selectViewItems(
        items: List<ReminderItem>,
        navView: ReminderNavView,
        showCompleted: Boolean,
        priorityFilter: ReminderPriority,
        sortKey: ReminderSortKey,
        nowMs: Long,
        sortAscending: Boolean = sortKey.defaultAscending,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ReminderItem> {
        val matching = items.filter { item ->
            val inView = when (navView) {
                ReminderNavView.Overview -> false
                is ReminderNavView.Smart -> {
                    val shownCompleted = navView.view == ReminderSmartView.ALL && item.completed && showCompleted
                    shownCompleted || inSmartView(item, navView.view, nowMs, zone)
                }
                is ReminderNavView.CustomList -> {
                    item.listId == navView.listId && (!item.completed || showCompleted)
                }
            }
            if (!inView) return@filter false
            if (priorityFilter != ReminderPriority.NONE && item.priority != priorityFilter) return@filter false
            true
        }
        return sortItems(matching, sortKey, sortAscending, zone)
    }

    fun sortItems(
        items: List<ReminderItem>,
        sortKey: ReminderSortKey,
        sortAscending: Boolean = sortKey.defaultAscending,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ReminderItem> = items.sortedWith(
        compareBy<ReminderItem> { it.completed }.thenComparator { a, b ->
            val raw = when (sortKey) {
                ReminderSortKey.DUE -> {
                    val aDue = ReminderTimeMath.dueEpochMs(a, zone)
                    val bDue = ReminderTimeMath.dueEpochMs(b, zone)
                    when {
                        aDue == null && bDue == null -> 0
                        aDue == null -> return@thenComparator 1
                        bDue == null -> return@thenComparator -1
                        else -> aDue.compareTo(bDue)
                    }
                }
                ReminderSortKey.PRIORITY -> priorityRank(a.priority).compareTo(priorityRank(b.priority))
                ReminderSortKey.TITLE -> a.title.compareTo(b.title, ignoreCase = true)
                ReminderSortKey.CREATED -> a.createdAtMs.compareTo(b.createdAtMs)
            }
            val directed = if (sortAscending) raw else -raw
            if (directed != 0) directed
            else a.title.compareTo(b.title, ignoreCase = true)
        },
    )

    fun groupItemsForView(
        items: List<ReminderItem>,
        navView: ReminderNavView,
        lists: List<ReminderList>,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ReminderItemsGroup> {
        if (items.isEmpty()) return emptyList()
        return when (navView) {
            is ReminderNavView.Smart -> when (navView.view) {
                ReminderSmartView.SCHEDULED -> {
                    val today = ReminderTimeMath.todayCivilDate(nowMs, zone)
                    val tomorrow = ReminderTimeMath.addDays(today, 1)
                    val buckets = LinkedHashMap<ScheduledBucket, MutableList<ReminderItem>>()
                    ScheduledBucket.entries.forEach { buckets[it] = mutableListOf() }
                    for (item in items) {
                        val bucket = when {
                            isOgOverdue(item, nowMs, zone) -> ScheduledBucket.OVERDUE
                            (item.dueDate ?: today) <= today -> ScheduledBucket.TODAY
                            item.dueDate == tomorrow -> ScheduledBucket.TOMORROW
                            else -> ScheduledBucket.UPCOMING
                        }
                        buckets[bucket]?.add(item)
                    }
                    buckets.entries
                        .filter { it.value.isNotEmpty() }
                        .map { (bucket, entries) ->
                            ReminderItemsGroup(key = bucket.name, heading = bucket.label, items = entries)
                        }
                }
                ReminderSmartView.ALL -> {
                    lists.mapNotNull { list ->
                        val matching = items.filter { it.listId == list.id }
                        if (matching.isEmpty()) null
                        else ReminderItemsGroup(key = list.id, heading = list.name, items = matching)
                    }
                }
                else -> listOf(ReminderItemsGroup(key = "list", heading = null, items = items))
            }
            else -> listOf(ReminderItemsGroup(key = "list", heading = null, items = items))
        }
    }

    private fun priorityRank(priority: ReminderPriority): Int = when (priority) {
        ReminderPriority.HIGH -> 3
        ReminderPriority.MEDIUM -> 2
        ReminderPriority.LOW -> 1
        ReminderPriority.NONE -> 0
    }
}

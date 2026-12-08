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

enum class ReminderRecurrence(val wire: String, val label: String) {
    NONE("none", "Does not repeat"),
    DAILY("daily", "Daily"),
    WEEKDAYS("weekdays", "Weekdays"),
    WEEKENDS("weekends", "Weekends"),
    WEEKLY("weekly", "Weekly"),
    BIWEEKLY("biweekly", "Every 2 weeks"),
    MONTHLY("monthly", "Monthly"),
    QUARTERLY("quarterly", "Quarterly"),
    HALFYEARLY("halfyearly", "Every 6 months"),
    YEARLY("yearly", "Yearly"),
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

data class ReminderEditorDraft(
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
)

data class RemindersTabCounts(
    val today: Int = 0,
    val overdue: Int = 0,
    val upcoming: Int = 0,
    val completed: Int = 0,
)

data class RemindersUiState(
    val lists: List<ReminderList> = emptyList(),
    val items: List<ReminderItem> = emptyList(),
    val activeTab: ReminderTab = ReminderTab.TODAY,
    val selectedListId: String? = null,
    val searchQuery: String = "",
    val quickTitle: String = "",
    val editorDraft: ReminderEditorDraft? = null,
    val isSyncing: Boolean = false,
    val agentLive: Boolean = false,
    val lastSyncedAtMs: Long? = null,
    val statusNotice: String? = null,
    val recentlyDeleted: ReminderItem? = null,
    val tabCounts: RemindersTabCounts = RemindersTabCounts(),
)

const val DEFAULT_REMINDER_LIST_ID = "default"

object ReminderTimeMath {
    private val displayDateFormat = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

    fun todayCivilDate(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toString()

    fun addDays(civilDate: String, days: Long): String {
        val parsed = parseCivilDate(civilDate) ?: return civilDate
        return parsed.plusDays(days).toString()
    }

    fun parseCivilDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        return runCatching { LocalDate.parse(raw.trim()) }.getOrNull()
    }

    fun parseIsoToLocalDateAndMinute(iso: String?, zone: ZoneId = ZoneId.systemDefault()): Pair<String, Int>? {
        if (iso.isNullOrBlank()) return null
        val instant = runCatching { Instant.parse(iso.trim()) }.getOrNull() ?: return null
        val zoned = instant.atZone(zone)
        val minuteOfDay = zoned.hour * 60 + zoned.minute
        return zoned.toLocalDate().toString() to minuteOfDay
    }

    fun dueEpochMs(item: ReminderItem, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val snoozed = item.snoozedUntilMs
        if (snoozed != null && snoozed > 0L) return snoozed
        val date = parseCivilDate(item.dueDate) ?: return null
        val minuteOfDay = (item.dueMinute ?: (9 * 60)).coerceIn(0, 1439)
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
        if (snoozed != null && snoozed > 0L) return snoozed
        if (item.alertMinutes == null) return null
        val due = dueEpochMs(item, zone) ?: return null
        return due - item.alertMinutes.coerceIn(0, 1440) * 60_000L
    }

    fun isOverdue(item: ReminderItem, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (item.completed) return false
        val snoozed = item.snoozedUntilMs
        if (snoozed != null) return snoozed < nowMs
        val dueDate = item.dueDate ?: return false
        val today = todayCivilDate(nowMs, zone)
        if (dueDate < today) return true
        if (dueDate > today) return false
        val minute = item.dueMinute ?: return false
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

    fun advanceRecurrenceDate(dueDate: String, recurrence: ReminderRecurrence): String? {
        val parsed = parseCivilDate(dueDate) ?: return null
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
        return next.toString()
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

    private fun priorityRank(priority: ReminderPriority): Int = when (priority) {
        ReminderPriority.HIGH -> 3
        ReminderPriority.MEDIUM -> 2
        ReminderPriority.LOW -> 1
        ReminderPriority.NONE -> 0
    }
}

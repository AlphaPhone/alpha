package ai.alphacompute.nativeapp.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

// spec/app/calendar/index.md, "Calendar shows the reminders it is told of for the day it shows, among that day's events"
internal object CalendarReminderDays {
    private val idPattern = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    private val repeats = setOf(
        "none", "daily", "weekdays", "weekends", "weekly", "biweekly", "monthly", "quarterly", "halfyearly", "yearly",
    )
    private val timestamps = 0L..253402300799999L
    private val revisions = 1L..9007199254740991L

    fun path(from: LocalDate, until: LocalDate): String? {
        if (from.year < 1970 || until.year > 9999 || until.toEpochDay() - from.toEpochDay() !in 1L..92L) return null
        return CalendarRemoteRoutes.REMINDER_DAYS + "?from=$from&until=$until"
    }

    private fun JSONObject.number(key: String, range: LongRange): Long {
        val value = get(key)
        require(value is Long || value is Int)
        return (value as Number).toLong().also { require(it in range) }
    }

    private fun JSONObject.optional(key: String, range: LongRange): Long? =
        if (get(key) === JSONObject.NULL) null else number(key, range)

    private fun JSONObject.text(key: String) = get(key) as? String ?: throw JSONException(key)

    // spec/app/calendar/reminderReopen.md, "Confirm submits only the same reviewed reminder once"
    fun reopenRequest(review: CalendarReopen, nowMs: Long): JSONObject? {
        val item = review.item
        if (!review.sending || !item.canReopen || !idPattern.matches(item.id) ||
            item.revision !in 1L until revisions.last || item.minute !in 0..1439 || item.dueDate.year !in 1970..9999 ||
            review.dueAtMs !in 1L..timestamps.last || review.dueAtMs <= nowMs || review.dueAtMs % 60_000L != 0L
        ) return null
        val due = Instant.ofEpochMilli(review.dueAtMs).atZone(review.zone)
        if (due.year !in 1970..9999 || due.second != 0) return null
        return JSONObject()
            .put("id", item.id)
            .put("expectedRevision", item.revision)
            .put("dueDate", due.toLocalDate().toString())
            .put("dueMinute", due.hour * 60 + due.minute)
            .put("dueAtMs", review.dueAtMs)
    }

    // spec/app/calendar/reminderReopen.md, "A cancelled review has no effect, and only the current answer can retire a sent review"
    fun reopened(raw: String, request: JSONObject): Boolean = try {
        require(raw.length <= 1024 && raw.toByteArray().size <= 1024 && '\u0000' !in raw)
        require(raw.count { it == ',' } == 5)
        val tokens = JSONTokener(raw)
        val receipt = tokens.nextValue()
        require(receipt is JSONObject && tokens.nextClean().code == 0 && receipt.length() == 6)
        val revision = receipt.number("revision", revisions)
        revision - request.getLong("expectedRevision") in 1L..2L &&
            receipt.text("id") == request.getString("id") &&
            receipt.text("dueDate") == request.getString("dueDate") &&
            receipt.number("dueMinute", 0L..1439L) == request.getLong("dueMinute") &&
            receipt.get("completed") == false && receipt.get("alertMinutes") === JSONObject.NULL
    } catch (_: JSONException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    fun read(raw: String, from: LocalDate, until: LocalDate): List<CalendarReminder>? = try {
        require(path(from, until) != null && raw.length <= 196608 && raw.toByteArray().size <= 196608)
        val page = JSONObject(raw)
        require(page.length() == 4 && page.number("version", 1L..1L) == 1L)
        require(page.text("from") == from.toString() && page.text("until") == until.toString())
        val rows = page.getJSONArray("items")
        require(rows.length() <= 256)
        val ids = mutableSetOf<String>()
        List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            require(row.length() == 10)
            val id = row.text("id")
            val title = row.text("title")
            val day = LocalDate.parse(row.text("dueDate"))
            val recurrence = row.text("recurrence")
            val history = row.getJSONArray("history")
            require(idPattern.matches(id) && ids.add(id))
            require(title.length in 1..240 && title.isNotBlank() && title == title.trim() && '\u0000' !in title)
            require(day >= from && day < until && day.toString() == row.text("dueDate"))
            require(recurrence in repeats && history.length() <= 32)
            CalendarReminder(
                id = id,
                title = title,
                dueDate = day,
                dueMinute = row.optional("dueMinute", 0L..1439L)?.toInt(),
                completedAtMs = row.optional("completedAtMs", timestamps),
                alertMinutes = row.optional("alertMinutes", 0L..1440L)?.toInt(),
                recurrence = recurrence,
                history = List(history.length()) { i ->
                    val run = history.getJSONObject(i)
                    require(run.length() == 3)
                    CalendarReminderCompletion(
                        run.number("dueAtMs", timestamps),
                        run.number("completedAtMs", timestamps),
                        run.number("skippedDates", 0L..39999L).toInt(),
                    )
                },
                revision = row.number("revision", revisions),
                snoozedUntilMs = row.optional("snoozedUntilMs", timestamps),
            )
        }
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: DateTimeParseException) {
        null
    }
}

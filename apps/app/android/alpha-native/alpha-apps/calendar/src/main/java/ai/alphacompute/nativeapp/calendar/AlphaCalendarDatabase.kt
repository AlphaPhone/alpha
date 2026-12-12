package ai.alphacompute.nativeapp.calendar

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

interface LocalCalendarEventStore {
    fun readEvents(windowStartMs: Long, windowEndMs: Long): List<CalendarEvent>
    fun readEventById(eventId: String): CalendarEvent? = null
    fun upsertEvent(event: CalendarEvent): CalendarEvent
    fun deleteEvent(eventId: String): Boolean
}

class InMemoryLocalCalendarEventStore : LocalCalendarEventStore {
    private val events = LinkedHashMap<String, CalendarEvent>()

    override fun readEvents(windowStartMs: Long, windowEndMs: Long): List<CalendarEvent> {
        return events.values
            .filter { ev ->
                val effectiveEnd = maxOf(ev.endEpochMs, ev.startEpochMs + 1L)
                ev.startEpochMs < windowEndMs && effectiveEnd > windowStartMs
            }
            .sortedBy { it.startEpochMs }
    }

    override fun readEventById(eventId: String): CalendarEvent? {
        val cleaned = eventId.trim()
        if (cleaned.isEmpty()) return null
        return events[cleaned] ?: events.values.firstOrNull { it.id == cleaned || it.eventId == cleaned }
    }

    override fun upsertEvent(event: CalendarEvent): CalendarEvent {
        events[event.id] = event
        return event
    }

    override fun deleteEvent(eventId: String): Boolean {
        val keys = events.values
            .filter { it.id == eventId || it.eventId == eventId }
            .map { it.id }
        if (keys.isEmpty()) return false
        keys.forEach { events.remove(it) }
        return true
    }
}

class AndroidLocalCalendarEventStore(
    context: Context,
) : SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION), LocalCalendarEventStore {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LOCAL_EVENTS (
                id TEXT PRIMARY KEY NOT NULL,
                event_id TEXT NOT NULL,
                calendar_id TEXT NOT NULL,
                calendar_name TEXT NOT NULL,
                title TEXT NOT NULL,
                description TEXT NOT NULL,
                location TEXT NOT NULL,
                start_epoch_ms INTEGER NOT NULL,
                end_epoch_ms INTEGER NOT NULL,
                is_all_day INTEGER NOT NULL,
                recurrence_rule TEXT,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_local_events_window ON $TABLE_LOCAL_EVENTS (start_epoch_ms, end_epoch_ms)",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    override fun readEvents(windowStartMs: Long, windowEndMs: Long): List<CalendarEvent> {
        val result = mutableListOf<CalendarEvent>()
        runCatching {
            readableDatabase.query(
                TABLE_LOCAL_EVENTS,
                COLUMNS,
                "start_epoch_ms < ? AND end_epoch_ms > ?",
                arrayOf(windowEndMs.toString(), windowStartMs.toString()),
                null,
                null,
                "start_epoch_ms ASC",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val startMs = cursor.getLong(7)
                    val rawEndMs = cursor.getLong(8)
                    val allDay = cursor.getInt(9) == 1
                    val safeEnd = if (rawEndMs > startMs) {
                        rawEndMs
                    } else if (allDay) {
                        startMs + 86_400_000L
                    } else {
                        startMs + 3_600_000L
                    }
                    result += CalendarEvent(
                        id = cursor.getString(0),
                        eventId = cursor.getString(1),
                        calendarId = cursor.getString(2),
                        calendarName = cursor.getString(3).ifBlank { "Device Calendar" },
                        source = CalendarSource.DEVICE,
                        title = cursor.getString(4).ifBlank { "(No title)" },
                        description = cursor.getString(5),
                        location = cursor.getString(6),
                        startEpochMs = startMs,
                        endEpochMs = safeEnd,
                        isAllDay = allDay,
                        recurrenceRule = cursor.getString(10)?.takeIf { it.isNotBlank() },
                        editable = true,
                    )
                }
            }
        }
        return result
    }

    override fun readEventById(eventId: String): CalendarEvent? {
        val cleaned = eventId.trim()
        if (cleaned.isEmpty()) return null
        var matched: CalendarEvent? = null
        runCatching {
            readableDatabase.query(
                TABLE_LOCAL_EVENTS,
                COLUMNS,
                "id = ? OR event_id = ?",
                arrayOf(cleaned, cleaned),
                null,
                null,
                null,
                "1",
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    val startMs = cursor.getLong(7)
                    val rawEndMs = cursor.getLong(8)
                    val allDay = cursor.getInt(9) == 1
                    val safeEnd = if (rawEndMs > startMs) {
                        rawEndMs
                    } else if (allDay) {
                        startMs + 86_400_000L
                    } else {
                        startMs + 3_600_000L
                    }
                    matched = CalendarEvent(
                        id = cursor.getString(0),
                        eventId = cursor.getString(1),
                        calendarId = cursor.getString(2),
                        calendarName = cursor.getString(3).ifBlank { "Device Calendar" },
                        source = CalendarSource.DEVICE,
                        title = cursor.getString(4).ifBlank { "(No title)" },
                        description = cursor.getString(5),
                        location = cursor.getString(6),
                        startEpochMs = startMs,
                        endEpochMs = safeEnd,
                        isAllDay = allDay,
                        recurrenceRule = cursor.getString(10)?.takeIf { it.isNotBlank() },
                        editable = true,
                    )
                }
            }
        }
        return matched
    }

    override fun upsertEvent(event: CalendarEvent): CalendarEvent {
        val values = ContentValues().apply {
            put("id", event.id)
            put("event_id", event.eventId)
            put("calendar_id", event.calendarId)
            put("calendar_name", event.calendarName)
            put("title", event.title)
            put("description", event.description)
            put("location", event.location)
            put("start_epoch_ms", event.startEpochMs)
            put("end_epoch_ms", event.endEpochMs)
            put("is_all_day", if (event.isAllDay) 1 else 0)
            put("recurrence_rule", event.recurrenceRule)
            put("updated_at_ms", System.currentTimeMillis())
        }
        runCatching {
            writableDatabase.insertWithOnConflict(
                TABLE_LOCAL_EVENTS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        return event
    }

    override fun deleteEvent(eventId: String): Boolean {
        return runCatching {
            writableDatabase.delete(
                TABLE_LOCAL_EVENTS,
                "id = ? OR event_id = ?",
                arrayOf(eventId, eventId),
            ) > 0
        }.getOrDefault(false)
    }

    companion object {
        private const val DATABASE_NAME = "alpha_calendar.db"
        private const val DATABASE_VERSION = 1
        private const val TABLE_LOCAL_EVENTS = "local_events"
        private val COLUMNS = arrayOf(
            "id",
            "event_id",
            "calendar_id",
            "calendar_name",
            "title",
            "description",
            "location",
            "start_epoch_ms",
            "end_epoch_ms",
            "is_all_day",
            "recurrence_rule",
        )
    }
}

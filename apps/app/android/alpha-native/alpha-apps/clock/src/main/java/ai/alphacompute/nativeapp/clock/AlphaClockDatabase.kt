package ai.alphacompute.nativeapp.clock

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import java.io.File

object ClockDbSchema {
    const val DB_NAME = "alpha_clock.db"
    const val DB_VERSION = 3

    const val TABLE_ALARMS = "alarms"
    const val TABLE_TIMERS = "timers"
    const val TABLE_WORLD_CITIES = "world_cities"
    const val TABLE_SYNC_META = "clock_sync_meta"

    const val COL_META_KEY = "key"
    const val COL_META_VALUE = "value"

    const val COL_ID = "id"
    const val COL_HOUR = "hour"
    const val COL_MINUTE = "minute"
    const val COL_DAYS_MASK = "days_mask"
    const val COL_LABEL = "label"
    const val COL_RINGTONE_URI = "ringtone_uri"
    const val COL_RINGTONE_TITLE = "ringtone_title"
    const val COL_VIBRATE = "vibrate"
    const val COL_ENABLED = "enabled"
    const val COL_SNOOZE_MINUTES = "snooze_minutes"
    const val COL_NEXT_TRIGGER_MS = "next_trigger_ms"
    const val COL_IS_RINGING = "is_ringing"
    const val COL_MISSED = "missed"
    const val COL_CREATED_AT_MS = "created_at_ms"

    const val COL_DURATION_MS = "duration_ms"
    const val COL_REMAINING_MS = "remaining_ms"
    const val COL_END_EPOCH_MS = "end_epoch_ms"
    const val COL_STATUS = "status"

    const val COL_CITY = "city"
    const val COL_REGION = "region"
    const val COL_TIME_ZONE_ID = "time_zone_id"
    const val COL_SORT_ORDER = "sort_order"

    val CREATE_ALARMS_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_ALARMS (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_HOUR INTEGER NOT NULL,
            $COL_MINUTE INTEGER NOT NULL,
            $COL_DAYS_MASK INTEGER NOT NULL DEFAULT 0,
            $COL_LABEL TEXT NOT NULL DEFAULT '',
            $COL_RINGTONE_URI TEXT,
            $COL_RINGTONE_TITLE TEXT NOT NULL DEFAULT 'Default alarm',
            $COL_VIBRATE INTEGER NOT NULL DEFAULT 1,
            $COL_ENABLED INTEGER NOT NULL DEFAULT 1,
            $COL_SNOOZE_MINUTES INTEGER NOT NULL DEFAULT 10,
            $COL_NEXT_TRIGGER_MS INTEGER NOT NULL DEFAULT 0,
            $COL_IS_RINGING INTEGER NOT NULL DEFAULT 0,
            $COL_MISSED INTEGER NOT NULL DEFAULT 0,
            $COL_CREATED_AT_MS INTEGER NOT NULL DEFAULT 0
        )
    """.trimIndent()

    val CREATE_TIMERS_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_TIMERS (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_LABEL TEXT NOT NULL DEFAULT '',
            $COL_DURATION_MS INTEGER NOT NULL,
            $COL_REMAINING_MS INTEGER NOT NULL,
            $COL_END_EPOCH_MS INTEGER NOT NULL DEFAULT 0,
            $COL_STATUS TEXT NOT NULL DEFAULT 'IDLE',
            $COL_CREATED_AT_MS INTEGER NOT NULL DEFAULT 0
        )
    """.trimIndent()

    val CREATE_WORLD_CITIES_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_WORLD_CITIES (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_CITY TEXT NOT NULL,
            $COL_REGION TEXT NOT NULL DEFAULT '',
            $COL_TIME_ZONE_ID TEXT NOT NULL,
            $COL_SORT_ORDER INTEGER NOT NULL DEFAULT 0
        )
    """.trimIndent()

    val CREATE_SYNC_META_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_SYNC_META (
            $COL_META_KEY TEXT PRIMARY KEY NOT NULL,
            $COL_META_VALUE TEXT NOT NULL
        )
    """.trimIndent()

    fun parseTimerStatus(raw: String?): TimerStatus {
        return TimerStatus.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: TimerStatus.IDLE
    }
}

internal data class ClockAccountStorageSnapshot(
    val alarmIds: Set<String> = emptySet(),
    val timerIds: Set<String> = emptySet(),
    val worldCityIds: Set<String> = emptySet(),
    val meta: Map<String, String> = emptyMap(),
)

/** Probe existing owner storage strictly read-only without creating a database or running migrations. */
internal fun readClockAccountStorageReadOnly(context: Context, ownerScope: String): ClockAccountStorageSnapshot? {
    val name = ai.alphacompute.nativeapp.common.ipc.alertDatabaseName(ClockDbSchema.DB_NAME, ownerScope)
    return readClockAccountStorageReadOnly(context.getDatabasePath(name))
}

internal fun readClockAccountStorageReadOnly(
    file: File,
    openReadOnly: (File) -> SQLiteDatabase = { target ->
        SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READONLY, { _ -> })
    },
): ClockAccountStorageSnapshot? {
    if (!file.isFile) return null
    return openReadOnly(file).use { db ->
        readClockAccountStorage(db)
    }
}

internal fun readClockAccountStorage(db: SQLiteDatabase): ClockAccountStorageSnapshot {
    val tables = mutableSetOf<String>()
    db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
        while (cursor.moveToNext()) {
            cursor.getString(0)?.let(tables::add)
        }
    }
    fun readIds(table: String): Set<String> {
        if (table !in tables) return emptySet()
        val ids = mutableSetOf<String>()
        db.rawQuery("SELECT ${ClockDbSchema.COL_ID} FROM $table", null).use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let(ids::add)
            }
        }
        return ids
    }
    val meta = mutableMapOf<String, String>()
    if (ClockDbSchema.TABLE_SYNC_META in tables) {
        db.rawQuery(
            "SELECT ${ClockDbSchema.COL_META_KEY}, ${ClockDbSchema.COL_META_VALUE} FROM ${ClockDbSchema.TABLE_SYNC_META}",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val key = cursor.getString(0)
                val value = cursor.getString(1)
                if (key != null && value != null) meta[key] = value
            }
        }
    }
    return ClockAccountStorageSnapshot(
        alarmIds = readIds(ClockDbSchema.TABLE_ALARMS),
        timerIds = readIds(ClockDbSchema.TABLE_TIMERS),
        worldCityIds = readIds(ClockDbSchema.TABLE_WORLD_CITIES),
        meta = meta,
    )
}

class AlphaClockDatabase(context: Context, ownerScope: String? = null) : SQLiteOpenHelper(
    context.applicationContext,
    ai.alphacompute.nativeapp.common.ipc.alertDatabaseName(ClockDbSchema.DB_NAME, ownerScope),
    null,
    ClockDbSchema.DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(ClockDbSchema.CREATE_ALARMS_TABLE_SQL)
        db.execSQL(ClockDbSchema.CREATE_TIMERS_TABLE_SQL)
        db.execSQL(ClockDbSchema.CREATE_WORLD_CITIES_TABLE_SQL)
        db.execSQL(ClockDbSchema.CREATE_SYNC_META_TABLE_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 3 && newVersion >= 3) {
            val table = ClockDbSchema.TABLE_ALARMS
            val column = ClockDbSchema.COL_MISSED
            val present = db.rawQuery("SELECT * FROM $table LIMIT 0", null).use { it.getColumnIndex(column) >= 0 }
            if (!present) db.execSQL("ALTER TABLE $table ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
        }
    }
}

class SqliteClockPersistence private constructor(
    private val dbHelper: AlphaClockDatabase,
    private val notificationId: String?,
    private val kind: RingingAlert.Kind?,
) : ClockPersistence {
    constructor(dbHelper: AlphaClockDatabase) : this(dbHelper, null, null)

    private inline fun <T> access(readOrWrite: () -> T): Result<T> =
        if (notificationId != null) Result.success(readOrWrite()) else runCatching(readOrWrite)

    // spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"
    internal fun commitNotification(id: String, target: RingingAlert.Kind, edit: (ClockStore) -> Boolean): ClockStore? {
        return try {
            dbHelper.writableDatabase.transaction {
                val store = ClockStore(SqliteClockPersistence(dbHelper, id, target), advanceTimersOnOpen = false)
                if (!edit(store)) return null
                store
            }
        } catch (_: android.database.SQLException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    // spec/app/clock/alarms.md, "Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision"
    override fun commitRecord(id: String, kind: RingingAlert.Kind, edit: ClockPersistence.() -> Boolean): Boolean {
        return access {
            dbHelper.writableDatabase.transaction {
                val row = SqliteClockPersistence(dbHelper, id, kind)
                if (!row.edit()) return false
                true
            }
        }.getOrDefault(false)
    }

    override fun loadAlarms(): List<AlarmRecord> {
        if (kind == RingingAlert.Kind.TIMER) return emptyList()
        val result = mutableListOf<AlarmRecord>()
        access {
            dbHelper.readableDatabase.query(
                ClockDbSchema.TABLE_ALARMS,
                null,
                notificationId?.let { "${ClockDbSchema.COL_ID} = ?" },
                notificationId?.let { arrayOf(it) },
                null,
                null,
                "${ClockDbSchema.COL_HOUR} ASC, ${ClockDbSchema.COL_MINUTE} ASC",
            ).use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_ID)
                val hourIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_HOUR)
                val minIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_MINUTE)
                val daysIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_DAYS_MASK)
                val labelIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_LABEL)
                val uriIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_RINGTONE_URI)
                val titleIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_RINGTONE_TITLE)
                val vibIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_VIBRATE)
                val enIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_ENABLED)
                val snoozeIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_SNOOZE_MINUTES)
                val nextIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_NEXT_TRIGGER_MS)
                val missedIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_MISSED)
                val ringIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_IS_RINGING)
                val createdIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_CREATED_AT_MS)
                while (cursor.moveToNext()) {
                    result += AlarmRecord(
                        id = cursor.getString(idIdx),
                        hour = cursor.getInt(hourIdx),
                        minute = cursor.getInt(minIdx),
                        daysMask = cursor.getInt(daysIdx),
                        label = cursor.getString(labelIdx).orEmpty(),
                        ringtoneUri = if (cursor.isNull(uriIdx)) null else cursor.getString(uriIdx),
                        ringtoneTitle = cursor.getString(titleIdx).orEmpty().ifBlank { "Default alarm" },
                        vibrate = cursor.getInt(vibIdx) == 1,
                        enabled = cursor.getInt(enIdx) == 1,
                        snoozeMinutes = cursor.getInt(snoozeIdx).coerceIn(1, 60),
                        nextTriggerEpochMs = cursor.getLong(nextIdx),
                        isRinging = cursor.getInt(ringIdx) == 1,
                        missed = cursor.getInt(missedIdx) == 1,
                        createdAtMs = cursor.getLong(createdIdx),
                    )
                }
            }
        }
        return result
    }

    override fun upsertAlarm(alarm: AlarmRecord) {
        access {
            val values = ContentValues().apply {
                put(ClockDbSchema.COL_ID, alarm.id)
                put(ClockDbSchema.COL_HOUR, alarm.hour)
                put(ClockDbSchema.COL_MINUTE, alarm.minute)
                put(ClockDbSchema.COL_DAYS_MASK, alarm.daysMask)
                put(ClockDbSchema.COL_LABEL, alarm.label)
                put(ClockDbSchema.COL_RINGTONE_URI, alarm.ringtoneUri)
                put(ClockDbSchema.COL_RINGTONE_TITLE, alarm.ringtoneTitle)
                put(ClockDbSchema.COL_VIBRATE, if (alarm.vibrate) 1 else 0)
                put(ClockDbSchema.COL_ENABLED, if (alarm.enabled) 1 else 0)
                put(ClockDbSchema.COL_SNOOZE_MINUTES, alarm.snoozeMinutes)
                put(ClockDbSchema.COL_NEXT_TRIGGER_MS, alarm.nextTriggerEpochMs)
                put(ClockDbSchema.COL_IS_RINGING, if (alarm.isRinging) 1 else 0)
                put(ClockDbSchema.COL_MISSED, if (alarm.missed) 1 else 0)
                put(ClockDbSchema.COL_CREATED_AT_MS, alarm.createdAtMs)
            }
            val row = dbHelper.writableDatabase.insertWithOnConflict(
                ClockDbSchema.TABLE_ALARMS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            check(row != -1L)
        }
    }

    override fun deleteAlarm(alarmId: String) {
        access {
            dbHelper.writableDatabase.delete(
                ClockDbSchema.TABLE_ALARMS,
                "${ClockDbSchema.COL_ID} = ?",
                arrayOf(alarmId),
            )
            dbHelper.writableDatabase.delete(
                ClockDbSchema.TABLE_SYNC_META,
                "${ClockDbSchema.COL_META_KEY} IN (?, ?, ?)",
                arrayOf(snoozeKey(alarmId), alarmSoundKey(alarmId), alarmScheduleKey(alarmId)),
            )
        }
    }

    override fun loadTimers(): List<TimerRecord> {
        if (kind == RingingAlert.Kind.ALARM) return emptyList()
        val result = mutableListOf<TimerRecord>()
        access {
            dbHelper.readableDatabase.query(
                ClockDbSchema.TABLE_TIMERS,
                null,
                notificationId?.let { "${ClockDbSchema.COL_ID} = ?" },
                notificationId?.let { arrayOf(it) },
                null,
                null,
                "${ClockDbSchema.COL_CREATED_AT_MS} DESC",
            ).use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_ID)
                val labelIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_LABEL)
                val durIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_DURATION_MS)
                val remIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_REMAINING_MS)
                val endIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_END_EPOCH_MS)
                val statusIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_STATUS)
                val createdIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_CREATED_AT_MS)
                while (cursor.moveToNext()) {
                    result += TimerRecord(
                        id = cursor.getString(idIdx),
                        label = cursor.getString(labelIdx).orEmpty(),
                        durationMs = cursor.getLong(durIdx),
                        remainingMs = cursor.getLong(remIdx),
                        endEpochMs = cursor.getLong(endIdx),
                        status = ClockDbSchema.parseTimerStatus(cursor.getString(statusIdx)),
                        createdAtMs = cursor.getLong(createdIdx),
                    )
                }
            }
        }
        return result
    }

    override fun upsertTimer(timer: TimerRecord) {
        access {
            val values = ContentValues().apply {
                put(ClockDbSchema.COL_ID, timer.id)
                put(ClockDbSchema.COL_LABEL, timer.label)
                put(ClockDbSchema.COL_DURATION_MS, timer.durationMs)
                put(ClockDbSchema.COL_REMAINING_MS, timer.remainingMs)
                put(ClockDbSchema.COL_END_EPOCH_MS, timer.endEpochMs)
                put(ClockDbSchema.COL_STATUS, timer.status.name)
                put(ClockDbSchema.COL_CREATED_AT_MS, timer.createdAtMs)
            }
            val row = dbHelper.writableDatabase.insertWithOnConflict(
                ClockDbSchema.TABLE_TIMERS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            check(row != -1L)
        }
    }

    override fun deleteTimer(timerId: String) {
        runCatching {
            dbHelper.writableDatabase.delete(
                ClockDbSchema.TABLE_TIMERS,
                "${ClockDbSchema.COL_ID} = ?",
                arrayOf(timerId),
            )
        }
    }

    override fun loadWorldCities(): List<WorldCityRecord> {
        if (notificationId != null) return emptyList()
        val result = mutableListOf<WorldCityRecord>()
        runCatching {
            dbHelper.readableDatabase.query(
                ClockDbSchema.TABLE_WORLD_CITIES,
                null,
                null,
                null,
                null,
                null,
                "${ClockDbSchema.COL_SORT_ORDER} ASC",
            ).use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_ID)
                val cityIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_CITY)
                val regionIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_REGION)
                val tzIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_TIME_ZONE_ID)
                val sortIdx = cursor.getColumnIndexOrThrow(ClockDbSchema.COL_SORT_ORDER)
                while (cursor.moveToNext()) {
                    result += WorldCityRecord(
                        id = cursor.getString(idIdx),
                        city = cursor.getString(cityIdx),
                        region = cursor.getString(regionIdx).orEmpty(),
                        timeZoneId = cursor.getString(tzIdx),
                        sortOrder = cursor.getInt(sortIdx),
                    )
                }
            }
        }
        return result
    }

    override fun upsertWorldCity(city: WorldCityRecord) {
        runCatching {
            val values = ContentValues().apply {
                put(ClockDbSchema.COL_ID, city.id)
                put(ClockDbSchema.COL_CITY, city.city)
                put(ClockDbSchema.COL_REGION, city.region)
                put(ClockDbSchema.COL_TIME_ZONE_ID, city.timeZoneId)
                put(ClockDbSchema.COL_SORT_ORDER, city.sortOrder)
            }
            dbHelper.writableDatabase.insertWithOnConflict(
                ClockDbSchema.TABLE_WORLD_CITIES,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    override fun deleteWorldCity(cityId: String) {
        runCatching {
            dbHelper.writableDatabase.delete(
                ClockDbSchema.TABLE_WORLD_CITIES,
                "${ClockDbSchema.COL_ID} = ?",
                arrayOf(cityId),
            )
        }
    }

    override fun loadMeta(requested: List<String>): Map<String, String>? = access {
        dbHelper.readableDatabase.query(
            ClockDbSchema.TABLE_SYNC_META,
            arrayOf(ClockDbSchema.COL_META_KEY, ClockDbSchema.COL_META_VALUE),
            "${ClockDbSchema.COL_META_KEY} IN (${requested.joinToString { "?" }})",
            requested.toTypedArray(),
            null,
            null,
            null,
        ).use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) }
        }
    }.getOrNull()

    override fun loadMeta(key: String): String? {
        return access {
            dbHelper.readableDatabase.query(
                ClockDbSchema.TABLE_SYNC_META,
                arrayOf(ClockDbSchema.COL_META_VALUE),
                "${ClockDbSchema.COL_META_KEY} = ?",
                arrayOf(key),
                null,
                null,
                null,
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    override fun putMeta(key: String, value: String) {
        access {
            val values = ContentValues().apply {
                put(ClockDbSchema.COL_META_KEY, key)
                put(ClockDbSchema.COL_META_VALUE, value)
            }
            val row = dbHelper.writableDatabase.insertWithOnConflict(
                ClockDbSchema.TABLE_SYNC_META,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            check(row != -1L)
        }
    }
}

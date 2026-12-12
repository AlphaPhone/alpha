package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.ZoneId

data class RawCalendarRow(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val accessLevel: Int,
    val isPrimary: Boolean,
)

data class RawCalendarInstanceRow(
    val instanceId: Long,
    val eventId: Long,
    val calendarId: Long,
    val title: String,
    val description: String?,
    val location: String?,
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val rrule: String?,
)

object CalendarProviderMappers {
    const val ACCESS_CONTRIBUTOR = 500

    fun mapCalendars(rows: List<RawCalendarRow>): List<CalendarAccount> {
        return rows.map { row ->
            CalendarAccount(
                id = row.id.toString(),
                displayName = row.displayName.trim().ifEmpty { row.accountName.trim().ifEmpty { "Device Calendar" } },
                accountName = row.accountName.trim().ifEmpty { "Local" },
                source = CalendarSource.DEVICE,
                writable = row.accessLevel >= ACCESS_CONTRIBUTOR,
                isPrimary = row.isPrimary,
            )
        }
    }

    fun mapInstances(
        rows: List<RawCalendarInstanceRow>,
        calendars: List<CalendarAccount>,
    ): List<CalendarEvent> {
        val calById = calendars.associateBy { it.id }
        return rows.map { row ->
            val cal = calById[row.calendarId.toString()]
            val safeEnd = if (row.endMs > row.beginMs) {
                row.endMs
            } else if (row.allDay) {
                row.beginMs + 86_400_000L
            } else {
                row.beginMs + 3_600_000L
            }
            CalendarEvent(
                id = "dev-${row.eventId}-${row.beginMs}",
                eventId = row.eventId.toString(),
                calendarId = row.calendarId.toString(),
                calendarName = cal?.displayName ?: "Device Calendar",
                source = CalendarSource.DEVICE,
                title = row.title.trim().ifEmpty { "(No title)" },
                description = row.description?.trim().orEmpty(),
                location = row.location?.trim().orEmpty(),
                startEpochMs = row.beginMs,
                endEpochMs = safeEnd,
                isAllDay = row.allDay,
                recurrenceRule = row.rrule?.takeIf { it.isNotBlank() },
                editable = cal?.writable ?: true,
            )
        }
    }
}

interface CalendarSystemProvider {
    fun permissionsSnapshot(): CalendarPermissionsSnapshot
    fun readCalendars(): List<CalendarAccount>?
    fun readEvents(windowStartMs: Long, windowEndMs: Long): List<CalendarEvent>?
    fun readEventById(eventId: String): CalendarEvent? = null
    fun insertEvent(event: CalendarEvent, zone: ZoneId): String?
    fun updateEvent(event: CalendarEvent, zone: ZoneId): Boolean
    fun deleteEvent(eventId: String): Boolean
}

class NoOpCalendarSystemProvider : CalendarSystemProvider {
    override fun permissionsSnapshot(): CalendarPermissionsSnapshot = CalendarPermissionsSnapshot()
    override fun readCalendars(): List<CalendarAccount>? = null
    override fun readEvents(windowStartMs: Long, windowEndMs: Long): List<CalendarEvent>? = null
    override fun insertEvent(event: CalendarEvent, zone: ZoneId): String? = null
    override fun updateEvent(event: CalendarEvent, zone: ZoneId): Boolean = false
    override fun deleteEvent(eventId: String): Boolean = false
}

class AndroidCalendarSystemProvider(context: Context) : CalendarSystemProvider {
    private val appContext = context.applicationContext

    override fun permissionsSnapshot(): CalendarPermissionsSnapshot = CalendarPermissionsSnapshot(
        readCalendar = isGranted(Manifest.permission.READ_CALENDAR),
        writeCalendar = isGranted(Manifest.permission.WRITE_CALENDAR),
    )

    override fun readCalendars(): List<CalendarAccount>? {
        if (!isGranted(Manifest.permission.READ_CALENDAR)) return null
        val rows = mutableListOf<RawCalendarRow>()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.IS_PRIMARY,
        )
        runCatching {
            appContext.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
                val nameIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
                val acctIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
                val accessIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)
                val primaryIdx = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val acct = if (acctIdx >= 0) cursor.getString(acctIdx).orEmpty() else ""
                    val access = if (accessIdx >= 0) cursor.getInt(accessIdx) else 0
                    val primary = primaryIdx >= 0 && cursor.getInt(primaryIdx) == 1
                    rows += RawCalendarRow(id, name, acct, access, primary)
                }
            }
        }
        return CalendarProviderMappers.mapCalendars(rows)
    }

    override fun readEvents(windowStartMs: Long, windowEndMs: Long): List<CalendarEvent>? {
        if (!isGranted(Manifest.permission.READ_CALENDAR)) return null
        val calendars = readCalendars().orEmpty()
        val rows = mutableListOf<RawCalendarInstanceRow>()
        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, windowStartMs)
        ContentUris.appendId(uriBuilder, windowEndMs)
        val projection = arrayOf(
            CalendarContract.Instances._ID,
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.RRULE,
        )
        runCatching {
            appContext.contentResolver.query(
                uriBuilder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                val instIdx = cursor.getColumnIndex(CalendarContract.Instances._ID)
                val evIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val calIdx = cursor.getColumnIndex(CalendarContract.Instances.CALENDAR_ID)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val descIdx = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val locIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndex(CalendarContract.Instances.END)
                val allDayIdx = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                val rruleIdx = cursor.getColumnIndex(CalendarContract.Instances.RRULE)
                var count = 0
                while (cursor.moveToNext() && count < 400) {
                    count++
                    rows += RawCalendarInstanceRow(
                        instanceId = if (instIdx >= 0) cursor.getLong(instIdx) else count.toLong(),
                        eventId = if (evIdx >= 0) cursor.getLong(evIdx) else count.toLong(),
                        calendarId = if (calIdx >= 0) cursor.getLong(calIdx) else 1L,
                        title = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else "",
                        description = if (descIdx >= 0) cursor.getString(descIdx) else null,
                        location = if (locIdx >= 0) cursor.getString(locIdx) else null,
                        beginMs = if (beginIdx >= 0) cursor.getLong(beginIdx) else windowStartMs,
                        endMs = if (endIdx >= 0) cursor.getLong(endIdx) else windowStartMs + 3_600_000L,
                        allDay = allDayIdx >= 0 && cursor.getInt(allDayIdx) == 1,
                        rrule = if (rruleIdx >= 0) cursor.getString(rruleIdx) else null,
                    )
                }
            }
        }
        return CalendarProviderMappers.mapInstances(rows, calendars)
    }

    override fun readEventById(eventId: String): CalendarEvent? {
        if (!isGranted(Manifest.permission.READ_CALENDAR)) return null
        val numericId = eventId.trim().removePrefix("dev-").toLongOrNull() ?: return null
        val calendars = readCalendars().orEmpty()
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, numericId)
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.EVENT_LOCATION,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.RRULE,
        )
        var row: RawCalendarInstanceRow? = null
        runCatching {
            appContext.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(CalendarContract.Events._ID)
                    val calIdx = cursor.getColumnIndex(CalendarContract.Events.CALENDAR_ID)
                    val titleIdx = cursor.getColumnIndex(CalendarContract.Events.TITLE)
                    val descIdx = cursor.getColumnIndex(CalendarContract.Events.DESCRIPTION)
                    val locIdx = cursor.getColumnIndex(CalendarContract.Events.EVENT_LOCATION)
                    val startIdx = cursor.getColumnIndex(CalendarContract.Events.DTSTART)
                    val endIdx = cursor.getColumnIndex(CalendarContract.Events.DTEND)
                    val allDayIdx = cursor.getColumnIndex(CalendarContract.Events.ALL_DAY)
                    val rruleIdx = cursor.getColumnIndex(CalendarContract.Events.RRULE)
                    val evId = if (idIdx >= 0) cursor.getLong(idIdx) else numericId
                    val startMs = if (startIdx >= 0) cursor.getLong(startIdx) else 0L
                    val rawEndMs = if (endIdx >= 0) cursor.getLong(endIdx) else 0L
                    val allDay = allDayIdx >= 0 && cursor.getInt(allDayIdx) == 1
                    val endMs = if (rawEndMs > startMs) {
                        rawEndMs
                    } else if (allDay) {
                        startMs + 86_400_000L
                    } else {
                        startMs + 3_600_000L
                    }
                    if (startMs > 0L) {
                        row = RawCalendarInstanceRow(
                            instanceId = evId,
                            eventId = evId,
                            calendarId = if (calIdx >= 0) cursor.getLong(calIdx) else 1L,
                            title = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else "",
                            description = if (descIdx >= 0) cursor.getString(descIdx) else null,
                            location = if (locIdx >= 0) cursor.getString(locIdx) else null,
                            beginMs = startMs,
                            endMs = endMs,
                            allDay = allDay,
                            rrule = if (rruleIdx >= 0) cursor.getString(rruleIdx) else null,
                        )
                    }
                }
            }
        }
        val found = row ?: return null
        return CalendarProviderMappers.mapInstances(listOf(found), calendars).firstOrNull()
    }

    override fun insertEvent(event: CalendarEvent, zone: ZoneId): String? {
        if (!isGranted(Manifest.permission.WRITE_CALENDAR)) return null
        val targetCalendarId = resolveWritableCalendarId(event.calendarId) ?: return null
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, targetCalendarId)
            put(CalendarContract.Events.TITLE, event.title)
            put(CalendarContract.Events.DESCRIPTION, event.description)
            put(CalendarContract.Events.EVENT_LOCATION, event.location)
            put(CalendarContract.Events.DTSTART, event.startEpochMs)
            put(CalendarContract.Events.DTEND, event.endEpochMs)
            put(CalendarContract.Events.ALL_DAY, if (event.isAllDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (event.isAllDay) "UTC" else zone.id)
        }
        val uri = runCatching {
            appContext.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
        }.getOrNull() ?: return null
        return runCatching { ContentUris.parseId(uri).toString() }.getOrNull()
    }

    override fun updateEvent(event: CalendarEvent, zone: ZoneId): Boolean {
        if (!isGranted(Manifest.permission.WRITE_CALENDAR)) return false
        val numericId = event.numericEventId ?: return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, numericId)
        val values = ContentValues().apply {
            put(CalendarContract.Events.TITLE, event.title)
            put(CalendarContract.Events.DESCRIPTION, event.description)
            put(CalendarContract.Events.EVENT_LOCATION, event.location)
            put(CalendarContract.Events.DTSTART, event.startEpochMs)
            put(CalendarContract.Events.DTEND, event.endEpochMs)
            put(CalendarContract.Events.ALL_DAY, if (event.isAllDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (event.isAllDay) "UTC" else zone.id)
        }
        return runCatching {
            appContext.contentResolver.update(uri, values, null, null) > 0
        }.getOrDefault(false)
    }

    override fun deleteEvent(eventId: String): Boolean {
        if (!isGranted(Manifest.permission.WRITE_CALENDAR)) return false
        val numericId = eventId.removePrefix("dev-").toLongOrNull() ?: return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, numericId)
        return runCatching {
            appContext.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
    }

    private fun resolveWritableCalendarId(preferredId: String): Long? {
        val calendars = readCalendars().orEmpty()
        if (preferredId != "local-primary") {
            return calendars.singleOrNull { it.id == preferredId && it.writable }?.id?.toLongOrNull()
        }
        val primary = calendars.firstOrNull { it.writable && it.isPrimary }
            ?: calendars.firstOrNull { it.writable }
        if (primary != null) {
            return primary.id.toLongOrNull()
        }
        return ensureLocalCalendarId()
    }

    private fun ensureLocalCalendarId(): Long? {
        if (!isGranted(Manifest.permission.WRITE_CALENDAR)) return null
        val syncUri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            .build()
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, LOCAL_CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, LOCAL_CALENDAR_DISPLAY_NAME)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            put(CalendarContract.Calendars.IS_PRIMARY, 1)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF0000FF.toInt())
            put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
        }
        val inserted = runCatching {
            appContext.contentResolver.insert(syncUri, values)
        }.getOrNull() ?: return null
        return runCatching { ContentUris.parseId(inserted) }.getOrNull()
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val LOCAL_ACCOUNT_NAME = "Alpha"
        private const val LOCAL_CALENDAR_NAME = "alpha_phone_local"
        private const val LOCAL_CALENDAR_DISPLAY_NAME = "Phone Calendar"
    }
}

class AndroidDayWidgetBroadcaster(context: Context) : DayWidgetBroadcaster {
    private val appContext = context.applicationContext

    override fun notifyDayChanged() {
        val targeted = Intent(ACTION_DAY_REFRESH).apply {
            setPackage(AlphaBinderContract.CORE_PACKAGE)
        }
        runCatching { appContext.sendBroadcast(targeted) }
    }

    companion object {
        const val ACTION_DAY_REFRESH = "ai.alphacompute.alphaphone.widget.DAY_REFRESH"
    }
}

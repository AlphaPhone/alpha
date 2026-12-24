package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.eliza.plugins.calendar.CalendarEventGuard.ScopedDeletion
import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
    val accessLevel: Int,
    val repeating: Boolean = !rrule.isNullOrBlank(),
)

object CalendarProviderMappers {
    const val ACCESS_CONTRIBUTOR = CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
    internal const val VISIBLE_EVENT_LIMIT = 400

    fun deletionReview(
        event: CalendarEvent,
        revision: String,
        sourceRevision: String,
        recurrence: String,
        evidence: JSONObject,
    ): CalendarDeletionReview? {
        if (!event.fromProvider || !event.editable || revision.isBlank() || sourceRevision.isBlank() ||
            evidence.opt("sourceCurrent") != true || evidence.opt("bounded") != true ||
            evidence.opt("instances") != 1 || evidence.optLong("begin", -1) != event.startEpochMs ||
            evidence.optLong("finish", -1) != event.storedEndMs
        ) return null
        val parent = when (evidence.optString("selectedRow")) {
            "ParentRow" -> true
            "ExceptionRow" -> false
            else -> return null
        }
        if (recurrence == "one-off") {
            if (!parent || event.repeating || evidence.opt("otherExceptions") != false) return null
            return CalendarDeletionReview(event, revision, sourceRevision)
        }
        if (!event.repeating || recurrence !in setOf("rule", "date-list")) return null
        val start = if (parent) event.startEpochMs else evidence.optLong("exceptionOriginal", -1)
        val exception = evidence.optString("liveException")
        val action = when {
            recurrence != "rule" || start < 0 -> null
            !parent && exception == "SelectedException" && evidence.optString("sync") == "SyncedSeries" -> "CancelOccurrence"
            !parent || exception != "NoLiveException" -> null
            evidence.optString("sync") == "SyncedSeries" -> "InsertCancelledOccurrence"
            evidence.optString("sync") == "LocalUnsynced" && evidence.opt("otherExceptions") == false &&
                start % 1_000 == 0L -> "ExcludeOccurrence"
            else -> null
        }
        if (!parent && action == null) return null
        return CalendarDeletionReview(event, revision, sourceRevision, action, start, allowSeries = parent)
    }

    fun removalConfirmed(change: String, readback: JSONObject): Boolean {
        if (readback.opt("instanceRemains") != false) return false
        val parent = readback.optString("parentAfter")
        return when (change) {
            "DeleteRow" -> parent == "ParentGone"
            "ExcludeOccurrence" -> parent == "ParentLive" && readback.opt("exclusionExact") == true
            "CancelOccurrence", "InsertCancelledOccurrence" -> parent == "ParentLive" && readback.opt("cancelledAtStart") == 1
            else -> false
        }
    }

    fun mapCalendars(rows: List<RawCalendarRow>): List<CalendarAccount> {
        return rows.filter { it.accessLevel >= CalendarContract.Calendars.CAL_ACCESS_FREEBUSY }.map { row ->
            CalendarAccount(
                id = row.id.toString(),
                displayName = row.displayName.trim().ifEmpty { row.accountName.trim().ifEmpty { "Device Calendar" } },
                accountName = row.accountName.trim().ifEmpty { "Local" },
                source = CalendarSource.DEVICE,
                writable = row.accessLevel >= ACCESS_CONTRIBUTOR,
                isPrimary = row.isPrimary,
                detailsVisible = row.accessLevel >= CalendarContract.Calendars.CAL_ACCESS_READ,
            )
        }
    }

    fun mapInstances(
        rows: List<RawCalendarInstanceRow>,
        calendars: List<CalendarAccount>,
    ): List<CalendarEvent> {
        val calById = calendars.associateBy { it.id }
        return rows.mapNotNull { row ->
            val cal = calById[row.calendarId.toString()] ?: return@mapNotNull null
            if (row.accessLevel < CalendarContract.Calendars.CAL_ACCESS_FREEBUSY) return@mapNotNull null
            val detailsVisible = cal.detailsVisible && row.accessLevel >= CalendarContract.Calendars.CAL_ACCESS_READ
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
                calendarName = cal.displayName,
                source = CalendarSource.DEVICE,
                title = if (detailsVisible) row.title.trim().ifEmpty { "(No title)" } else "Busy",
                description = if (detailsVisible) row.description.orEmpty() else "",
                location = if (detailsVisible) row.location.orEmpty() else "",
                startEpochMs = row.beginMs,
                endEpochMs = safeEnd,
                isAllDay = row.allDay,
                recurrenceRule = row.rrule?.takeIf { detailsVisible && it.isNotBlank() },
                editable = cal.writable && detailsVisible && row.accessLevel >= ACCESS_CONTRIBUTOR,
                providerTitle = row.title.takeIf { detailsVisible },
                providerEndMs = row.endMs.takeIf { it != safeEnd },
                repeating = detailsVisible && row.repeating,
            )
        }
    }
}

interface CalendarSystemProvider {
    fun permissionsSnapshot(): CalendarPermissionsSnapshot
    fun readCalendars(): List<CalendarAccount>?
    fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>): List<CalendarEvent>?
    fun readEventById(eventId: String): CalendarEvent? = null
    fun insertEvent(event: CalendarEvent, zone: ZoneId): String?
    suspend fun updateEvent(original: CalendarEvent, event: CalendarEvent, zone: ZoneId): Boolean
    suspend fun inspectDeletion(event: CalendarEvent): CalendarDeletionReview?
    suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope): CalendarDeleteOutcome
}

class NoOpCalendarSystemProvider : CalendarSystemProvider {
    override fun permissionsSnapshot(): CalendarPermissionsSnapshot = CalendarPermissionsSnapshot()
    override fun readCalendars(): List<CalendarAccount>? = null
    override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>): List<CalendarEvent>? = null
    override fun insertEvent(event: CalendarEvent, zone: ZoneId): String? = null
    override suspend fun updateEvent(original: CalendarEvent, event: CalendarEvent, zone: ZoneId) = false
    override suspend fun inspectDeletion(event: CalendarEvent): CalendarDeletionReview? = null
    override suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope) = CalendarDeleteOutcome.CONFLICT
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
                if (idIdx < 0 || accessIdx < 0) return null
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val acct = if (acctIdx >= 0) cursor.getString(acctIdx).orEmpty() else ""
                    val access = cursor.getInt(accessIdx)
                    val primary = primaryIdx >= 0 && cursor.getInt(primaryIdx) == 1
                    rows += RawCalendarRow(id, name, acct, access, primary)
                }
            } ?: return null
        }.getOrElse { return null }
        if (!isGranted(Manifest.permission.READ_CALENDAR)) return null
        return CalendarProviderMappers.mapCalendars(rows)
    }

    override fun readEvents(windowStartMs: Long, windowEndMs: Long, calendars: List<CalendarAccount>): List<CalendarEvent>? =
        readInstances(windowStartMs, windowEndMs, calendars)

    private fun readInstances(
        windowStartMs: Long,
        windowEndMs: Long,
        calendars: List<CalendarAccount>,
        eventId: Long? = null,
    ): List<CalendarEvent>? {
        if (!isGranted(Manifest.permission.READ_CALENDAR)) return null
        if (calendars.isEmpty()) return emptyList()
        val rows = mutableListOf<RawCalendarInstanceRow>()
        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, windowStartMs)
        ContentUris.appendId(uriBuilder, windowEndMs)
        val projection = arrayOf(
            CalendarContract.Instances._ID,
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.RRULE,
            CalendarContract.Instances.RDATE,
            CalendarContract.Instances.ORIGINAL_ID,
            CalendarContract.Instances.ORIGINAL_SYNC_ID,
        )
        runCatching {
            appContext.contentResolver.query(
                uriBuilder.build(),
                projection,
                "${CalendarContract.Instances.VISIBLE} = 1" +
                    if (eventId == null) "" else " AND ${CalendarContract.Instances.EVENT_ID} = ?",
                eventId?.let { arrayOf(it.toString()) },
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                val instIdx = cursor.getColumnIndex(CalendarContract.Instances._ID)
                val evIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val calIdx = cursor.getColumnIndex(CalendarContract.Instances.CALENDAR_ID)
                val accessIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.CALENDAR_ACCESS_LEVEL)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val descIdx = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val locIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndex(CalendarContract.Instances.END)
                val allDayIdx = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                val rruleIdx = cursor.getColumnIndex(CalendarContract.Instances.RRULE)
                val recurrenceIndexes = listOf(
                    rruleIdx,
                    cursor.getColumnIndex(CalendarContract.Instances.RDATE),
                    cursor.getColumnIndex(CalendarContract.Instances.ORIGINAL_ID),
                    cursor.getColumnIndex(CalendarContract.Instances.ORIGINAL_SYNC_ID),
                )
                if (evIdx < 0 || calIdx < 0 || beginIdx < 0 || endIdx < 0) return null
                var count = 0
                while (count <= CalendarProviderMappers.VISIBLE_EVENT_LIMIT && cursor.moveToNext()) {
                    count++
                    rows += RawCalendarInstanceRow(
                        instanceId = if (instIdx >= 0) cursor.getLong(instIdx) else count.toLong(),
                        eventId = cursor.getLong(evIdx),
                        accessLevel = cursor.getInt(accessIdx),
                        calendarId = cursor.getLong(calIdx),
                        title = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else "",
                        description = if (descIdx >= 0) cursor.getString(descIdx) else null,
                        location = if (locIdx >= 0) cursor.getString(locIdx) else null,
                        beginMs = cursor.getLong(beginIdx),
                        endMs = cursor.getLong(endIdx),
                        allDay = allDayIdx >= 0 && cursor.getInt(allDayIdx) == 1,
                        rrule = if (rruleIdx >= 0) cursor.getString(rruleIdx) else null,
                        repeating = recurrenceIndexes.any { it < 0 || !cursor.getString(it).isNullOrBlank() },
                    )
                }
            } ?: return null
        }.getOrElse { return null }
        if (!isGranted(Manifest.permission.READ_CALENDAR)) return null
        return CalendarProviderMappers.mapInstances(rows, calendars)
    }

    override fun readEventById(eventId: String): CalendarEvent? {
        if (!isGranted(Manifest.permission.READ_CALENDAR)) return null
        val key = eventId.trim().removePrefix("dev-")
        val numericId = key.substringBefore('-').toLongOrNull()?.takeIf { it > 0 } ?: return null
        val calendars = readCalendars()?.takeIf { it.isNotEmpty() } ?: return null
        val occurrence = key.contains('-')
        val start = if (occurrence) key.substringAfter('-').toLongOrNull() else runCatching {
            appContext.contentResolver.query(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, numericId),
                arrayOf(CalendarContract.Events.DTSTART),
                "${CalendarContract.Events.VISIBLE} = 1 AND ${CalendarContract.Events.DELETED} = 0",
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()
        if (start == null || !CalendarDateMath.supportsEpoch(start)) return null
        return readInstances(start, start + 1, calendars, numericId)?.singleOrNull {
            it.eventId == numericId.toString() && it.startEpochMs == start && (occurrence || !it.repeating)
        }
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

    override suspend fun updateEvent(original: CalendarEvent, event: CalendarEvent, zone: ZoneId): Boolean =
        withContext(Dispatchers.IO) {
            if (!original.supportsEditing || original.eventId != event.eventId || original.calendarId != event.calendarId ||
                !mayWrite() || resolveWritableCalendarId(event.calendarId) == null
            ) return@withContext false
            val numericId = original.numericEventId ?: return@withContext false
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
            val where = "calendar_id=? AND dtstart=? AND dtend=? AND allDay=? AND deleted=0 AND " +
                "COALESCE(title,'')=? AND COALESCE(description,'')=? AND COALESCE(eventLocation,'')=? AND " +
                "COALESCE(rrule,'')='' AND COALESCE(rdate,'')='' AND original_id IS NULL AND original_sync_id IS NULL"
            val args = arrayOf(
                original.calendarId, original.startEpochMs.toString(), original.storedEndMs.toString(),
                if (original.isAllDay) "1" else "0", original.providerTitle ?: original.title, original.description,
                original.location,
            )
            val operations = arrayListOf(
                ContentProviderOperation.newAssertQuery(CalendarContract.Events.CONTENT_URI)
                    .withSelection("_id=? AND $where", arrayOf(numericId.toString(), *args)).withExpectedCount(1).build(),
                ContentProviderOperation.newUpdate(uri).withValues(values).withExpectedCount(1).build(),
            )
            runCatching { appContext.contentResolver.applyBatch(CalendarContract.AUTHORITY, operations) }.isSuccess
        }

    private fun mayWrite() = isGranted(Manifest.permission.READ_CALENDAR) && isGranted(Manifest.permission.WRITE_CALENDAR)

    override suspend fun inspectDeletion(event: CalendarEvent): CalendarDeletionReview? = withContext(Dispatchers.IO) {
        runCatching { inspectProvider(event)?.second }.getOrNull()
    }

    private fun inspectProvider(event: CalendarEvent): Pair<ScopedDeletion, CalendarDeletionReview>? {
        if (!mayWrite() || !event.fromProvider || !event.editable) return null
        val resolver = appContext.contentResolver
        val snapshot = ScopedDeletion.of(
            resolver, event.numericEventId ?: return null, event.calendarId.toLongOrNull() ?: return null,
        ) ?: return null
        val expected = JSONObject().put("title", event.providerTitle ?: event.title)
            .put("body", event.description).put("location", event.location)
        if (!snapshot.writable() || !snapshot.matches(expected)) return null
        val evidence = snapshot.evidence(resolver, event.startEpochMs, event.storedEndMs)
        val guardCannotCount = event.storedEndMs <= event.startEpochMs
        if (guardCannotCount && readEventById(event.id) == event) evidence.put("instances", 1)
        val review = CalendarProviderMappers.deletionReview(
            event, snapshot.revision, snapshot.sourceRevision, snapshot.recurrence(), evidence,
        ) ?: return null
        return snapshot to review
    }

    override suspend fun deleteReviewed(review: CalendarDeletionReview, scope: CalendarDeleteScope): CalendarDeleteOutcome =
        withContext(Dispatchers.IO) {
            if (!review.allows(scope)) return@withContext CalendarDeleteOutcome.CONFLICT
            var dispatched = false
            try {
                val (snapshot, current) = inspectProvider(review.event) ?: return@withContext CalendarDeleteOutcome.CONFLICT
                if (review != current) return@withContext CalendarDeleteOutcome.CONFLICT
                val occurrence = scope == CalendarDeleteScope.OCCURRENCE
                val change = if (occurrence) requireNotNull(review.occurrenceChange) else "DeleteRow"
                val start = if (occurrence) review.originalStart else -1L
                val operations = snapshot.batch(change, start) ?: return@withContext CalendarDeleteOutcome.CONFLICT
                val resolver = appContext.contentResolver
                dispatched = true
                resolver.applyBatch(CalendarContract.AUTHORITY, operations)
                val readback = snapshot.readback(resolver, change, start)
                if (CalendarProviderMappers.removalConfirmed(change, readback)) CalendarDeleteOutcome.REMOVED
                else CalendarDeleteOutcome.UNKNOWN
            } catch (_: android.content.OperationApplicationException) {
                CalendarDeleteOutcome.CONFLICT
            } catch (_: Exception) {
                if (dispatched) CalendarDeleteOutcome.UNKNOWN else CalendarDeleteOutcome.CONFLICT
            }
        }

    private fun resolveWritableCalendarId(preferredId: String): Long? {
        val calendars = readCalendars() ?: return null
        if (preferredId != "local-primary") {
            return calendars.singleOrNull { it.id == preferredId }?.takeIf { it.writable }?.id?.toLongOrNull()
        }
        if (calendars.any { it.writable }) return null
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

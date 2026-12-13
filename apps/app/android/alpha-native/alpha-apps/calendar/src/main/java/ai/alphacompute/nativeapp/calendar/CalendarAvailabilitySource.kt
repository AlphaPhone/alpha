// spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"
package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.ipc.AlphaCalendarAvailability
import ai.alphacompute.ipc.AlphaIpcContract
import ai.eliza.plugins.calendar.read.CalendarSourceIdentity
import ai.eliza.plugins.calendar.read.SelectedCalendarReader
import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.DatabaseUtils
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

internal data class AvailabilityChoice(val id: Long, val label: String, val account: String, val local: Boolean)
internal data class AvailabilityAnswer(val result: String?, val summary: String)

internal interface AvailabilityReader {
    fun calendars(): List<AvailabilityChoice>?
    fun read(window: AlphaCalendarAvailability, selected: List<AvailabilityChoice>): AvailabilityAnswer?
    fun retire()
}

internal class CalendarAvailabilitySource(context: Context) : AvailabilityReader {
    private val app = context.applicationContext
    private data class Offer(val choice: AvailabilityChoice, val revision: String)
    private val offers = AtomicReference<Map<Long, Offer>?>(emptyMap())

    override fun retire() {
        offers.set(null)
    }

    private fun allowed() = offers.get() != null && !Thread.currentThread().isInterrupted &&
        AlphaIpcContract.isInteractiveAndUnlocked(app) &&
        app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    override fun calendars(): List<AvailabilityChoice>? = try {
        val previous = checkNotNull(offers.get())
        val offered = sources()
        check(allowed() && offers.compareAndSet(previous, offered))
        offered.values.map { it.choice }
    } catch (_: Exception) {
        retire()
        null
    }

    private fun sources(): Map<Long, Offer> {
        check(allowed())
        val result = mutableMapOf<Long, Offer>()
        val fields = CalendarSourceIdentity.fields() + Calendars.CALENDAR_DISPLAY_NAME
        val where = "${Calendars.CALENDAR_ACCESS_LEVEL}>=${Calendars.CAL_ACCESS_FREEBUSY} AND ${Calendars.DELETED}=0"
        checkNotNull(app.contentResolver.query(Calendars.CONTENT_URI, fields, where, null, "${Calendars._ID} ASC")).use { rows ->
            while (rows.moveToNext()) {
                check(result.size < SelectedCalendarReader.AVAILABILITY_SOURCES)
                val values = ContentValues()
                DatabaseUtils.cursorRowToContentValues(rows, values)
                val id = checkNotNull(values.getAsLong(Calendars._ID))
                val access = checkNotNull(values.getAsInteger(Calendars.CALENDAR_ACCESS_LEVEL))
                check(id > 0 && id !in result && access >= Calendars.CAL_ACCESS_FREEBUSY)
                val local = values.getAsString(Calendars.ACCOUNT_TYPE) == CalendarContract.ACCOUNT_TYPE_LOCAL
                val choice = AvailabilityChoice(
                    id,
                    label(values.getAsString(Calendars.CALENDAR_DISPLAY_NAME), "Calendar $id"),
                    label(values.getAsString(Calendars.ACCOUNT_NAME), if (local) "On this phone" else "Account unavailable"),
                    local,
                )
                result[id] = Offer(choice, CalendarSourceIdentity.digest(values))
            }
        }
        return result
    }

    private fun label(value: String?, fallback: String) =
        value?.trim()?.takeIf { it.isNotBlank() && '\u0000' !in it }?.take(200)?.dropLastWhile { it.isHighSurrogate() }?.ifEmpty { fallback }
            ?: fallback

    override fun read(window: AlphaCalendarAvailability, selected: List<AvailabilityChoice>): AvailabilityAnswer? {
        return try {
            val offered = checkNotNull(offers.get())
            val chosen = selected.toList()
            check(chosen.size in 1..SelectedCalendarReader.AVAILABILITY_SELECTED && chosen.distinctBy { it.id }.size == chosen.size)
            val zone = ZoneId.systemDefault()
            check(window.timeZone().length in 1..128 && ZoneId.of(window.timeZone()).rules == zone.rules)
            check(window.start().length == 24 && window.end().length == 24)
            val identities = JSONArray()
            for (choice in chosen) {
                val offer = offered.getValue(choice.id)
                check(offer.choice === choice)
                identities.put(JSONObject().put("id", choice.id.toString()).put("revision", offer.revision))
            }
            check(sources() == offered && offers.get() === offered && allowed())
            if (chosen.any { !it.local }) {
                return AvailabilityAnswer(null, "Availability is unknown because a synced calendar may be out of date. Nothing was shared.")
            }
            val rows = SelectedCalendarReader.readAvailability(app.contentResolver, identities, window.start(), window.end(), zone)
            val answer = availability(window, zone, chosen.size, rows)
            check(sources() == offered && offers.get() === offered && allowed() && ZoneId.systemDefault() == zone)
            answer
        } catch (_: Exception) {
            null
        }
    }
}

private const val DAY_MS = 86_400_000L
private val utc = DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT)
private val minutes = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm xxx", Locale.ROOT)
private val millis = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS xxx", Locale.ROOT)

private fun span(from: Instant, to: Instant, zone: ZoneId): String {
    val format = if (from.toEpochMilli() % 60_000L == 0L && to.toEpochMilli() % 60_000L == 0L) minutes else millis
    return "${format.format(from.atZone(zone))} – ${format.format(to.atZone(zone))}"
}

internal fun availabilityRange(window: AlphaCalendarAvailability): String =
    span(Instant.parse(window.start()), Instant.parse(window.end()), ZoneId.of(window.timeZone())) + " (${window.timeZone()})"

private data class Slot(val start: Instant, val end: Instant, val allDay: Boolean, val tentative: Boolean)

private fun availability(window: AlphaCalendarAvailability, zone: ZoneId, count: Int, rows: JSONArray): AvailabilityAnswer {
    val start = Instant.parse(window.start())
    val end = Instant.parse(window.end())
    val slots = mutableListOf<Slot>()
    var ignored = 0
    for (index in 0 until rows.length()) {
        val row = rows.getJSONObject(index)
        val allDay = row.getBoolean("allDay")
        fun bound(key: String): Instant {
            val raw = Instant.parse(row.getString(key))
            if (!allDay) return raw
            check(raw.toEpochMilli() % DAY_MS == 0L)
            return LocalDate.ofEpochDay(raw.toEpochMilli() / DAY_MS).atStartOfDay(zone).toInstant()
        }
        val from = bound("start")
        val to = bound("end")
        check(to >= from && (!allDay || row.getString("start") != row.getString("end")))
        val begin = maxOf(start, from)
        val finish = minOf(end, to)
        if (finish <= begin) continue
        when (val availability = row.getString("availability")) {
            "free" -> ignored++
            "busy", "tentative" -> slots.add(Slot(begin, finish, allDay, availability == "tentative"))
            else -> error("Unsupported availability")
        }
    }
    slots.sortWith(compareBy(Slot::start, Slot::end, Slot::allDay, Slot::tentative))
    val busy = JSONArray()
    val summary = buildString {
        append(if (slots.isEmpty()) "Free" else "Busy")
        append(" · $count ").append(if (count == 1) "calendar" else "calendars")
        append("\n").append(availabilityRange(window))
        for (slot in slots) {
            busy.put(
                JSONObject().put("start", utc.format(slot.start)).put("end", utc.format(slot.end))
                    .put("allDay", slot.allDay).put("tentative", slot.tentative),
            )
            append("\n").append(span(slot.start, slot.end, zone))
            if (slot.allDay) append(" · All day")
            if (slot.tentative) append(" · Tentative")
        }
        append("\nTransparent events ignored · $ignored")
    }
    val result = JSONObject()
        .put("version", 1).put("kind", "calendar_availability")
        .put("window", JSONObject().put("start", window.start()).put("end", window.end()).put("timeZone", window.timeZone()))
        .put("calendarCount", count).put("status", if (slots.isEmpty()) "free" else "busy")
        .put("busy", busy).put("transparentIgnored", ignored)
    return AvailabilityAnswer(result.toString(), summary)
}

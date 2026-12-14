// spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"
package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.ipc.AlphaCalendarAvailability
import android.Manifest
import android.app.KeyguardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.PowerManager
import android.os.UserManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import java.time.Instant
import java.util.TimeZone
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalendarAvailabilitySourceTest {
    private val app = RuntimeEnvironment.getApplication()
    private val previousZone = TimeZone.getDefault()
    private val window = AlphaCalendarAvailability("2026-03-08T08:00:00.000Z", "2026-03-09T07:00:00.000Z", "America/Los_Angeles")
    private val source = CalendarAvailabilitySource(app)
    private val provider = Provider()

    @Before fun setup() {
        TimeZone.setDefault(TimeZone.getTimeZone(window.timeZone()))
        shadowOf(requireNotNull(app.getSystemService(UserManager::class.java))).apply {
            setUserUnlocked(true)
            setIsSystemUser(true)
            setUserForeground(true)
        }
        shadowOf(requireNotNull(app.getSystemService(KeyguardManager::class.java))).apply {
            setKeyguardLocked(false)
            setIsDeviceLocked(false)
        }
        shadowOf(requireNotNull(app.getSystemService(PowerManager::class.java))).setIsInteractive(true)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
    }

    @After fun restoreZone() {
        TimeZone.setDefault(previousZone)
    }

    private class Provider : ContentProvider() {
        var owner = "private-owner"
        var count = 3
        var duringRead: () -> Unit = {}
        var missing = false
        val reads = mutableListOf<List<String>>()
        val events = mutableListOf<Array<Any>>()

        fun add(
            start: String = "2026-03-08T09:00:00Z",
            end: String = "2026-03-08T10:00:00Z",
            availability: Int = Events.AVAILABILITY_BUSY,
            allDay: Boolean = false,
            status: Int = Events.STATUS_CONFIRMED,
            attendee: Int = CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED,
            calendar: Long = 1,
        ) {
            events += arrayOf<Any>(
                calendar, Instant.parse(start).toEpochMilli(), Instant.parse(end).toEpochMilli(),
                if (allDay) 1 else 0, availability, status, attendee,
            )
        }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?) = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = error("read only")
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("read only")

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
        ): MatrixCursor? {
            val fields = requireNotNull(projection)
            val cursor = MatrixCursor(fields)
            if (uri.pathSegments.first() == "calendars") {
                val single = uri.lastPathSegment?.toLongOrNull()
                for (id in 1L..count.toLong()) {
                    if (single != null && single != id) continue
                    cursor.addRow(fields.map {
                        when (it) {
                            Calendars._ID -> id
                            Calendars.ACCOUNT_NAME -> "private-account"
                            Calendars.ACCOUNT_TYPE -> if (id == 3L) "external" else CalendarContract.ACCOUNT_TYPE_LOCAL
                            Calendars.CALENDAR_DISPLAY_NAME -> "private-label-$id"
                            Calendars.NAME -> "private-name"
                            Calendars.CALENDAR_ACCESS_LEVEL -> Calendars.CAL_ACCESS_FREEBUSY
                            Calendars.OWNER_ACCOUNT -> owner
                            else -> error(it)
                        }
                    })
                }
                return cursor
            }
            val ids = requireNotNull(selectionArgs).toList()
            val where = requireNotNull(selection)
            assertTrue(where.contains(Instances.CALENDAR_ID + " IN (" + ids.joinToString(",") { "?" } + ")"))
            assertTrue(where.contains(Events.DELETED + "=0"))
            assertEquals(
                listOf(Instances.CALENDAR_ID, Instances.BEGIN, Instances.END, Instances.ALL_DAY,
                    Instances.AVAILABILITY, Instances.STATUS, Instances.SELF_ATTENDEE_STATUS),
                fields.toList(),
            )
            reads += ids
            duringRead()
            if (missing) return null
            for (event in events) cursor.addRow(event)
            return cursor
        }
    }

    private fun choices() = requireNotNull(source.calendars())

    @Test fun onlyTheChosenLocalCalendarCanReturnFreeAndNoIdentityLeavesThePhone() {
        val choices = choices()
        assertEquals(3, choices.size)
        assertFalse(choices.last().local)
        assertEquals("private-label-1", choices.first().label)
        assertEquals("private-account", choices.first().account)
        assertNull(source.read(window, emptyList()))
        assertNull(source.read(window, listOf(choices[0], choices[0])))
        assertNull(source.read(window, listOf(choices[1].copy(id = 1))))
        assertNull(requireNotNull(source.read(window, choices)).result)
        assertTrue(provider.reads.isEmpty())
        val answer = requireNotNull(source.read(window, listOf(choices[1])))
        assertEquals(listOf(listOf("2")), provider.reads)
        val result = JSONObject(requireNotNull(answer.result))
        assertEquals(7, result.length())
        assertEquals(1, result.getInt("version"))
        assertEquals("calendar_availability", result.getString("kind"))
        assertEquals(1, result.getInt("calendarCount"))
        assertEquals("free", result.getString("status"))
        assertEquals(0, result.getJSONArray("busy").length())
        assertEquals(0, result.getInt("transparentIgnored"))
        assertFalse(answer.toString().contains("private"))
    }

    @Test fun clipsAndOrdersOnlyPositiveOccupancyOnTheShortCivilDayAndShowsTheExactAnswer() {
        val selected = choices().take(1)
        provider.add("2026-03-09T06:30:00Z", "2026-03-09T08:00:00Z", Events.AVAILABILITY_TENTATIVE)
        provider.add("2026-03-08T00:00:00Z", "2026-03-09T00:00:00Z", allDay = true)
        provider.add("2026-03-08T07:00:00Z", "2026-03-08T09:00:00Z")
        provider.add(availability = Events.AVAILABILITY_FREE)
        provider.add(status = Events.STATUS_CANCELED)
        provider.add(attendee = CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED)
        provider.add(end = "2026-03-08T09:00:00Z")
        provider.add("2026-03-09T07:00:00Z", "2026-03-09T08:00:00Z")
        val answer = requireNotNull(source.read(window, selected))
        provider.events.reverse()
        assertEquals(answer, source.read(window, selected))
        val result = JSONObject(requireNotNull(answer.result))
        val exact = result.getJSONObject("window")
        assertEquals(window.start(), exact.getString("start"))
        assertEquals(window.end(), exact.getString("end"))
        assertEquals(window.timeZone(), exact.getString("timeZone"))
        assertEquals("busy", result.getString("status"))
        assertEquals(1, result.getInt("transparentIgnored"))
        val busy = result.getJSONArray("busy")
        assertEquals(3, busy.length())
        assertEquals(window.start(), busy.getJSONObject(0).getString("start"))
        assertEquals("2026-03-08T09:00:00.000Z", busy.getJSONObject(0).getString("end"))
        assertEquals(4, busy.getJSONObject(1).length())
        assertTrue(busy.getJSONObject(1).getBoolean("allDay"))
        assertEquals(window.start(), busy.getJSONObject(1).getString("start"))
        assertEquals(window.end(), busy.getJSONObject(1).getString("end"))
        assertTrue(busy.getJSONObject(2).getBoolean("tentative"))
        assertEquals(window.end(), busy.getJSONObject(2).getString("end"))
        assertTrue(answer.summary.contains(availabilityRange(window)))
        assertTrue(answer.summary.contains("2026-03-08 01:00 -08:00"))
        assertTrue(answer.summary.contains("2026-03-08 23:30 -07:00"))
        assertTrue(answer.summary.contains("All day"))
        assertTrue(answer.summary.contains("Tentative"))
        assertTrue(answer.summary.contains("Transparent events ignored · 1"))
        assertFalse(answer.toString().contains("private"))
    }

    @Test fun rechecksPrivateIdentitiesAndRejectsAProviderReturningEvenACancelledUnselectedRow() {
        var selected = choices().take(1)
        provider.owner = "replacement"
        assertNull(source.read(window, selected))
        assertTrue(provider.reads.isEmpty())
        selected = choices().take(1)
        provider.duringRead = { provider.owner = "changed again" }
        assertNull(source.read(window, selected))
        provider.duringRead = {}
        selected = choices().take(1)
        provider.add(calendar = 2, status = Events.STATUS_CANCELED)
        assertNull(source.read(window, selected))
        assertEquals(listOf(listOf("1"), listOf("1")), provider.reads)
    }

    @Test fun missingMalformedOverflowAndStaleAccessNeverAnnounceFree() {
        val chosen = choices().take(1)
        provider.missing = true
        assertNull(source.read(window, chosen))
        provider.missing = false
        provider.add(allDay = true)
        assertNull(source.read(window, chosen))
        provider.events.clear()
        repeat(201) { provider.add(availability = Events.AVAILABILITY_FREE) }
        assertNull(source.read(window, chosen))
        provider.events.clear()
        provider.duringRead = { shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR) }
        assertNull(source.read(window, chosen))
        assertNull(source.calendars())
    }

    @Test fun refusalOfTooManyChoicesZoneChangeAndRetirementAreTerminalForThisRead() {
        provider.count = 18
        val offered = choices()
        assertNull(source.read(window, offered.filter { it.local }))
        val selected = offered.take(1)
        assertNull(source.read(AlphaCalendarAvailability(window.start(), window.end(), "UTC"), selected))
        assertTrue(provider.reads.isEmpty())
        provider.duringRead = source::retire
        assertNull(source.read(window, selected))
        assertNull(source.read(window, selected))
        assertNull(source.calendars())
        assertEquals(1, provider.reads.size)
    }
}

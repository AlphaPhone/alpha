// spec/app/calendar/writing.md, "An existing event whose timing cannot be shown as a wall-clock span keeps its original time"
package ai.alphacompute.nativeapp.calendar

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalendarSystemProviderTest {
    private class OneEvent(var event: Map<String, Any?>?) : ContentProvider() {
        private val calendar = mapOf<String, Any?>(
            Calendars._ID to 1L, Calendars.CALENDAR_DISPLAY_NAME to "Personal", Calendars.ACCOUNT_NAME to "owner",
            Calendars.ACCOUNT_TYPE to CalendarContract.ACCOUNT_TYPE_LOCAL, Calendars.IS_PRIMARY to 1L,
            Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_OWNER.toLong(),
        )

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?) = error("no insert")

        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            event = requireNotNull(event) + requireNotNull(values).valueSet().associate { it.key to it.value }
            return 1
        }

        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            event = null
            return 1
        }

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val live = event?.takeIf { row ->
                selection?.contains("dtend=?") != true ||
                    (args?.get(3) == row[Events.DTEND].toString() && args[5] == row[Events.TITLE])
            }
            val row = when (uri.pathSegments.first()) {
                "calendars" -> calendar
                "events" -> live
                "instances" -> live?.let {
                    calendar + it + mapOf(
                        Instances.EVENT_ID to it[Events._ID], Instances.BEGIN to it[Events.DTSTART], Instances.END to it[Events.DTEND],
                    )
                }
                else -> null
            }
            val fields = projection ?: arrayOf(Events._ID)
            return MatrixCursor(fields).apply { if (row != null) addRow(fields.map { row[it] }) }
        }
    }

    @Test fun anUntitledZeroLengthEventIsTitledByItsOwnerKeepsItsEndAndCanBeDeleted() = runTest {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        val start = Instant.parse("2026-12-08T09:00:00Z").toEpochMilli()
        val phone = OneEvent(mapOf(
            Events._ID to 7L, Events.CALENDAR_ID to 1L, Events.TITLE to "", Events.DTSTART to start, Events.DTEND to start,
            Events.ALL_DAY to 0L, Events.DELETED to 0L,
        ))
        phone.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, phone)
        val store = CalendarStore(
            AndroidCalendarSystemProvider(app), zoneProvider = { ZoneOffset.UTC }, todayProvider = { LocalDate.of(2026, 12, 8) },
        )
        store.refreshLocalCalendar()

        val visit = requireNotNull(store.openEditEventDraft(store.uiState.value.events.single().id))
        assertTrue(store.updateDraftField(visit, CalendarDraftField.LOCATION, "Room A"))
        assertNull(store.saveDraft(visit))
        assertEquals("", phone.event?.get(Events.TITLE))
        assertTrue(store.updateDraftField(visit, CalendarDraftField.TITLE, "Check in"))
        assertNotNull(store.saveDraft(visit))
        assertEquals(
            listOf("Check in", "Room A", start, start),
            listOf(Events.TITLE, Events.EVENT_LOCATION, Events.DTSTART, Events.DTEND).map { phone.event?.get(it) },
        )

        val saved = store.uiState.value.events.single()
        assertTrue(store.requestDeleteEvent(saved.id))
        assertTrue(store.confirmDeleteEvent(saved.id))
        assertNull(phone.event)
    }
}

// spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.CalendarAccess;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.PhoneCalendar;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.CalendarContract;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaCalendarPhoneReadsTest {
    private static final ZoneId PACIFIC = ZoneId.of("America/Los_Angeles");
    private static final int READ = CalendarContract.Calendars.CAL_ACCESS_READ;
    private static final int BUSY = CalendarContract.Calendars.CAL_ACCESS_FREEBUSY;
    private final List<Object[]> rows = new ArrayList<>();
    private CalendarAccess permission = CalendarAccess.AVAILABLE;
    private boolean retire;
    private int queries;
    private PhoneCalendar calendar;

    @Before public void setup() {
        calendar = new PhoneCalendar(RuntimeEnvironment.getApplication().getContentResolver(), () -> permission);
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String sort) {
                queries++;
                assertEquals(CalendarContract.Instances.VISIBLE + "=1", where);
                var result = new MatrixCursor(projection);
                for (var row : rows) result.addRow(row);
                if (retire) permission = CalendarAccess.UNAVAILABLE;
                return result;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new AssertionError(); }
            @Override public int delete(Uri uri, String where, String[] args) { throw new AssertionError(); }
            @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new AssertionError(); }
        });
    }

    private void row(int visible, int access, String from, String to, int allDay, String title) {
        rows.add(new Object[] {visible, access, Instant.parse(from).toEpochMilli(), Instant.parse(to).toEpochMilli(), allDay, title});
    }

    @Test public void dayUsesLocalDatesAcrossDstAndOnlySharesVisibleTitles() {
        row(1, READ, "2026-03-07T00:00:00Z", "2026-03-08T00:00:00Z", 1, "Previous");
        row(1, READ, "2026-03-08T07:00:00Z", "2026-03-08T08:00:00Z", 0, "Ended");
        row(1, READ, "2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z", 1, "Tomorrow");
        row(1, READ, "2026-03-09T07:00:00Z", "2026-03-09T07:00:00Z", 0, "Next day");
        row(0, READ, "2026-03-08T10:00:00Z", "2026-03-08T11:00:00Z", 0, "Hidden");
        row(1, 0, "2026-03-08T11:00:00Z", "2026-03-08T12:00:00Z", 0, "No access");
        row(1, BUSY, "2026-03-08T12:00:00Z", "2026-03-08T13:00:00Z", 0, "Private");
        row(1, READ, "2026-03-08T00:00:00Z", "2026-03-09T00:00:00Z", 1, "Sunday");
        row(1, READ, "2026-03-08T08:00:00Z", "2026-03-08T08:00:00Z", 0, "Start");
        var day = calendar.day("2026-03-08", 1, PACIFIC);
        assertEquals("read", day.status());
        assertFalse(day.complete());
        assertEquals(List.of("Start", "Sunday", "Busy"), day.events().stream().map(event -> event.title()).toList());
        assertEquals("2026-03-08T08:00:00.000Z", day.events().get(1).startIso());
        assertEquals("2026-03-09T07:00:00.000Z", day.events().get(1).endIso());
    }

    @Test public void nextOrdersCivilMidnightButRetainsUtcAllDayDates() {
        row(1, READ, "2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z", 1, "Monday");
        row(1, READ, "2026-03-09T05:00:00Z", "2026-03-09T06:00:00Z", 0, "Later");
        row(1, BUSY, "2026-03-09T05:00:00Z", "2026-03-09T05:30:00Z", 0, "Private");
        var evening = calendar.next(Instant.parse("2026-03-09T04:00:00Z"), PACIFIC);
        assertEquals("Busy", evening.event().title());
        assertEquals("upcoming", evening.event().timing());
        assertFalse(evening.event().allDay());
        var during = calendar.next(Instant.parse("2026-03-09T05:15:00Z"), PACIFIC);
        assertEquals("Monday", during.event().title());
        assertEquals("upcoming", during.event().timing());
        assertEquals("2026-03-09T00:00:00.000Z", during.event().startIso());
        var morning = calendar.next(Instant.parse("2026-03-09T08:00:00Z"), PACIFIC);
        assertEquals("ongoing", morning.event().timing());
        assertTrue(morning.event().allDay());
    }

    @Test public void permissionAndVisitLossNeverBecomeAnEmptySchedule() {
        var now = Instant.parse("2026-03-08T12:00:00Z");
        permission = CalendarAccess.NEEDS_PERMISSION;
        var denied = calendar.day("2026-03-08", 1, PACIFIC);
        assertEquals("permission-required", denied.status());
        assertFalse(denied.complete());
        assertTrue(denied.events().isEmpty());
        assertFalse(calendar.next(now, PACIFIC).available());
        permission = CalendarAccess.UNAVAILABLE;
        assertNull(calendar.day("2026-03-08", 1, PACIFIC));
        assertFalse(calendar.next(now, PACIFIC).available());
        assertEquals(0, queries);
        row(1, READ, "2026-03-08T13:00:00Z", "2026-03-08T14:00:00Z", 0, "Previous owner");
        permission = CalendarAccess.AVAILABLE;
        retire = true;
        assertNull(calendar.day("2026-03-08", 1, PACIFIC));
        permission = CalendarAccess.AVAILABLE;
        assertFalse(calendar.next(now, PACIFIC).available());
        assertEquals(2, queries);
    }

    @Test public void nextRefusesPartialAndMalformedReadsButCanConfirmNone() {
        var now = Instant.parse("2026-03-08T12:00:00Z");
        var empty = calendar.next(now, PACIFIC);
        assertTrue(empty.available());
        assertNull(empty.event());
        row(1, READ, "2026-03-08T15:00:00Z", "2026-03-08T14:00:00Z", 0, "Invalid");
        assertFalse(calendar.next(now, PACIFIC).available());
        assertNull(calendar.day("2026-03-08", 1, PACIFIC));
        rows.clear();
        for (int i = 0; i < 2_001; i++) {
            row(1, READ, "2026-03-08T13:00:00Z", "2026-03-08T14:00:00Z", 0, "Meeting");
        }
        assertFalse(calendar.next(now, PACIFIC).available());
        var day = calendar.day("2026-03-08", 1, PACIFIC);
        assertEquals(200, day.events().size());
        assertFalse(day.complete());
    }
}

// spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.CalendarAccess;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.PhoneCalendar;
import ai.eliza.os.agent.AgentChannel;
import android.Manifest;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.Telephony;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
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
    private AgentChannel.Response answer;
    private Uri requested;
    private boolean retireDuringFeed;

    @Before public void setup() {
        calendar = new PhoneCalendar(RuntimeEnvironment.getApplication().getContentResolver(), () -> permission,
            (method, path, body, headers) -> {
                assertEquals("GET", method);
                assertNull(body);
                assertTrue(headers.isEmpty());
                requested = Uri.parse(path);
                if (retireDuringFeed) permission = CalendarAccess.UNAVAILABLE;
                return CompletableFuture.completedFuture(answer);
            });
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

    private interface Rows { void fill(MatrixCursor cursor, Uri uri, String where); }

    private static void provider(String authority, Rows rows, List<Uri> deleted) {
        ShadowContentResolver.registerProviderInternal(authority, new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String sort) {
                var result = new MatrixCursor(projection);
                rows.fill(result, uri, where);
                return result;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new AssertionError(); }
            @Override public int delete(Uri uri, String where, String[] args) { deleted.add(uri); return 1; }
            @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new AssertionError(); }
        });
    }

    // spec/app/messages/index.md, "The agent reads only the recent texts the owner asked about, and changes nothing"
    @Test public void recentTextsNameTheirSenderReadOldestFirstAndSayWhenThePhoneHoldsMore() {
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS);
        provider(ContactsContract.AUTHORITY, (cursor, uri, where) -> {
            if (uri.getLastPathSegment().equals("+14155550100")) cursor.addRow(new Object[] {"Alex Rivera"});
        }, new ArrayList<>());
        long now = Instant.parse("2026-12-09T18:00:00Z").toEpochMilli();
        int[] older = {0};
        provider(Telephony.Sms.CONTENT_URI.getAuthority(), (cursor, uri, where) -> {
            cursor.addRow(new Object[] {"+14155550100", "Second", now - 1_000, 1, 1});
            cursor.addRow(new Object[] {"+14155550100", "First", now - 2_000, 1, 1});
            cursor.addRow(new Object[] {"+14155550199", "Hello", now - 3_000, 1, 1});
            for (int i = 0; i < older[0]; i++) cursor.addRow(new Object[] {"+14155550199", "Old", now - 4_000, 1, 1});
        }, new ArrayList<>());
        var read = AlphaHeadlessDeviceActionClient.readAndroidRecentMessages(app, "today", false, null, Instant.ofEpochMilli(now), PACIFIC);
        assertEquals("Alex Rivera", read.conversations().get(0).participant());
        assertEquals(List.of("First", "Second"), read.conversations().get(0).texts().stream().map(text -> text.body()).toList());
        assertEquals("4155550199", read.conversations().get(1).participant().replaceAll("^\\+1|\\D", ""));
        assertFalse(read.more());
        older[0] = 2_000;
        assertTrue(AlphaHeadlessDeviceActionClient.readAndroidRecentMessages(app, "today", false, null, Instant.ofEpochMilli(now), PACIFIC).more());
    }

    // spec/app/messages/index.md, "The agent reads only the recent texts the owner asked about, and changes nothing"
    @Test public void aNamedPersonsTextsAreReadOnlyForTheirOneNumberHoweverItIsSpelled() {
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS);
        var numbers = new ArrayList<>(List.of("07911 123456", "+44 7911 123456"));
        provider(ContactsContract.AUTHORITY, (cursor, uri, where) -> {
            for (var number : numbers) cursor.newRow().add(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, 5L)
                .add(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, "Иван").add(ContactsContract.CommonDataKinds.Phone.NUMBER, number);
        }, new ArrayList<>());
        var now = Instant.parse("2026-12-09T18:00:00Z");
        provider(Telephony.Sms.CONTENT_URI.getAuthority(), (cursor, uri, where) -> {
            cursor.addRow(new Object[] {"+447911123456", "From Ivan", now.toEpochMilli() - 1_000, 1, 1});
            cursor.addRow(new Object[] {"+447911123457", "From another", now.toEpochMilli() - 2_000, 1, 1});
        }, new ArrayList<>());
        var read = AlphaHeadlessDeviceActionClient.readAndroidRecentMessages(app, "today", false, "иван", now, PACIFIC);
        assertEquals("read", read.status());
        assertEquals(List.of("From Ivan"), read.conversations().stream().flatMap(one -> one.texts().stream()).map(text -> text.body()).toList());
        numbers.add("020 7946 0000");
        assertEquals("ambiguous",
            AlphaHeadlessDeviceActionClient.readAndroidRecentMessages(app, "today", false, "Иван", now, PACIFIC).status());
    }

    // spec/app/contacts/agent.md, "A change is shown line by line, and a removed value never reads as kept"
    @Test public void aContactChangeRemovesTheNumberAsThePhoneStoredItAndNothingIsSavedWhenNoneMatches() {
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS);
        var deleted = new ArrayList<Uri>();
        String[] number = {"(415) 555-0100"};
        provider(ContactsContract.AUTHORITY, (cursor, uri, where) -> {
            if (uri.equals(ContactsContract.Data.CONTENT_URI)) {
                cursor.addRow(new Object[] {71L, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, number[0]});
            } else if (where != null) {
                cursor.addRow(new Object[] {50L, "Uncle Sam Jones"});
            } else {
                for (long id = 100; id < 2_200; id++) cursor.newRow().add(ContactsContract.Contacts._ID, id)
                    .add(ContactsContract.Contacts.DISPLAY_NAME, "Person " + id);
                cursor.newRow().add(ContactsContract.Contacts._ID, 5L).add(ContactsContract.Contacts.DISPLAY_NAME, "Uncle Sam Jones");
                cursor.newRow().add(ContactsContract.Contacts._ID, 6L).add(ContactsContract.Contacts.DISPLAY_NAME, "Möller");
                cursor.newRow().add(ContactsContract.Contacts._ID, 7L).add(ContactsContract.Contacts.DISPLAY_NAME, "Иван Smith");
            }
        }, deleted);
        assertNull(AlphaHeadlessDeviceActionClient.findAndroidContact(app, "Müller"));
        assertNull(AlphaHeadlessDeviceActionClient.findAndroidContact(app, "Пётр Smith"));
        assertEquals(6L, AlphaHeadlessDeviceActionClient.findAndroidContact(app, "Mo\u0308ller").saved().contactId());
        var contact = AlphaHeadlessDeviceActionClient.findAndroidContact(app, "Uncle Sam Jones").saved();
        assertEquals(5L, contact.contactId());
        assertEquals(AlphaHeadlessDeviceActionClient.ContactWriteStatus.UNCHANGED,
            AlphaHeadlessDeviceActionClient.updateAndroidContact(app, removing("4155550199"), contact));
        assertEquals(AlphaHeadlessDeviceActionClient.ContactWriteStatus.SAVED,
            AlphaHeadlessDeviceActionClient.updateAndroidContact(app, removing("4155550100"), contact));
        var removed = List.of(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, 71L));
        assertEquals(removed, deleted);
        number[0] = "(415) 555-0111";
        assertEquals(AlphaHeadlessDeviceActionClient.ContactWriteStatus.UNAVAILABLE,
            AlphaHeadlessDeviceActionClient.deleteAndroidContact(app, contact));
        assertEquals(removed, deleted);
    }

    private static AlphaHeadlessDeviceActionClient.ContactUpdateOperation removing(String phone) {
        return new AlphaHeadlessDeviceActionClient.ContactUpdateOperation(
            "Uncle Sam Jones", null, null, null, null, null, List.of(phone), null);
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

    private static AgentChannel.Response feed(int status, String json) {
        return new AgentChannel.Response(status, json.getBytes(StandardCharsets.UTF_8));
    }

    private static String window(String state, String events) {
        return """
            {"calendarId":"all","state":"%s","timeMin":"2026-03-08T08:00:00.000Z",
             "timeMax":"2026-03-09T07:00:00.000Z","events":[%s]}
            """.formatted(state, events);
    }

    private static final String CALL = """
        {"id":"g1","provider":"google","title":"Standup","startAt":"2026-03-08T03:00:00-07:00",
         "endAt":"2026-03-08T03:30:00-07:00","isAllDay":false,"description":"Private notes",
         "location":"Private address","attendees":[{"email":"private@example.test"}]}
        """;

    @Test public void exactDayFeedMergesByTimeAndProjectsOnlyTitlesAndTimesAcrossDst() {
        row(1, READ, "2026-03-08T09:00:00Z", "2026-03-08T09:30:00Z", 0, "Phone");
        answer = feed(200, window("complete", CALL + """
            ,{"title":"Sunday","startAt":"2026-03-08T00:00:00Z","endAt":"2026-03-09T00:00:00Z","isAllDay":true}
            ,{"title":"Tomorrow","startAt":"2026-03-09","endAt":"2026-03-10","isAllDay":true}
            ,{"title":"Ended","startAt":"2026-03-08T06:00:00Z","endAt":"2026-03-08T08:00:00Z","isAllDay":false}
            """));
        var day = calendar.day("2026-03-08", 1, PACIFIC);
        assertEquals("/api/calendar/feed", requested.getPath());
        assertEquals("America/Los_Angeles", requested.getQueryParameter("timeZone"));
        assertEquals("2026-03-08T08:00:00.000Z", requested.getQueryParameter("timeMin"));
        assertEquals("2026-03-09T07:00:00.000Z", requested.getQueryParameter("timeMax"));
        assertTrue(day.complete());
        assertEquals(List.of("Sunday", "Phone", "Standup"), day.events().stream().map(event -> event.title()).toList());
        assertEquals("2026-03-08T08:00:00.000Z", day.events().get(0).startIso());
        assertEquals("2026-03-09T07:00:00.000Z", day.events().get(0).endIso());
        assertTrue(day.events().get(0).allDay());
        assertEquals("2026-03-08T10:00:00.000Z", day.events().get(2).startIso());
        assertFalse(day.toString().contains("Private"));
        assertFalse(day.toString().contains("example.test"));
    }

    @Test public void onlyAnExactFeedOrExplicitNoAccountCanCompleteThePhoneDay() {
        row(1, READ, "2026-03-08T12:00:00Z", "2026-03-08T12:30:00Z", 0, "Phone");
        answer = feed(200, window("partial", CALL));
        var partial = calendar.day("2026-03-08", 1, PACIFIC);
        assertFalse(partial.complete());
        assertEquals(2, partial.events().size());
        for (var failed : List.of(
            feed(200, window("complete", CALL).replace("08:00:00.000Z", "08:00:01.000Z")),
            feed(200, window("complete", CALL + ",{}")), feed(200, window("unavailable", "")),
            feed(409, "{\"code\":\"CALENDAR_UNAVAILABLE\"}"), feed(503, "{}")
        )) {
            answer = failed;
            var day = calendar.day("2026-03-08", 1, PACIFIC);
            assertFalse(day.complete());
            assertEquals(List.of("Phone"), day.events().stream().map(event -> event.title()).toList());
        }
        answer = feed(409, "{\"code\":\"CALENDAR_NO_ACCOUNT\",\"error\":\"No calendar account is active.\"}");
        assertTrue(calendar.day("2026-03-08", 1, PACIFIC).complete());
        for (int i = 0; i < 2_000; i++) row(0, READ, "2026-03-08T14:00:00Z", "2026-03-08T15:00:00Z", 0, "Hidden");
        assertFalse(calendar.day("2026-03-08", 1, PACIFIC).complete());
    }

    @Test public void earlierConnectedEventWinsTheCombinedLimitAndVisitLossDiscardsBothSources() {
        for (int i = 0; i < 200; i++) row(1, READ, "2026-03-08T14:00:00Z", "2026-03-08T15:00:00Z", 0, "Phone");
        answer = feed(200, window("complete", CALL));
        var day = calendar.day("2026-03-08", 1, PACIFIC);
        assertFalse(day.complete());
        assertEquals(200, day.events().size());
        assertEquals("Standup", day.events().get(0).title());
        retireDuringFeed = true;
        assertNull(calendar.day("2026-03-08", 1, PACIFIC));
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
        assertNull(requested);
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
        assertNull(requested);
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

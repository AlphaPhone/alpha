package ai.alphacompute.alphaphone.headless;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync.Agenda;
import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync.MessageCount;
import ai.alphacompute.alphaphone.widget.AlphaBriefWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaClockWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider.Source;
import ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaMailWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaWidgetTheme;
import ai.eliza.os.agent.AgentService;
import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.Telephony;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaHeadlessBridgeTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE).edit().clear().commit();
    }

    // spec/app/assistant/context.md, "A turn uses an authorized position already in hand or goes without it, even during a permission check or a read"
    @Test
    public void locationDoesNotQueueBehindAStalledProviderOrCrossTurns() throws Exception {
        long now = System.currentTimeMillis();
        var fix = new AlphaHeadlessLocationProvider.LocationFix(37.7749, -122.4194, 12.4f, now, "gps", true);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var fine = new AtomicBoolean(true);
        var pending = new StubLocationEnv(true, true, false, now, List.of(fix)) {
            @Override public boolean hasFineLocationPermission() { return fine.get(); }
            @Override public List<AlphaHeadlessLocationProvider.LocationFix> readKnownFixes() {
                started.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Turn stalled on location");
                } catch (InterruptedException stop) {
                    throw new AssertionError(stop);
                }
                return super.readKnownFixes();
            }
        };
        var ready = new StubLocationEnv(true, true, false, now, List.of(fix));
        var first = AlphaHeadlessLocationProvider.request(pending);
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertFalse(first.isDone());
            assertNull(first.getNow(null));
            var next = AlphaHeadlessLocationProvider.request(ready);
            assertTrue(next.isDone());
            assertNull(next.getNow(fix));
            fine.set(false);
        } finally {
            release.countDown();
        }
        assertNull(first.get(5, TimeUnit.SECONDS));
        assertEquals(fix, AlphaHeadlessLocationProvider.request(ready).get(5, TimeUnit.SECONDS));
    }

    @Test
    public void locationProviderIsFailClosedOnPermissionLockAndStaleness() {
        long now = Instant.parse("2026-12-08T18:00:00Z").toEpochMilli();
        AlphaHeadlessLocationProvider.LocationFix freshFix = new AlphaHeadlessLocationProvider.LocationFix(
            37.7749, -122.4194, 12.4f, now - 60_000L, "gps", true
        );
        AlphaHeadlessLocationProvider.LocationFix staleFix = new AlphaHeadlessLocationProvider.LocationFix(
            37.7749, -122.4194, 10.0f, now - AlphaHeadlessLocationProvider.MAX_FIX_AGE_MS - 1_000L, "gps", true
        );

        AlphaHeadlessLocationProvider.Environment deniedEnv = new StubLocationEnv(false, false, false, now, List.of(freshFix));
        assertNull(AlphaHeadlessLocationProvider.readCurrentLocation(deniedEnv));
        JSONObject deniedMeta = AlphaHeadlessLocationProvider.buildTurnContextMetadata(deniedEnv, true);
        assertEquals("America/Los_Angeles", deniedMeta.optString("timezone"));
        assertEquals("2026-12-08", deniedMeta.optString("day"));
        assertFalse(deniedMeta.has("location"));

        AlphaHeadlessLocationProvider.Environment lockedEnv = new StubLocationEnv(true, true, true, now, List.of(freshFix));
        assertNull(AlphaHeadlessLocationProvider.readCurrentLocation(lockedEnv));

        AlphaHeadlessLocationProvider.Environment staleEnv = new StubLocationEnv(true, true, false, now, List.of(staleFix));
        assertNull(AlphaHeadlessLocationProvider.readCurrentLocation(staleEnv));

        AlphaHeadlessLocationProvider.Environment okEnv = new StubLocationEnv(true, true, false, now, List.of(staleFix, freshFix));
        JSONObject okMeta = AlphaHeadlessLocationProvider.buildTurnContextMetadata(okEnv, true);
        assertTrue(okMeta.has("location"));
        JSONObject loc = okMeta.optJSONObject("location");
        assertNotNull(loc);
        assertEquals(37.7749, loc.optDouble("latitude"), 0.0001);
        assertEquals(-122.4194, loc.optDouble("longitude"), 0.0001);
        assertEquals("fine", loc.optString("precision"));
        assertEquals("gps", loc.optString("source"));

        AlphaHeadlessLocationProvider.Environment coarseEnv = new StubLocationEnv(false, true, false, now, List.of(freshFix));
        JSONObject coarseLoc = AlphaHeadlessLocationProvider.readLocationJson(coarseEnv);
        assertNotNull(coarseLoc);
        assertEquals("coarse", coarseLoc.optString("precision"));
    }

    // spec/app/home/cards.md, "Story: See my running timer first"
    @Test
    public void clockWidgetShowsFirstRunningOrRingingTimerAndSkipsPausedTimers() {
        var body = new AtomicReference<>("""
            {"timers":[
                {"status":"paused","running":true,"label":"Paused"},
                {"status":"ringing","label":"Tea","remainingMs":0,"endAtMs":null},
                {"status":"running","label":"Soup","remainingMs":60000}
            ]}
            """);
        var sync = new AlphaHeadlessWidgetSync(
            app, (method, path, data, headers) -> ok(body.get()), () -> true, () -> new MessageCount(0, 0), () -> 1000L
        );
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertTrue(sync.syncOnce(provider -> provider == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("Time's up", prefs.getString("clock_active_summary", null));
        assertEquals("Tea", prefs.getString("clock_active_detail", null));

        body.set("""
            {"timers":[
                {"running":true,"label":"Soup","remainingMs":4501,"endAtMs":2500},
                {"status":"ringing","label":"Tea"}
            ]}
            """);
        assertTrue(sync.syncOnce(provider -> provider == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("2s left", prefs.getString("clock_active_summary", null));
        assertEquals("Soup", prefs.getString("clock_active_detail", null));

        body.set("""
            {"timers":[{"status":"paused","running":true,"label":"Soup"}]}
            """);
        assertTrue(sync.syncOnce(provider -> provider == AlphaClockWidgetProvider.class).clockUpdated());
        assertNull(prefs.getString("clock_active_summary", null));
        assertNull(prefs.getString("clock_active_detail", null));
    }

    // spec/app/home/cards.md, "Story: See my running timer first"
    @Test
    public void singleLineClockWidgetLeadsWithTimeEvenWhenTheTimerNameWillBeEllipsized() {
        String label = "A".repeat(200);
        String timers = """
            {"timers":[{"label":"%s","status":"running","endAtMs":21000,"remainingMs":20000}]}
            """.formatted(label);
        var now = new java.util.concurrent.atomic.AtomicLong(1000L);
        var sync = new AlphaHeadlessWidgetSync(
            app, (method, path, data, headers) -> ok(timers), () -> true, () -> new MessageCount(0, 0), now::get
        );
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertTrue(sync.syncOnce(provider -> provider == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("20s left", prefs.getString("clock_active_summary", null));
        assertEquals("A".repeat(AlphaWidgetTheme.MAX_DETAIL_CHARS), prefs.getString("clock_active_detail", null));
        now.set(21000L);
        assertTrue(sync.syncOnce(provider -> provider == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("Time's up", prefs.getString("clock_active_summary", null));
        assertEquals("A".repeat(AlphaWidgetTheme.MAX_DETAIL_CHARS), prefs.getString("clock_active_detail", null));
    }

    // spec/app/home/cards.md, "Story: See my running timer first"
    @Test
    public void timerChangeRetiresAnEarlierReadEvenWhenTheNextReadFails() {
        long epoch = AgentService.channel().policy().servingEpoch();
        var duringRead = new AtomicReference<Runnable>();
        var timers = new AtomicReference<>("""
            {"timers":[{"status":"running","label":"Tea","remainingMs":3000}]}
            """);
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            if (!path.equals("/api/alpha/clock")) throw new AssertionError(path);
            String snapshot = timers.get();
            var change = duringRead.getAndSet(null);
            if (change != null) change.run();
            return snapshot == null ? CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(503, "")) : ok(snapshot);
        }, () -> true, () -> new MessageCount(0, 0), () -> 1000L);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertTrue(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        sync.timerChanged(epoch + 1);
        assertEquals("Tea", prefs.getString("clock_active_detail", null));
        duringRead.set(() -> {
            timers.set(null);
            sync.timerChanged(epoch);
        });
        assertFalse(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        assertFalse(prefs.contains("clock_active_detail"));
        assertFalse(prefs.contains("clock_active_summary"));
        assertTrue(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("Timers unavailable", prefs.getString("clock_active_summary", null));
        assertFalse(prefs.contains("clock_active_detail"));
        sync.localTimeChanged();
        assertEquals("Timers unavailable", prefs.getString("clock_active_summary", null));
        timers.set("{\"timers\":[]}");
        duringRead.set(() -> sync.timerChanged(epoch));
        assertFalse(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("Timers unavailable", prefs.getString("clock_active_summary", null));
        assertFalse(prefs.contains("clock_active_detail"));
        assertTrue(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        assertFalse(prefs.contains("clock_active_summary"));
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    @Test
    public void completingAReminderRetiresBothTitlesAndRejectsAlreadyStartedReads() {
        var day = LocalDate.of(2026, 12, 8);
        var zone = ZoneId.systemDefault();
        long now = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
        String feed = AlphaHeadlessWidgetSync.calendarFeed(day, zone);
        long epoch = AgentService.channel().policy().servingEpoch();
        var reminders = new AtomicReference<>("""
            {"items":[{"title":"Pick up parcel","completed":false}]}
            """);
        var duringRead = new AtomicReference<Runnable>();
        var requests = new ArrayList<String>();
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            requests.add(path);
            if (path.equals(feed)) return ok("{\"events\":[]}");
            if (path.equals("/api/notes/state")) return ok("{\"success\":true,\"data\":{\"notes\":[]}}");
            if (!path.equals("/api/alpha/reminders")) throw new AssertionError(path);
            String snapshot = reminders.get();
            var change = duringRead.getAndSet(null);
            if (change != null) change.run();
            return ok(snapshot);
        }, () -> true, () -> { throw new AssertionError(); }, () -> now);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        AlphaClockWidgetProvider.updateSummary(app, "Time's up", "Tea");
        sync.syncOnce(Agenda.BOTH::includes);
        sync.agendaChanged(Agenda.BOTH, epoch + 1);
        assertEquals("Pick up parcel", prefs.getString("day_summary_title", null));
        assertEquals("Pick up parcel", prefs.getString("brief_summary_headline", null));
        duringRead.set(() -> {
            reminders.set("{\"items\":[{\"title\":\"Pick up parcel\",\"completed\":true}]}");
            sync.agendaChanged(Agenda.BOTH, epoch);
        });
        var stale = sync.syncOnce(Agenda.BOTH::includes);
        assertFalse(stale.dayUpdated());
        assertFalse(stale.briefUpdated());
        assertFalse(prefs.contains("day_summary_title"));
        assertFalse(prefs.contains("day_summary_subtitle"));
        assertFalse(prefs.contains("brief_summary_headline"));
        assertFalse(prefs.contains("brief_summary_detail"));
        assertFalse(prefs.contains("brief_summary_status"));
        assertEquals("Tea", prefs.getString("clock_active_detail", null));
        requests.clear();
        var fresh = sync.syncOnce(Agenda.BOTH::includes);
        assertTrue(fresh.dayUpdated());
        assertTrue(fresh.briefUpdated());
        assertEquals(List.of(feed, "/api/alpha/reminders", "/api/notes/state"), requests);
        assertEquals("Clear schedule today", prefs.getString("day_summary_title", null));
        assertEquals("All caught up on notes and reminders", prefs.getString("brief_summary_detail", null));
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    @Test
    public void noteAndEventEditsRetireOnlyTheirOwnSummaryAndDoNotReadOtherSources() {
        var day = LocalDate.of(2026, 12, 8);
        var zone = ZoneId.systemDefault();
        long now = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
        String feed = AlphaHeadlessWidgetSync.calendarFeed(day, zone);
        long epoch = AgentService.channel().policy().servingEpoch();
        var duringRead = new AtomicReference<Runnable>();
        var requests = new ArrayList<String>();
        var notes = new AtomicReference<>("""
            {"success":true,"data":{"revision":7,"notes":[{"title":"Private note"}]}}
            """);
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            requests.add(path);
            if (path.equals(feed)) return ok("{\"events\":[]}");
            if (path.equals("/api/alpha/reminders")) return ok("{\"items\":[]}");
            if (!path.equals("/api/notes/state")) throw new AssertionError(path);
            String snapshot = notes.get();
            var change = duringRead.getAndSet(null);
            if (change != null) change.run();
            return ok(snapshot);
        }, () -> true, () -> null, () -> now);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        sync.syncOnce(Agenda.BRIEF::includes);
        assertEquals(List.of("/api/alpha/reminders", "/api/notes/state"), requests);
        assertEquals("Private note", prefs.getString("brief_summary_headline", null));
        duringRead.set(() -> {
            notes.set("{\"success\":true,\"data\":{\"revision\":8,\"notes\":[]}}");
            sync.agendaChanged(Agenda.BRIEF, epoch);
        });
        var afterDelete = sync.syncOnce(Agenda.BOTH::includes);
        assertTrue(afterDelete.dayUpdated());
        assertFalse(afterDelete.briefUpdated());
        assertFalse(prefs.contains("brief_summary_headline"));
        assertEquals("Clear schedule today", prefs.getString("day_summary_title", null));
        duringRead.set(() -> sync.agendaChanged(Agenda.DAY, epoch));
        var afterEvent = sync.syncOnce(Agenda.BOTH::includes);
        assertFalse(afterEvent.dayUpdated());
        assertTrue(afterEvent.briefUpdated());
        assertEquals("Your daily brief", prefs.getString("brief_summary_headline", null));
        assertFalse(prefs.contains("day_summary_title"));
        requests.clear();
        sync.syncOnce(Agenda.DAY::includes);
        assertEquals(List.of(feed, "/api/alpha/reminders"), requests);
    }

    // spec/app/home/cards.md, "Story: Open my day from a card"
    @Test
    public void localTimeChangeRetiresBothOldReadsWithoutClearingOtherSummaries() {
        var duringRead = new AtomicReference<Runnable>();
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            if (path.startsWith("/api/lifeops/calendar/feed?timeMin=") && path.contains("&timeMax=")
                && path.contains("&timeZone=")) return ok("{\"state\":\"complete\",\"events\":[]}");
            if (path.equals("/api/alpha/reminders")) return ok("{\"items\":[]}");
            if (!path.equals("/api/alpha/clock")) throw new AssertionError(path);
            var change = duringRead.getAndSet(null);
            if (change != null) change.run();
            return ok("{\"timers\":[{\"status\":\"ringing\",\"label\":\"Tea\"}]}");
        }, () -> true, () -> new MessageCount(0, 0), System::currentTimeMillis);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        AlphaCommsWidgetProvider.updateSummary(app, "Other", null);
        AlphaDayWidgetProvider.updateSummary(app, "Previous", "Tomorrow");
        AlphaClockWidgetProvider.updateSummary(app, "1m left", "Previous");
        duringRead.set(sync::localTimeChanged);
        var result = sync.syncOnce(p -> p == AlphaDayWidgetProvider.class || p == AlphaClockWidgetProvider.class);
        assertFalse(result.dayUpdated());
        assertFalse(result.clockUpdated());
        assertFalse(prefs.contains("day_summary_title"));
        assertFalse(prefs.contains("day_summary_subtitle"));
        assertFalse(prefs.contains("clock_active_summary"));
        assertFalse(prefs.contains("clock_active_detail"));
        assertEquals("Other", prefs.getString("comms_summary_headline", null));
        assertTrue(sync.syncOnce(p -> p == AlphaDayWidgetProvider.class).dayUpdated());
        assertTrue(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("Clear schedule today", prefs.getString("day_summary_title", null));
        assertEquals("Time's up", prefs.getString("clock_active_summary", null));
    }

    @Test
    public void widgetsOnlyReadSourcesForPlacedProviders() {
        var requested = new ArrayList<String>();
        var sync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> {
                requested.add(path);
                return ok("{\"timers\":[]}");
            },
            path -> { throw new AssertionError("Unplaced Mail widget read the cloud"); },
            () -> true,
            () -> { throw new AssertionError("Unplaced Comms widget read messages"); },
            System::currentTimeMillis
        );
        assertFalse(sync.syncOnce(provider -> false).clockUpdated());
        assertTrue(requested.isEmpty());
        assertTrue(sync.syncOnce(provider -> provider == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals(List.of("/api/alpha/clock"), requested);
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    public void widgetSyncPopulatesAllFiveHomeWidgetsSupportsEndAtMsAndHandlesPartialOutages() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        long now = Instant.parse("2026-12-08T18:00:00Z").toEpochMilli();
        String upcomingIso = Instant.ofEpochMilli(now + 30L * 60L * 1000L).toString();
        String calBody = "{\"events\":[{\"title\":\"Design sync with Shaw\",\"startAt\":\"" + upcomingIso + "\"}]}";
        String remBody = "{\"items\":[{\"title\":\"Ship Lane 6\",\"completed\":false},{\"title\":\"Done item\",\"completed\":true}]}";
        String notesBody = "{\"notes\":[{\"title\":\"Pixel QA Notes\",\"trashed\":false},{\"title\":\"Old\",\"trashed\":true}]}";
        String clockBody = "{\"timers\":[{\"label\":\"Tea\",\"state\":\"running\",\"endAtMs\":" + (now + 180_000L) + "}]}";
        String slackBody = "{\"accounts\":[{\"id\":\"T1\"}]}";
        String tgBody = "{\"totalUnread\":3,\"chats\":[{\"title\":\"Alpha Team\",\"unreadCount\":3}]}";

        AlphaHeadlessWidgetSync sync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> {
                if (path.startsWith("/api/lifeops/calendar/feed?timeMin=")) return ok(calBody);
                if (path.equals("/api/alpha/reminders")) return ok(remBody);
                if (path.equals("/api/notes/state")) return ok(notesBody);
                if (path.equals("/api/alpha/clock")) return ok(clockBody);
                if (path.equals("/api/slack/accounts")) return ok(slackBody);
                if (path.startsWith("/api/telegram/account/chats")) return ok(tgBody);
                if (path.startsWith("/api/signal/account/chats")) return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(404, ""));
                return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(404, ""));
            },
            path -> path.equals("/api/v1/eliza/google/accounts?side=owner")
                ? new AlphaHeadlessWidgetSync.HttpReply(200, """
                    [{"connectionId":"owner-mail","connected":true,"grantedCapabilities":["google.gmail.triage"]}]
                    """)
                : new AlphaHeadlessWidgetSync.HttpReply(200, """
                    {"messages":[{"id":"m1","subject":"Invoice ready","from":"Billing","isUnread":true}],"nextPageToken":null}
                    """),
            () -> true,
            () -> new MessageCount(2, 0),
            () -> now
        );

        AlphaHeadlessWidgetSync.SyncReport report = sync.syncOnce();
        assertTrue(report.dayUpdated());
        assertTrue(report.briefUpdated());
        assertTrue(report.commsUpdated());
        assertTrue(report.mailUpdated());
        assertTrue(report.clockUpdated());

        SharedPreferences prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertEquals("Design sync with Shaw", prefs.getString("day_summary_title", ""));
        assertTrue(prefs.getString("day_summary_subtitle", "").contains("1 reminder"));
        assertEquals("Ship Lane 6", prefs.getString("brief_summary_headline", ""));
        assertEquals("1 note - 1 reminder", prefs.getString("brief_summary_detail", ""));
        assertEquals("Telegram: Alpha Team", prefs.getString("comms_summary_headline", ""));
        assertEquals(5, prefs.getInt("comms_unread_count", 0));
        assertEquals("Invoice ready", prefs.getString("mail_summary_subject", ""));
        assertEquals(1, prefs.getInt("mail_unread_count", 0));
        assertEquals("3m 00s left", prefs.getString("clock_active_summary", ""));
        assertEquals("Tea", prefs.getString("clock_active_detail", ""));

        AlphaHeadlessWidgetSync idleClockSync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> path.equals("/api/alpha/clock")
                ? ok("{\"timers\":[]}")
                : CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(503, "")),
            () -> true,
            () -> new MessageCount(0, 0),
            () -> now
        );
        AlphaHeadlessWidgetSync.SyncReport second = idleClockSync.syncOnce();
        assertTrue(second.clockUpdated());
        assertTrue(second.dayUpdated());
        assertFalse(prefs.contains("day_summary_title"));
        assertEquals("Schedule incomplete", prefs.getString("day_summary_subtitle", ""));
        assertTrue(second.briefUpdated());
        assertFalse(prefs.contains("brief_summary_headline"));
        assertEquals("Unavailable", prefs.getString("brief_summary_status", ""));
        assertTrue(second.commsUpdated());
        assertFalse(prefs.contains("comms_summary_headline"));
        assertEquals(0, prefs.getInt("comms_unread_count", -1));
        assertNull(prefs.getString("clock_active_summary", null));
        assertTrue(second.mailUpdated());
        assertFalse(prefs.contains("mail_summary_subject"));
        assertFalse(prefs.contains("mail_summary_sender"));
        assertEquals(0, prefs.getInt("mail_unread_count", -1));
        assertEquals("Mail unavailable", prefs.getString("mail_summary_status", ""));
        sync.custodyChanged();
        assertTrue(prefs.getAll().isEmpty());
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    public void dayRequestsTwoLocalDatesAcrossDstAndSelectsAnOngoingOccurrence() {
        var zone = ZoneId.of("America/Los_Angeles");
        assertEquals("/api/lifeops/calendar/feed?timeMin=2026-03-08T08%3A00%3A00Z"
            + "&timeMax=2026-03-10T07%3A00%3A00Z&timeZone=America%2FLos_Angeles",
            AlphaHeadlessWidgetSync.calendarFeed(LocalDate.of(2026, 3, 8), zone));
        long now = Instant.parse("2026-03-08T19:30:00Z").toEpochMilli();
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            if (path.equals("/api/alpha/reminders")) return ok("{\"items\":[]}");
            assertEquals(AlphaHeadlessWidgetSync.calendarFeed(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
                .toLocalDate(), ZoneId.systemDefault()), path);
            return ok("""
                {"state":"complete","events":[
                  {"title":"Later","startAt":"2026-03-08T20:30:00Z","endAt":"2026-03-08T21:00:00Z"},
                  {"summary":"Weekly review","recurringEventId":"series","startAt":"2026-03-08T19:00:00Z","endAt":"2026-03-08T20:00:00Z"},
                  {"title":"Ended","startAt":"2026-03-08T18:00:00Z","endAt":"2026-03-08T19:30:00Z"}]}
                """);
        }, () -> true, () -> new MessageCount(0, 0), () -> now);
        assertTrue(sync.syncOnce(p -> p == AlphaDayWidgetProvider.class).dayUpdated());
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertEquals("Weekly review", prefs.getString("day_summary_title", ""));
        assertEquals("In progress", prefs.getString("day_summary_subtitle", ""));
    }

    @Test
    public void revokedMailLeaseCannotSearchOrPublishPrivateWordsAndTheNextRefreshCanRecover() {
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        var expiredAt = new AtomicReference<>("accounts");
        var calls = new ArrayList<String>();
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            throw new AssertionError("Mail must not touch the agent");
        }, new AlphaHeadlessWidgetSync.CloudRequester() {
            @Override public boolean current() { return !calls.contains(expiredAt.get()); }
            @Override public AlphaHeadlessWidgetSync.HttpReply get(String path) {
                if (path.endsWith("/accounts?side=owner")) {
                    calls.add("accounts");
                    return new AlphaHeadlessWidgetSync.HttpReply(200, """
                        [{"connected":true,"connectionId":"mail","grantedCapabilities":["google.gmail.triage"]}]
                        """);
                }
                calls.add("search");
                return new AlphaHeadlessWidgetSync.HttpReply(200, """
                    {"messages":[{"id":"one","isUnread":true,"subject":"Weekly review","from":"Team <a@example.invalid>"}]}
                    """);
            }
        }, () -> true, () -> new MessageCount(0, 0), System::currentTimeMillis);
        for (String stage : List.of("accounts", "search", "current")) {
            expiredAt.set(stage);
            calls.clear();
            assertTrue(sync.syncOnce(p -> p == AlphaMailWidgetProvider.class).mailUpdated());
            assertEquals(stage.equals("accounts") ? List.of("accounts") : List.of("accounts", "search"), calls);
            if (stage.equals("current")) {
                assertEquals("Weekly review", prefs.getString("mail_summary_subject", ""));
                assertEquals("Team", prefs.getString("mail_summary_sender", ""));
                assertEquals("Synced", prefs.getString("mail_summary_status", ""));
            } else {
                assertFalse(prefs.contains("mail_summary_subject"));
                assertFalse(prefs.contains("mail_summary_sender"));
                assertEquals("Mail unavailable", prefs.getString("mail_summary_status", ""));
            }
        }
    }

    @Test
    public void clockDoesNotKeepExpiredOrUnreachableTimersAsLive() {
        var response = new AtomicReference<>("""
            {"timers":[{"state":"running","endAtMs":1000,"remainingMs":90000,"label":"Expired"},
                {"state":"running","endAtMs":61000,"remainingMs":90000,"label":"Current"}]}
            """);
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> ok(response.get()),
            () -> true, () -> new MessageCount(0, 0), () -> 1000L);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertTrue(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("1m 00s left", prefs.getString("clock_active_summary", ""));
        assertEquals("Current", prefs.getString("clock_active_detail", ""));
        response.set("""
            {"timers":[{"status":"running","label":"Tea","endAtMs":1000,"remainingMs":2000}]}
            """);
        assertTrue(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("Time's up", prefs.getString("clock_active_summary", ""));
        assertEquals("Tea", prefs.getString("clock_active_detail", ""));
        response.set("{\"error\":\"unavailable\"}");
        assertTrue(sync.syncOnce(p -> p == AlphaClockWidgetProvider.class).clockUpdated());
        assertEquals("Timers unavailable", prefs.getString("clock_active_summary", null));
        assertFalse(prefs.contains("clock_active_detail"));
    }

    @Test
    public void crossingMidnightDuringADayReadRetiresThePreviousFeedWithoutAClockBroadcast() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate tomorrow = LocalDate.of(2026, 12, 9);
        long midnight = tomorrow.atStartOfDay(zone).toInstant().toEpochMilli();
        var now = new java.util.concurrent.atomic.AtomicLong(midnight - 1);
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            if (path.equals("/api/alpha/reminders")) return ok("{\"items\":[]}");
            LocalDate expected = now.get() < midnight ? tomorrow.minusDays(1) : tomorrow;
            assertEquals(AlphaHeadlessWidgetSync.calendarFeed(expected, zone), path);
            now.set(midnight);
            return ok("{\"state\":\"complete\",\"events\":[]}");
        }, () -> true, () -> new MessageCount(0, 0), now::get);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        AlphaDayWidgetProvider.updateSummary(app, "Yesterday", "Old calendar");
        assertFalse(sync.syncOnce(p -> p == AlphaDayWidgetProvider.class).dayUpdated());
        assertFalse(prefs.contains("day_summary_title"));
        assertFalse(prefs.contains("day_summary_subtitle"));
        assertTrue(sync.syncOnce(p -> p == AlphaDayWidgetProvider.class).dayUpdated());
        assertEquals("Clear schedule today", prefs.getString("day_summary_title", null));
    }

    @Test
    public void dayAndBriefRequireCompleteReadsBeforeDeclaringNothingIsDue() {
        var zone = ZoneId.systemDefault();
        long now = LocalDate.of(2026, 12, 8).atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
        var calendar = new AtomicReference<>("{\"state\":\"complete\",\"events\":[]}");
        var notes = new AtomicReference<>("{\"success\":true,\"data\":{\"notes\":[]}}");
        var reminders = new AtomicReference<>("{\"items\":[]}");
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            String response = path.equals(AlphaHeadlessWidgetSync.calendarFeed(LocalDate.of(2026, 12, 8), zone))
                ? calendar.get() : switch (path) {
                case "/api/alpha/reminders" -> reminders.get();
                case "/api/notes/state" -> notes.get();
                default -> throw new AssertionError(path);
            };
            return response == null ? CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(409, "")) : ok(response);
        }, () -> true, () -> new MessageCount(0, 0), () -> now);
        SharedPreferences prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        Runnable refresh = () -> sync.syncOnce(p -> p == AlphaDayWidgetProvider.class || p == AlphaBriefWidgetProvider.class);
        refresh.run();
        assertEquals("Clear schedule today", prefs.getString("day_summary_title", ""));
        assertEquals("All caught up on notes and reminders", prefs.getString("brief_summary_detail", ""));
        for (String body : new String[] {null, "{}", "{\"state\":\"unavailable\",\"events\":[]}",
            "{\"state\":\"partial\",\"events\":[]}", "{\"truncated\":true,\"events\":[]}", "{\"events\":[{}]}"}) {
            calendar.set(body);
            refresh.run();
            assertFalse(prefs.contains("day_summary_title"));
            assertEquals("Calendar incomplete", prefs.getString("day_summary_subtitle", ""));
        }
        calendar.set("""
            {"state":"complete","events":[
                {"title":"Yesterday","startAt":"2026-12-07","endAt":"2026-12-08"},
                {"title":"Today","startAt":"2026-12-08","endAt":"2026-12-09"}
            ]}
            """);
        notes.set(null);
        refresh.run();
        assertEquals("Today", prefs.getString("day_summary_title", ""));
        assertEquals("All day", prefs.getString("day_summary_subtitle", ""));
        assertEquals("Notes unavailable", prefs.getString("brief_summary_detail", ""));
        assertEquals("Partial", prefs.getString("brief_summary_status", ""));
        calendar.set("""
            {"state":"partial","events":[{"title":"Launch","startAt":"2026-12-09T00:00:00Z","isAllDay":true}]}
            """);
        notes.set("{\"notes\":[{\"title\":\"Planning\"}]}");
        reminders.set(null);
        refresh.run();
        assertEquals("Launch", prefs.getString("day_summary_title", ""));
        assertEquals("Tomorrow - All day - Schedule incomplete", prefs.getString("day_summary_subtitle", ""));
        assertEquals("Tomorrow - All day", prefs.getString("day_visible_meta", ""));
        assertEquals("Planning", prefs.getString("brief_summary_headline", ""));
        assertEquals("1 note - Reminders unavailable", prefs.getString("brief_summary_detail", ""));
        assertEquals("1 note", prefs.getString("brief_visible_detail", ""));
        assertEquals("Partial", prefs.getString("brief_summary_status", ""));
    }

    // spec/app/home/cards.md, "Story: Open my day from a card"
    @Test
    public void commsCountsPendingAndRetrievedMmsAndNeverTreatsAnUnavailableInboxAsEmpty() {
        var sms = new AtomicReference<>(0);
        var mms = new AtomicReference<>(2);
        var signal = new AtomicReference<>("{\"chats\":[{\"title\":\"Team\",\"unread\":1}]}");
        var provider = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String order) {
                assertEquals(List.of("_id"), List.of(projection));
                boolean media = Telephony.Mms.Inbox.CONTENT_URI.equals(uri);
                if (media) {
                    assertEquals("read = 0 AND m_type IN (?, ?)", where);
                    assertEquals(List.of("130", "132"), List.of(args));
                } else {
                    assertEquals(Telephony.Sms.Inbox.CONTENT_URI, uri);
                    assertEquals("read = 0", where);
                    assertNull(args);
                }
                Integer count = (media ? mms : sms).get();
                if (count == null) throw new SecurityException();
                var rows = new MatrixCursor(projection);
                for (int i = 0; i < count; i++) rows.addRow(new Object[]{i + 1});
                return rows;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new AssertionError(); }
            @Override public int delete(Uri uri, String where, String[] args) { throw new AssertionError(); }
            @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new AssertionError(); }
        };
        ShadowContentResolver.registerProviderInternal("sms", provider);
        ShadowContentResolver.registerProviderInternal("mms", provider);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            if (path.startsWith("/api/signal/")) return ok(signal.get());
            if (path.equals("/api/slack/accounts")) return ok("{\"accounts\":[{\"id\":\"T1\"}]}");
            return ok("{\"chats\":[],\"conversations\":[]}");
        }, () -> true, () -> AlphaHeadlessWidgetSync.readUnreadMessages(app), System::currentTimeMillis);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        Runnable refresh = () -> sync.syncOnce(p -> p == AlphaCommsWidgetProvider.class);
        refresh.run();
        assertEquals(3, prefs.getInt("comms_unread_count", -1));
        assertTrue(prefs.getString("comms_summary_detail", "").contains("Messages (2)"));
        assertFalse(prefs.contains("comms_unread_source"));
        mms.set(0);
        refresh.run();
        assertEquals("SIGNAL", prefs.getString("comms_unread_source", ""));
        signal.set("{\"chats\":[]}");
        mms.set(null);
        refresh.run();
        assertEquals("Partial", prefs.getString("comms_summary_status", ""));
        assertFalse(prefs.contains("comms_summary_headline"));
        sms.set(1);
        refresh.run();
        assertEquals(1, prefs.getInt("comms_unread_count", -1));
        assertEquals("Partial", prefs.getString("comms_summary_status", ""));
        mms.set(1);
        refresh.run();
        assertEquals(2, prefs.getInt("comms_unread_count", -1));
        assertEquals("Live", prefs.getString("comms_summary_status", ""));
        sms.set(null);
        refresh.run();
        assertEquals(1, prefs.getInt("comms_unread_count", -1));
        assertEquals("Partial", prefs.getString("comms_summary_status", ""));
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_SMS);
        refresh.run();
        assertEquals(0, prefs.getInt("comms_unread_count", -1));
        assertFalse(prefs.getString("comms_summary_detail", "").contains("Messages"));
        assertFalse(new MessageCount(999, 1).complete());
        assertEquals(999, new MessageCount(Integer.MAX_VALUE, 1).count());
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    public void commsRetiresUnreadCountsWhenReadOrDisconnectedAndMarksPartialPages() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        var messages = new AtomicReference<>(new MessageCount(2, 0));
        var signal = new AtomicReference<String>();
        var otherChannels = new AtomicReference<String>();
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            if (path.startsWith("/api/signal/") && signal.get() != null) return ok(signal.get());
            if (path.equals("/api/slack/accounts")) return ok("{\"accounts\":[{\"id\":\"T1\"}]}");
            if (!path.startsWith("/api/signal/") && otherChannels.get() != null) return ok(otherChannels.get());
            return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(503, ""));
        }, () -> true, messages::get, System::currentTimeMillis);
        SharedPreferences prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        Runnable refresh = () -> sync.syncOnce(p -> p == AlphaCommsWidgetProvider.class);
        refresh.run();
        assertEquals(2, prefs.getInt("comms_unread_count", -1));
        assertEquals("Messages", prefs.getString("comms_summary_headline", ""));
        assertFalse(prefs.contains("comms_unread_source"));
        messages.set(new MessageCount(0, 0));
        refresh.run();
        assertEquals(0, prefs.getInt("comms_unread_count", -1));
        assertEquals("Messages", prefs.getString("comms_summary_detail", ""));
        assertFalse(prefs.contains("comms_summary_headline"));
        otherChannels.set("{\"chats\":[],\"conversations\":[]}");
        signal.set("{\"chats\":[]}");
        refresh.run();
        assertEquals("All caught up", prefs.getString("comms_summary_headline", ""));
        assertEquals("Live", prefs.getString("comms_summary_status", ""));
        signal.set("""
            {"chats":[{"title":"Muted","unread":9,"muted":true},{"title":"Team","unread":2}],"cursor":"next","unread":4}
            """);
        refresh.run();
        assertEquals(4, prefs.getInt("comms_unread_count", -1));
        assertEquals("Signal: Team", prefs.getString("comms_summary_headline", ""));
        assertEquals("Partial", prefs.getString("comms_summary_status", ""));
        assertEquals("SIGNAL", prefs.getString("comms_unread_source", null));
        messages.set(new MessageCount(1, 0));
        refresh.run();
        assertFalse(prefs.contains("comms_unread_source"));
        messages.set(new MessageCount(0, 0));
        for (int count : List.of(1, 2)) {
            signal.set("{\"chats\":[{\"unread\":" + count + "}]}");
            refresh.run();
            assertEquals(count, prefs.getInt("comms_unread_count", -1));
            assertEquals("Messages", prefs.getString("comms_summary_headline", ""));
            assertFalse(prefs.contains("comms_unread_source"));
        }
        signal.set("{\"chats\":[{\"title\":\"Telegram: Team\",\"unread\":2}]}");
        refresh.run();
        assertEquals("SIGNAL", prefs.getString("comms_unread_source", null));
        otherChannels.set("{\"chats\":[{\"title\":\"Team\",\"unread\":1}],\"conversations\":[]}");
        refresh.run();
        assertEquals(3, prefs.getInt("comms_unread_count", -1));
        assertFalse(prefs.contains("comms_unread_source"));
        signal.set("{\"chats\":[]}");
        refresh.run();
        assertEquals("TELEGRAM", prefs.getString("comms_unread_source", null));
        signal.set(null);
        otherChannels.set(null);
        messages.set(MessageCount.UNAVAILABLE);
        refresh.run();
        assertEquals(0, prefs.getInt("comms_unread_count", -1));
        assertFalse(prefs.contains("comms_summary_headline"));
        assertFalse(prefs.contains("comms_summary_detail"));
        assertEquals("Unavailable", prefs.getString("comms_summary_status", ""));
        assertFalse(prefs.contains("comms_unread_source"));
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    @Test
    public void commsBoundsTheCombinedCountAndNeverCreditsOneSourceForAMixedOverflow() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        var messages = new AtomicReference<>(new MessageCount(998, 1));
        var signal = new AtomicReference<>("{\"chats\":[]}");
        var slack = new AtomicReference<>("{\"conversations\":[]}");
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            if (path.startsWith("/api/signal/")) return ok(signal.get());
            if (path.startsWith("/api/telegram/")) return ok("{\"chats\":[]}");
            if (path.equals("/api/slack/accounts")) return ok("{\"accounts\":[{\"id\":\"T1\"}]}");
            assertEquals("/api/slack/accounts/T1/conversations?section=all", path);
            return ok(slack.get());
        }, () -> true, messages::get, System::currentTimeMillis);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        Runnable refresh = () -> sync.syncOnce(p -> p == AlphaCommsWidgetProvider.class);
        refresh.run();
        assertEquals(999, prefs.getInt("comms_unread_count", -1));
        assertEquals("Messages", prefs.getString("comms_summary_headline", null));
        assertTrue(prefs.getString("comms_summary_detail", "").contains("Messages (999)"));
        assertFalse(prefs.contains("comms_unread_source"));
        assertEquals("Live", prefs.getString("comms_summary_status", null));
        messages.set(new MessageCount(999, 1));
        refresh.run();
        assertEquals(999, prefs.getInt("comms_unread_count", -1));
        assertEquals("Messages", prefs.getString("comms_summary_headline", null));
        assertFalse(prefs.contains("comms_unread_source"));
        assertTrue(prefs.getString("comms_summary_detail", "").contains("Messages (999+)"));
        assertEquals("Partial", prefs.getString("comms_summary_status", null));
        messages.set(new MessageCount(1, 0));
        signal.set("{\"chats\":[{\"title\":\"Team\",\"unread\":999}]}");
        refresh.run();
        assertEquals(999, prefs.getInt("comms_unread_count", -1));
        assertEquals("Partial", prefs.getString("comms_summary_status", null));
        assertFalse(prefs.contains("comms_unread_source"));
        messages.set(new MessageCount(0, 0));
        signal.set("{\"chats\":[{\"title\":\"Team\",\"unread\":1000}]}");
        refresh.run();
        assertEquals(999, prefs.getInt("comms_unread_count", -1));
        assertEquals("Partial", prefs.getString("comms_summary_status", null));
        assertEquals("SIGNAL", prefs.getString("comms_unread_source", null));
        signal.set("{\"chats\":[]}");
        for (String incomplete : List.of(
            "{\"conversations\":[{\"counted\":false,\"unread\":0}]}",
            "{\"conversations\":[],\"nextCursor\":\"20\"}"
        )) {
            slack.set(incomplete);
            refresh.run();
            assertFalse(prefs.contains("comms_summary_headline"));
            assertEquals("Partial", prefs.getString("comms_summary_status", null));
        }
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    @Test
    public void commsChecksPermissionAfterReadingAndRetiresTheOldCountEvenWhileOffline() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        var serving = new AtomicBoolean(true);
        var revoke = new AtomicBoolean();
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            assertTrue(serving.get());
            if (path.startsWith("/api/signal/")) return ok("{\"chats\":[{\"title\":\"Team\",\"unread\":1}]}");
            return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(503, ""));
        }, serving::get, () -> {
            assertTrue(serving.get());
            if (revoke.get()) Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_SMS);
            return new MessageCount(1, 2);
        }, System::currentTimeMillis);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        Runnable refresh = () -> sync.syncOnce(p -> p == AlphaCommsWidgetProvider.class);
        refresh.run();
        assertEquals(4, prefs.getInt("comms_unread_count", -1));
        serving.set(false);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_SMS);
        refresh.run();
        assertEquals(0, prefs.getInt("comms_unread_count", -1));
        assertFalse(prefs.contains("comms_summary_headline"));
        assertFalse(prefs.contains("comms_summary_detail"));
        serving.set(true);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        revoke.set(true);
        refresh.run();
        assertEquals(1, prefs.getInt("comms_unread_count", -1));
        assertEquals("SIGNAL", prefs.getString("comms_unread_source", null));
        assertEquals("Signal", prefs.getString("comms_summary_detail", null));
        assertEquals("Partial", prefs.getString("comms_summary_status", null));
    }

    // spec/app/home/cards.md, "Story: Open my day from a card"
    @Test
    public void commsRetiresOnlyTheChangedSourceAndRejectsAnEarlierReadWithoutDroppingClock() {
        long epoch = AgentService.channel().policy().servingEpoch();
        var duringRead = new AtomicReference<Runnable>();
        var signal = new AtomicReference<>("{\"chats\":[{\"title\":\"Old chat\",\"unread\":4}]}");
        var sync = new AlphaHeadlessWidgetSync(app, (method, path, body, headers) -> {
            if (path.equals("/api/alpha/clock")) return ok("{\"timers\":[]}");
            if (!path.startsWith("/api/signal/")) return ok("{}");
            var snapshot = signal.get();
            var change = duringRead.getAndSet(null);
            if (change != null) change.run();
            return ok(snapshot);
        }, () -> true, () -> new MessageCount(0, 0), System::currentTimeMillis);
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertTrue(sync.syncOnce(p -> p == AlphaCommsWidgetProvider.class).commsUpdated());
        sync.commsChanged(Source.SIGNAL, epoch + 1);
        sync.commsChanged(Source.TELEGRAM, epoch);
        assertEquals("Signal: Old chat", prefs.getString("comms_summary_headline", null));
        assertEquals("SIGNAL", prefs.getString("comms_unread_source", null));

        duringRead.set(() -> {
            signal.set("{\"chats\":[{\"title\":\"Later arrival\",\"unread\":1}]}");
            sync.commsChanged(Source.SIGNAL, epoch);
        });
        var raced = sync.syncOnce(p -> p == AlphaCommsWidgetProvider.class || p == AlphaClockWidgetProvider.class);
        assertFalse(raced.commsUpdated());
        assertTrue(raced.clockUpdated());
        assertFalse(prefs.contains("comms_summary_headline"));
        assertFalse(prefs.contains("comms_summary_detail"));
        assertFalse(prefs.contains("comms_unread_source"));
        assertEquals(0, prefs.getInt("comms_unread_count", -1));
        assertTrue(sync.syncOnce(p -> p == AlphaCommsWidgetProvider.class).commsUpdated());
        assertEquals("Signal: Later arrival", prefs.getString("comms_summary_headline", null));
        assertEquals(1, prefs.getInt("comms_unread_count", -1));
        assertEquals("SIGNAL", prefs.getString("comms_unread_source", null));
    }

    @Test
    public void widgetSyncAggregatesSlackUnreadCountsAndRealCloudGmailUnreadMessages() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        long now = Instant.parse("2026-12-08T18:00:00Z").toEpochMilli();
        String slackAccounts = "{\"accounts\":[{\"accountId\":\"T1\",\"teamName\":\"Alpha\"},{\"accountId\":\"T2\",\"teamName\":\"Ops\"}]}";
        String slackT1 = "{\"conversations\":[{\"id\":\"C1\",\"title\":\"#engineering\",\"unread\":3,\"muted\":false},{\"id\":\"C2\",\"title\":\"#noisy\",\"unread\":9,\"muted\":true}]}";
        String slackT2 = "{\"conversations\":[{\"id\":\"C9\",\"name\":\"incidents\",\"unread\":2,\"muted\":false}]}";
        String cloudAccounts = "[{\"connectionId\":\"grant-gmail-1\",\"connected\":true,\"grantedCapabilities\":[\"google.gmail.triage\"]}]";
        String cloudGmail = "{\"messages\":[{\"id\":\"m1\",\"subject\":\"Pixel v1458 Ready\",\"from\":\"\\\"Shaw\\\" <shaw@alpha.example>\",\"isUnread\":true},{\"id\":\"m2\",\"subject\":\"Follow up\",\"from\":\"ops@alpha.example\",\"labels\":[\"INBOX\",\"UNREAD\"]},{\"id\":\"m3\",\"subject\":\"Already read\",\"from\":\"bot@alpha.example\",\"isUnread\":false}]}";

        AlphaHeadlessWidgetSync sync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> {
                if (path.equals("/api/slack/accounts")) return ok(slackAccounts);
                if (path.equals("/api/slack/accounts/T1/conversations?section=all")) return ok(slackT1);
                if (path.equals("/api/slack/accounts/T2/conversations?section=all")) return ok(slackT2);
                return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(404, ""));
            },
            path -> {
                if (path.equals("/api/v1/eliza/google/accounts?side=owner")) {
                    return new AlphaHeadlessWidgetSync.HttpReply(200, cloudAccounts);
                }
                if (path.equals("/api/v1/eliza/google/gmail/search?grantId=grant-gmail-1&query=in%3Ainbox%20is%3Aunread&maxResults=10")) {
                    return new AlphaHeadlessWidgetSync.HttpReply(200, cloudGmail);
                }
                return new AlphaHeadlessWidgetSync.HttpReply(404, "");
            },
            () -> true,
            () -> new MessageCount(1, 0),
            () -> now
        );

        AlphaHeadlessWidgetSync.SyncReport report = sync.syncOnce();
        assertTrue(report.commsUpdated());
        assertTrue(report.mailUpdated());

        SharedPreferences prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertEquals(6, prefs.getInt("comms_unread_count", 0));
        assertEquals("Slack: #engineering", prefs.getString("comms_summary_headline", ""));
        assertTrue(prefs.getString("comms_summary_detail", "").contains("Slack"));

        assertEquals(2, prefs.getInt("mail_unread_count", 0));
        assertEquals("Pixel v1458 Ready", prefs.getString("mail_summary_subject", ""));
        assertEquals("Shaw", prefs.getString("mail_summary_sender", ""));

        AtomicReference<AlphaHeadlessWidgetSync> switching = new AtomicReference<>();
        switching.set(new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> ok("{\"items\":[{\"title\":\"Private reminder\"}]}"),
            path -> {
                if (path.contains("/google/accounts")) return new AlphaHeadlessWidgetSync.HttpReply(200, cloudAccounts);
                switching.get().custodyChanged();
                return new AlphaHeadlessWidgetSync.HttpReply(200, cloudGmail);
            },
            () -> true,
            () -> new MessageCount(3, 0),
            () -> now
        ));
        var retired = switching.get().syncOnce();
        assertEquals(new AlphaHeadlessWidgetSync.SyncReport(false, false, false, false, false), retired);
        assertTrue(prefs.getAll().isEmpty());

        AlphaHeadlessWidgetSync emptyCloudSync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(404, "")),
            path -> {
                if (path.equals("/api/v1/eliza/google/accounts?side=owner")) {
                    return new AlphaHeadlessWidgetSync.HttpReply(200, "{\"accounts\":[{\"connectionId\":\"grant-gmail-2\",\"connected\":true,\"grantedCapabilities\":[\"google.gmail.triage\",\"google.gmail.mailbox\"]}]}");
                }
                if (path.startsWith("/api/v1/eliza/google/gmail/search?grantId=grant-gmail-2")) {
                    return new AlphaHeadlessWidgetSync.HttpReply(200, "{\"messages\":[]}");
                }
                return new AlphaHeadlessWidgetSync.HttpReply(404, "");
            },
            () -> true,
            () -> new MessageCount(0, 0),
            () -> now
        );
        assertTrue(emptyCloudSync.syncOnce().mailUpdated());
        assertEquals("Inbox clear", prefs.getString("mail_summary_subject", ""));
        assertEquals(0, prefs.getInt("mail_unread_count", -1));

        AlphaHeadlessWidgetSync signedOutSync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> path.startsWith("/api/notifications")
                ? ok("{\"notifications\":[{\"source\":\"gmail\",\"title\":\"Fallback notice\",\"body\":\"Fallback sender\",\"read\":false}]}")
                : CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(404, "")),
            path -> new AlphaHeadlessWidgetSync.HttpReply(401, ""),
            () -> true,
            () -> new MessageCount(0, 0),
            () -> now
        );
        assertTrue(signedOutSync.syncOnce().mailUpdated());
        assertFalse(prefs.contains("mail_summary_subject"));
        assertFalse(prefs.contains("mail_summary_sender"));
        assertEquals("Mail unavailable", prefs.getString("mail_summary_status", ""));
        assertEquals(0, prefs.getInt("mail_unread_count", -1));

        assertEquals("Alice Smith", AlphaHeadlessWidgetSync.formatSenderDisplay("\"Alice Smith\" <alice@example.com>"));
        assertEquals("bob@example.com", AlphaHeadlessWidgetSync.formatSenderDisplay("<bob@example.com>"));
    }

    // spec/agent/index.md, "Only a complete, current mailbox read can declare the Inbox empty"
    @Test
    public void disconnectRetiresMailEvenWithAnOutstandingReadOrNoServingAgent() {
        var beforeAccounts = new AtomicReference<Runnable>();
        var beforeAnswer = new AtomicReference<Runnable>();
        var serving = new AtomicBoolean(true);
        var grant = new AtomicReference<>("first");
        var sync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> ok("{\"timers\":[]}"),
            path -> {
                if (path.contains("/google/accounts")) {
                    Runnable disconnect = beforeAccounts.getAndSet(null);
                    if (disconnect != null) disconnect.run();
                    return new AlphaHeadlessWidgetSync.HttpReply(200, """
                        [{"connectionId":"%s","connected":true,"grantedCapabilities":["google.gmail.triage"]}]
                        """.formatted(grant.get()));
                }
                Runnable disconnect = beforeAnswer.getAndSet(null);
                if (disconnect != null) disconnect.run();
                return new AlphaHeadlessWidgetSync.HttpReply(200, """
                    {"messages":[{"id":"m","subject":"Private mail","from":"Sue","isUnread":true}]}
                    """);
            },
            serving::get, () -> new MessageCount(0, 0), System::currentTimeMillis
        );
        var prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
        sync.mailDisconnected("other");
        assertEquals("Private mail", prefs.getString("mail_summary_subject", ""));
        assertEquals("Sue", prefs.getString("mail_summary_sender", ""));
        assertEquals(1, prefs.getInt("mail_unread_count", -1));

        beforeAnswer.set(() -> sync.mailDisconnected("first"));
        var raced = sync.syncOnce(provider ->
            provider == AlphaMailWidgetProvider.class || provider == AlphaClockWidgetProvider.class);
        assertFalse(raced.mailUpdated());
        assertTrue(raced.clockUpdated());
        assertFalse(prefs.contains("mail_summary_subject"));
        assertFalse(prefs.contains("mail_summary_sender"));
        assertEquals(0, prefs.getInt("mail_unread_count", -1));
        assertEquals("Mail unavailable", prefs.getString("mail_summary_status", ""));

        beforeAccounts.set(() -> sync.mailDisconnected("first"));
        beforeAnswer.set(() -> { throw new AssertionError("Queried a retired mail grant"); });
        assertFalse(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
        beforeAnswer.set(null);
        grant.set("second");
        assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
        assertEquals(1, prefs.getInt("mail_unread_count", -1));
        serving.set(false);
        sync.mailDisconnected("second");
        assertFalse(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
        assertFalse(prefs.contains("mail_summary_subject"));
        assertFalse(prefs.contains("mail_summary_sender"));
        assertEquals(0, prefs.getInt("mail_unread_count", -1));
    }

    // spec/app/inbox/access.md, "Story: Do only what the grant allows"
    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    public void mailWidgetRequiresReadAccessAndDistinguishesPartialMailFromAnEmptyInbox() throws Exception {
        var accounts = new AtomicReference<>("""
            [{"connectionId":"mail","connected":true,"grantedCapabilities":["google.gmail.triage"]}]
            """);
        var searches = new ArrayList<String>();
        var search = new AtomicReference<>(new AlphaHeadlessWidgetSync.HttpReply(200, """
            {"messages":[{"id":"m1","subject":"Private mail","from":"Sue","isUnread":true}],"nextPageToken":"later"}
            """));
        var sync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> {
                throw new AssertionError("Mail must not read unrelated agent data");
            },
            path -> {
                if (path.equals("/api/v1/eliza/google/accounts?side=owner")) {
                    return new AlphaHeadlessWidgetSync.HttpReply(200, accounts.get());
                }
                searches.add(path);
                return search.get();
            },
            () -> true, () -> new MessageCount(0, 0), System::currentTimeMillis
        );
        SharedPreferences prefs = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
        assertEquals("Private mail", prefs.getString("mail_summary_subject", ""));
        assertEquals("Sue", prefs.getString("mail_summary_sender", ""));
        assertEquals(1, prefs.getInt("mail_unread_count", 0));
        assertEquals("More results", prefs.getString("mail_summary_status", ""));

        search.set(new AlphaHeadlessWidgetSync.HttpReply(403, ""));
        assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
        assertFalse(prefs.contains("mail_summary_subject"));
        assertFalse(prefs.contains("mail_summary_sender"));
        assertEquals(0, prefs.getInt("mail_unread_count", -1));
        assertEquals("Mail unavailable", prefs.getString("mail_summary_status", ""));

        for (String flag : List.of("\"state\":\"partial\"", "\"truncated\":true", "\"nextCursor\":\"later\"")) {
            search.set(new AlphaHeadlessWidgetSync.HttpReply(200, """
                {"messages":[{"id":"m1","subject":"Partial","labels":["UNREAD"]}],%s}
                """.formatted(flag)));
            assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
            assertEquals("Partial", prefs.getString("mail_summary_subject", ""));
            assertEquals(1, prefs.getInt("mail_unread_count", 0));
            assertEquals("More results", prefs.getString("mail_summary_status", ""));

            search.set(new AlphaHeadlessWidgetSync.HttpReply(200, "{\"messages\":[]," + flag + "}"));
            assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
            assertFalse(prefs.contains("mail_summary_subject"));
            assertEquals(0, prefs.getInt("mail_unread_count", -1));
            assertEquals("Mail unavailable", prefs.getString("mail_summary_status", ""));
        }

        for (String body : List.of(
            "{\"messages\":[],\"nextPageToken\":\"later\"}",
            "{\"messages\":[],\"state\":\"failed\"}",
            "{\"messages\":[],\"success\":false}",
            "{\"messages\":[],\"error\":\"unavailable\"}",
            "{\"messages\":[],\"truncated\":\"false\"}",
            "{\"messages\":[],\"cursor\":4}",
            "{\"messages\":[{\"id\":\"m2\",\"labels\":[null]}]}",
            "{\"messages\":[{\"id\":\"m2\",\"labels\":[\"UNREAD\",{}]}]}",
            "{\"messages\":[{\"id\":\"m2\",\"labels\":[],\"isUnread\":\"false\"}]}",
            "{\"messages\":[{}]}",
            "{\"messages\":[{\"id\":\"m2\",\"subject\":\"Unknown read state\"}]}"
        )) {
            search.set(new AlphaHeadlessWidgetSync.HttpReply(200, body));
            assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
            assertFalse(prefs.contains("mail_summary_subject"));
            assertEquals("Mail unavailable", prefs.getString("mail_summary_status", ""));
        }

        search.set(new AlphaHeadlessWidgetSync.HttpReply(200, """
            {"messages":[{"id":"m3","subject":"Mailbox restored","isUnread":true}]}
            """));
        assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
        assertEquals("Mailbox restored", prefs.getString("mail_summary_subject", ""));
        String owner = """
            {"connected":true,"configured":true,"provider":"google","side":"owner","connectionId":"mail",
             "grantedCapabilities":["google.gmail.triage"]}
            """;
        for (var denied : List.of(new JSONObject(owner).put("configured", false),
                new JSONObject(owner).put("provider", "other"), new JSONObject(owner).put("side", "agent"),
                new JSONObject(owner.replace("google.gmail.triage", "google.gmail.manage")),
                new JSONObject(owner.replace("google.gmail.triage", "google.gmail.mailbox")),
                new JSONObject(owner.replace("google.gmail.triage", "google.gmail.drafts")),
                new JSONObject(owner.replace("google.gmail.triage", " google.gmail.triage ")))) {
            searches.clear();
            accounts.set("[" + denied + "]");
            assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
            assertTrue(searches.isEmpty());
            assertFalse(prefs.contains("mail_summary_subject"));
            assertFalse(prefs.contains("mail_summary_sender"));
            assertEquals(0, prefs.getInt("mail_unread_count", -1));
            accounts.set("[" + denied.put("connectionId", "other") + "," + owner + "]");
            assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
            assertEquals(1, searches.size());
            assertTrue(searches.get(0).contains("grantId=mail&"));
            assertEquals("Mailbox restored", prefs.getString("mail_summary_subject", ""));
        }
        accounts.set("""
            [{"connectionId":"mail","connected":true,"grantedCapabilities":["google.gmail.send"]}]
            """);
        assertTrue(sync.syncOnce(provider -> provider == AlphaMailWidgetProvider.class).mailUpdated());
        assertFalse(prefs.contains("mail_summary_subject"));
        assertEquals(0, prefs.getInt("mail_unread_count", -1));
    }

    private static CompletableFuture<AlphaHeadlessWidgetSync.HttpReply> ok(String body) {
        return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(200, body));
    }

    private static class StubLocationEnv implements AlphaHeadlessLocationProvider.Environment {
        private final boolean fine;
        private final boolean coarse;
        private final boolean locked;
        private final long now;
        private final List<AlphaHeadlessLocationProvider.LocationFix> fixes;

        StubLocationEnv(boolean fine, boolean coarse, boolean locked, long now, List<AlphaHeadlessLocationProvider.LocationFix> fixes) {
            this.fine = fine;
            this.coarse = coarse;
            this.locked = locked;
            this.now = now;
            this.fixes = fixes;
        }

        @Override public boolean hasFineLocationPermission() { return fine; }
        @Override public boolean hasCoarseLocationPermission() { return coarse; }
        @Override public boolean isDeviceLocked() { return locked; }
        @Override public long nowMs() { return now; }
        @Override public ZoneId timeZone() { return ZoneId.of("America/Los_Angeles"); }
        @Override public List<AlphaHeadlessLocationProvider.LocationFix> readKnownFixes() { return fixes; }
    }
}

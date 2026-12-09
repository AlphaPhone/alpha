package ai.alphacompute.alphaphone.headless;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.widget.AlphaWidgetTheme;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaHeadlessBridgeTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE).edit().clear().commit();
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

    @Test
    public void widgetSyncPopulatesAllFiveHomeWidgetsSupportsEndAtMsAndHandlesPartialOutages() {
        long now = Instant.parse("2026-12-08T18:00:00Z").toEpochMilli();
        String upcomingIso = Instant.ofEpochMilli(now + 30L * 60L * 1000L).toString();
        String calBody = "{\"events\":[{\"title\":\"Design sync with Shaw\",\"startAt\":\"" + upcomingIso + "\"}]}";
        String remBody = "{\"items\":[{\"title\":\"Ship Lane 6\",\"completed\":false},{\"title\":\"Done item\",\"completed\":true}]}";
        String notesBody = "{\"notes\":[{\"title\":\"Pixel QA Notes\",\"trashed\":false},{\"title\":\"Old\",\"trashed\":true}]}";
        String clockBody = "{\"timers\":[{\"label\":\"Tea\",\"state\":\"running\",\"endAtMs\":" + (now + 180_000L) + "}]}";
        String slackBody = "{\"accounts\":[{\"id\":\"T1\"}]}";
        String tgBody = "{\"totalUnread\":3,\"chats\":[{\"title\":\"Alpha Team\",\"unreadCount\":3}]}";
        String notifBody = "{\"notifications\":[{\"source\":\"gmail\",\"title\":\"Invoice ready\",\"body\":\"Billing\",\"read\":false}]}";

        AlphaHeadlessWidgetSync sync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> {
                if (path.equals("/api/lifeops/calendar/feed")) return ok(calBody);
                if (path.equals("/api/alpha/reminders")) return ok(remBody);
                if (path.equals("/api/notes/state")) return ok(notesBody);
                if (path.equals("/api/alpha/clock")) return ok(clockBody);
                if (path.equals("/api/slack/accounts")) return ok(slackBody);
                if (path.startsWith("/api/telegram/account/chats")) return ok(tgBody);
                if (path.startsWith("/api/signal/account/chats")) return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(404, ""));
                if (path.startsWith("/api/notifications")) return ok(notifBody);
                return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(404, ""));
            },
            () -> true,
            () -> 2,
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
        assertEquals("Tea", prefs.getString("clock_active_summary", ""));
        assertEquals("3m 00s left", prefs.getString("clock_active_detail", ""));

        AlphaHeadlessWidgetSync idleClockSync = new AlphaHeadlessWidgetSync(
            app,
            (method, path, body, headers) -> path.equals("/api/alpha/clock")
                ? ok("{\"timers\":[]}")
                : CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(503, "")),
            () -> true,
            () -> 0,
            () -> now
        );
        AlphaHeadlessWidgetSync.SyncReport second = idleClockSync.syncOnce();
        assertTrue(second.clockUpdated());
        assertFalse(second.dayUpdated());
        assertNull(prefs.getString("clock_active_summary", null));
    }

    private static CompletableFuture<AlphaHeadlessWidgetSync.HttpReply> ok(String body) {
        return CompletableFuture.completedFuture(new AlphaHeadlessWidgetSync.HttpReply(200, body));
    }

    private static final class StubLocationEnv implements AlphaHeadlessLocationProvider.Environment {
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

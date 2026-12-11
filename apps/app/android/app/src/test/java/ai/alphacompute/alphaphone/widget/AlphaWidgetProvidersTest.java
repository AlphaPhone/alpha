package ai.alphacompute.alphaphone.widget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.R;
import android.app.AlarmManager;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;
import java.util.Locale;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaWidgetProvidersTest {
    private Application app;
    private SharedPreferences cache;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        cache = app.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        cache.edit().clear().commit();
    }

    @Test
    public void dayWidgetBuildsLayoutAndPersistsBoundedSummaryCache() {
        RemoteViews defaultViews = AlphaDayWidgetProvider.buildViews(app);
        assertNotNull(defaultViews);
        assertEquals(R.layout.alpha_day_widget, defaultViews.getLayoutId());

        AlphaDayWidgetProvider.updateSummary(app, "  Design review\nat 2:00 PM  ", "Studio B");
        assertEquals("Design review at 2:00 PM", cache.getString("day_summary_title", null));
        assertEquals("Studio B", cache.getString("day_summary_subtitle", null));

        RemoteViews updatedViews = AlphaDayWidgetProvider.buildViews(app);
        assertNotNull(updatedViews);
        assertEquals(R.layout.alpha_day_widget, updatedViews.getLayoutId());

        AlphaDayWidgetProvider.updateSummary(app, "", null);
        assertFalse(cache.contains("day_summary_title"));
        assertFalse(cache.contains("day_summary_subtitle"));
    }

    @Test
    public void searchWidgetBuildsAskAndVoiceLayoutCleanly() {
        RemoteViews views = AlphaSearchWidgetProvider.buildViews(app);
        assertNotNull(views);
        assertEquals(R.layout.alpha_search_widget, views.getLayoutId());

        new AlphaSearchWidgetProvider().onReceive(app, new Intent(AlphaSearchWidgetProvider.ACTION_REFRESH));
    }

    @Test
    public void commsWidgetPersistsUnreadBadgeAndSummaryLifecycle() {
        RemoteViews defaultViews = AlphaCommsWidgetProvider.buildViews(app);
        assertNotNull(defaultViews);
        assertEquals(R.layout.alpha_comms_widget, defaultViews.getLayoutId());

        AlphaCommsWidgetProvider.updateSummary(app, "Alex", "On my way to the lab", 4, "Signal");
        assertEquals("Alex", cache.getString("comms_summary_headline", null));
        assertEquals("On my way to the lab", cache.getString("comms_summary_detail", null));
        assertEquals("Signal", cache.getString("comms_summary_status", null));
        assertEquals(4, cache.getInt("comms_unread_count", -1));
        assertEquals(R.layout.alpha_comms_widget, AlphaCommsWidgetProvider.buildViews(app).getLayoutId());

        AlphaCommsWidgetProvider.updateSummary(app, "Team", "Release thread", -3, "Slack");
        assertEquals(0, cache.getInt("comms_unread_count", -1));

        AlphaCommsWidgetProvider.updateSummary(app, null, null);
        assertFalse(cache.contains("comms_summary_headline"));
        assertEquals(0, cache.getInt("comms_unread_count", -1));
    }

    @Test
    public void mailWidgetPersistsLatestEmailAndUnreadCount() {
        RemoteViews defaultViews = AlphaMailWidgetProvider.buildViews(app);
        assertNotNull(defaultViews);
        assertEquals(R.layout.alpha_mail_widget, defaultViews.getLayoutId());

        AlphaMailWidgetProvider.updateSummary(app, "Quarterly roadmap", "ops@alphacompute.ai", 12, "2m ago");
        assertEquals("Quarterly roadmap", cache.getString("mail_summary_subject", null));
        assertEquals("ops@alphacompute.ai", cache.getString("mail_summary_sender", null));
        assertEquals("2m ago", cache.getString("mail_summary_status", null));
        assertEquals(12, cache.getInt("mail_unread_count", -1));
        assertEquals(R.layout.alpha_mail_widget, AlphaMailWidgetProvider.buildViews(app).getLayoutId());

        AlphaMailWidgetProvider.updateSummary(app, "", "", 0, "");
        assertFalse(cache.contains("mail_summary_subject"));
        assertFalse(cache.contains("mail_summary_sender"));
        assertEquals(0, cache.getInt("mail_unread_count", -1));
    }

    @Test
    public void clockWidgetResolvesAlarmManagerAndActiveTimerPriority() {
        RemoteViews defaultViews = AlphaClockWidgetProvider.buildViews(app);
        assertNotNull(defaultViews);
        assertEquals(R.layout.alpha_clock_widget, defaultViews.getLayoutId());
        assertEquals("No alarms set", AlphaClockWidgetProvider.resolveStatusLine(app));

        AlarmManager alarms = app.getSystemService(AlarmManager.class);
        assertNotNull(alarms);
        PendingIntent showIntent = PendingIntent.getBroadcast(app, 701, new Intent("alpha.clock.show"), PendingIntent.FLAG_IMMUTABLE);
        long triggerAt = 1_796_745_600_000L;
        alarms.setAlarmClock(new AlarmManager.AlarmClockInfo(triggerAt, showIntent), showIntent);

        String alarmStatus = AlphaClockWidgetProvider.resolveStatusLine(app);
        assertTrue(alarmStatus.startsWith("Next alarm: "));
        assertEquals(R.layout.alpha_clock_widget, AlphaClockWidgetProvider.buildViews(app).getLayoutId());

        String formatted = AlphaClockWidgetProvider.formatNextAlarmSummary(app, triggerAt, Locale.US);
        assertNotNull(formatted);
        assertTrue(formatted.startsWith("Next alarm: "));

        AlphaClockWidgetProvider.updateSummary(app, "04:30 left", "Tea timer");
        assertEquals("04:30 left - Tea timer", AlphaClockWidgetProvider.resolveStatusLine(app));
        assertEquals(R.layout.alpha_clock_widget, AlphaClockWidgetProvider.buildViews(app).getLayoutId());

        AlphaClockWidgetProvider.updateSummary(app, null, null);
        assertTrue(AlphaClockWidgetProvider.resolveStatusLine(app).startsWith("Next alarm: "));

        new AlphaClockWidgetProvider().onReceive(app, new Intent(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED));
    }

    @Test
    public void briefWidgetPersistsDailyBriefSummaryAndStatus() {
        RemoteViews defaultViews = AlphaBriefWidgetProvider.buildViews(app);
        assertNotNull(defaultViews);
        assertEquals(R.layout.alpha_brief_widget, defaultViews.getLayoutId());

        AlphaBriefWidgetProvider.updateSummary(app, "3 meetings, 2 notes due", "Check pixel release notes", "Ran 7:00 AM");
        assertEquals("3 meetings, 2 notes due", cache.getString("brief_summary_headline", null));
        assertEquals("Check pixel release notes", cache.getString("brief_summary_detail", null));
        assertEquals("Ran 7:00 AM", cache.getString("brief_summary_status", null));
        assertEquals(R.layout.alpha_brief_widget, AlphaBriefWidgetProvider.buildViews(app).getLayoutId());

        AlphaBriefWidgetProvider.updateSummary(app, "", null);
        assertFalse(cache.contains("brief_summary_headline"));
        assertFalse(cache.contains("brief_summary_detail"));
        assertFalse(cache.contains("brief_summary_status"));
    }

    @Test
    public void refreshAllWidgetsHandlesEmptyAndNullContextsSafely() {
        AlphaWidgetTheme.refreshAllWidgets(null);
        AlphaWidgetTheme.refreshAllWidgets(app);
        new AlphaDayWidgetProvider().onReceive(app, new Intent(AlphaDayWidgetProvider.ACTION_REFRESH));
        new AlphaCommsWidgetProvider().onReceive(app, new Intent(AlphaCommsWidgetProvider.ACTION_REFRESH));
        new AlphaMailWidgetProvider().onReceive(app, new Intent(AlphaMailWidgetProvider.ACTION_REFRESH));
        new AlphaClockWidgetProvider().onReceive(app, new Intent(AlphaClockWidgetProvider.ACTION_REFRESH));
        new AlphaBriefWidgetProvider().onReceive(app, new Intent(AlphaBriefWidgetProvider.ACTION_REFRESH));
    }
}

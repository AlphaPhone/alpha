package ai.alphacompute.alphaphone.widget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import android.Manifest;
import android.app.AlarmManager;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.RemoteViews;
import android.widget.TextView;
import java.util.Locale;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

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

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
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

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    @Config(qualifiers = "mdpi")
    public void smallestSearchWidgetKeepsVoiceAndAskSeparatelyReachable() {
        for (int direction : new int[]{View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL}) {
            ViewGroup widget = (ViewGroup) AlphaSearchWidgetProvider.buildViews(app).apply(app, new FrameLayout(app));
            measureWidget(widget, direction, 250, 52);
            View ask = widget.findViewById(R.id.alpha_search_widget_root);
            View voice = widget.findViewById(R.id.alpha_search_widget_mic);
            assertTrue(ask.hasOnClickListeners());
            assertTrue(voice.hasOnClickListeners());
            assertEquals(app.getString(R.string.alpha_search_widget_prompt), ask.getContentDescription());
            assertEquals(app.getString(R.string.alpha_search_widget_voice_desc), voice.getContentDescription());
            Rect mic = bounds(widget, voice);
            assertTrue(mic.toString(), mic.width() >= 48 && mic.height() >= 48);
            assertFalse(Rect.intersects(mic, bounds(widget, widget.findViewById(R.id.alpha_search_widget_label))));
        }
    }

    // spec/app/home/cards.md, "Story: See my running timer first"
    @Test
    @Config(qualifiers = "mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void resizedClockLeavesRoomForTimerEvenWithLongTimeAndTitle() {
        String title = "Espresso timer with a very long name";
        AlphaClockWidgetProvider.updateSummary(app, "8m 15s left", title);
        for (int direction : new int[]{View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL}) {
            ViewGroup widget = (ViewGroup) AlphaClockWidgetProvider.buildViews(app).apply(app, new FrameLayout(app));
            TextView clock = widget.findViewById(R.id.alpha_clock_time);
            TextView status = widget.findViewById(R.id.alpha_clock_status);
            clock.setText("11:59 PM");
            measureWidget(widget, direction, 110, 48);
            Rect time = bounds(widget, clock);
            Rect timer = bounds(widget, status);
            assertFalse(Rect.intersects(time, timer));
            assertTrue(time.toString(), clock.getPaint().measureText("11:59 PM") <= time.width() + 1);
            assertTrue(timer.toString(), status.getPaint().measureText("8m 15s") <= timer.width() + 1);
            assertEquals("8m 15s left - " + title, status.getText().toString());
        }
    }

    private static void measureWidget(ViewGroup widget, int direction, int width, int height) {
        widget.setLayoutDirection(direction);
        widget.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        widget.layout(0, 0, width, height);
    }

    private static Rect bounds(ViewGroup widget, View child) {
        Rect bounds = new Rect();
        child.getDrawingRect(bounds);
        widget.offsetDescendantRectToMyCoords(child, bounds);
        assertFalse(bounds.toString(), bounds.isEmpty());
        assertTrue(bounds.toString(), new Rect(0, 0, widget.getWidth(), widget.getHeight()).contains(bounds));
        return bounds;
    }

    @Test
    public void searchWidgetBuildsAskAndVoiceLayoutCleanly() {
        RemoteViews views = AlphaSearchWidgetProvider.buildViews(app);
        assertNotNull(views);
        assertEquals(R.layout.alpha_search_widget, views.getLayoutId());

        new AlphaSearchWidgetProvider().onReceive(app, new Intent(AlphaSearchWidgetProvider.ACTION_REFRESH));
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    @Test
    public void cachedRenderUsesOnePublicationGuardFromReadThroughHostUpdate() {
        AlphaDayWidgetProvider.updateSummary(app, "Current", "Morning");
        var delivered = new java.util.ArrayList<Integer>();
        AlphaWidgetTheme.publish(app, new int[]{17, 29}, context -> {
            assertTrue(Thread.holdsLock(AlphaWidgetTheme.PUBLICATION));
            return AlphaDayWidgetProvider.buildViews(context);
        }, (ids, views) -> {
            assertTrue(Thread.holdsLock(AlphaWidgetTheme.PUBLICATION));
            TextView title = views.apply(app, new FrameLayout(app)).findViewById(R.id.alpha_day_summary);
            assertEquals("Current", title.getText().toString());
            for (int id : ids) delivered.add(id);
        });
        assertEquals(java.util.List.of(17, 29), delivered);
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    @Test
    public void permissionLossBeforeACacheOnlyRenderRetiresCountsAndRoutingButKeepsNewRemoteResults() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        var signal = AlphaCommsWidgetProvider.Source.SIGNAL;
        AlphaCommsWidgetProvider.updateSummary(app, "Signal: Prior", "Messages, Signal", 1, "Live", signal, true);
        assertEquals("SIGNAL", cache.getString("comms_unread_source", null));
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_SMS);
        View retired = AlphaCommsWidgetProvider.buildViews(app).apply(app, new FrameLayout(app));
        assertEquals(View.GONE, retired.findViewById(R.id.alpha_comms_badge).getVisibility());
        assertFalse(cache.contains("comms_unread_source"));
        assertFalse(cache.contains("comms_summary_headline"));
        assertFalse(cache.contains("comms_summary_detail"));
        assertEquals("Unavailable", cache.getString("comms_summary_status", null));
        AlphaCommsWidgetProvider.updateSummary(app, "Signal: Current", "Signal", 1, "Partial", signal, false);
        View remote = AlphaCommsWidgetProvider.buildViews(app).apply(app, new FrameLayout(app));
        assertEquals(View.VISIBLE, remote.findViewById(R.id.alpha_comms_badge).getVisibility());
        assertEquals("SIGNAL", cache.getString("comms_unread_source", null));
        assertEquals("Signal: Current", cache.getString("comms_summary_headline", null));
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

    // spec/app/home/cards.md, "Story: Open my day from a card"
    @Test
    public void namedCommsSummaryOpensOnlyItsTrustedAvailableAppAndNeverPassesPreviewData() {
        for (var source : AlphaCommsWidgetProvider.Source.values()) {
            var key = source.name().toLowerCase(Locale.ROOT);
            var appName = Character.toUpperCase(key.charAt(0)) + key.substring(1);
            AlphaCommsWidgetProvider.updateSummary(app, appName + ": Private", "Preview", 1, "Live", source);
            var target = AlphaCommsWidgetProvider.resolveTarget(cache, pkg -> true, activity -> true);
            assertEquals("ai.alphacompute.native." + key, target.packageName());
            assertEquals("ai.alphacompute.nativeapp." + key + "." + appName + "Activity", target.className());
            var intent = AlphaWidgetTheme.buildActivityIntent(target);
            assertEquals(Intent.ACTION_MAIN, intent.getAction());
            assertNull(intent.getData());
            assertFalse(intent.hasExtra("messageId"));
            assertFalse(intent.hasExtra("conversationId"));
            assertEquals(AlphaWidgetTheme.NATIVE_MESSAGES_PACKAGE, AlphaCommsWidgetProvider.resolveTarget(
                cache, AlphaWidgetTheme.NATIVE_MESSAGES_PACKAGE::equals, activity -> true
            ).packageName());
            assertEquals(AlphaWidgetTheme.NATIVE_MESSAGES_PACKAGE,
                AlphaCommsWidgetProvider.resolveTarget(cache, pkg -> true, activity -> false).packageName());
        }
        AlphaCommsWidgetProvider.updateSummary(app, "Signal: an ordinary label", "Mixed", 2, "Partial");
        assertEquals(AlphaWidgetTheme.NATIVE_MESSAGES_PACKAGE,
            AlphaCommsWidgetProvider.resolveTarget(cache, pkg -> true, activity -> true).packageName());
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
        assertEquals("No alarms", AlphaClockWidgetProvider.resolveStatusLine(app));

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

    @Test
    public void homeKeepsRealSummariesAndDoesNotPresentSyncErrorsAsContent() {
        FrameLayout parent = new FrameLayout(app);
        AlphaMailWidgetProvider.updateSummary(app, "Team review", "Riley", 10, "More results");
        var mail = AlphaMailWidgetProvider.buildViews(app).apply(app, parent);
        assertEquals("10+", ((TextView) mail.findViewById(R.id.alpha_mail_badge)).getText().toString());
        assertEquals(View.VISIBLE, mail.findViewById(R.id.alpha_mail_sender).getVisibility());
        assertEquals(View.GONE, mail.findViewById(R.id.alpha_mail_status).getVisibility());
        AlphaMailWidgetProvider.showUnavailable(app);
        AlphaMailWidgetProvider.buildViews(app).reapply(app, mail);
        assertEquals("Open Inbox", ((TextView) mail.findViewById(R.id.alpha_mail_subject)).getText().toString());
        assertEquals(View.GONE, mail.findViewById(R.id.alpha_mail_badge).getVisibility());
        assertEquals(View.GONE, mail.findViewById(R.id.alpha_mail_sender).getVisibility());
        assertEquals(View.GONE, mail.findViewById(R.id.alpha_mail_status).getVisibility());
        AlphaMailWidgetProvider.updateSummary(app, "Inbox clear", "No unread mail", 0, "Synced");
        AlphaMailWidgetProvider.buildViews(app).reapply(app, mail);
        assertEquals("Inbox clear", ((TextView) mail.findViewById(R.id.alpha_mail_subject)).getText().toString());
        assertEquals(View.GONE, mail.findViewById(R.id.alpha_mail_sender).getVisibility());
        assertEquals(View.GONE, mail.findViewById(R.id.alpha_mail_status).getVisibility());

        AlphaDayWidgetProvider.updateSummary(app, null, "Schedule incomplete", null);
        var day = AlphaDayWidgetProvider.buildViews(app).apply(app, parent);
        assertEquals(View.GONE, day.findViewById(R.id.alpha_day_meta).getVisibility());
        AlphaDayWidgetProvider.updateSummary(app, "Lunch", "12:30 PM - Reminders unavailable", "12:30 PM");
        AlphaDayWidgetProvider.buildViews(app).reapply(app, day);
        assertEquals("12:30 PM", ((TextView) day.findViewById(R.id.alpha_day_meta)).getText().toString());
        assertEquals(View.VISIBLE, day.findViewById(R.id.alpha_day_meta).getVisibility());
        AlphaCommsWidgetProvider.updateSummary(app, "Family", "Messages, Telegram, Signal", 3, "Partial");
        var comms = AlphaCommsWidgetProvider.buildViews(app).apply(app, parent);
        assertEquals("3+", ((TextView) comms.findViewById(R.id.alpha_comms_badge)).getText().toString());
        assertEquals(View.GONE, comms.findViewById(R.id.alpha_comms_status).getVisibility());
        assertEquals(View.GONE, comms.findViewById(R.id.alpha_comms_detail).getVisibility());
        AlphaCommsWidgetProvider.updateSummary(app, "Messages", "Messages (1)", 1, "Live");
        AlphaCommsWidgetProvider.buildViews(app).reapply(app, comms);
        assertEquals("Messages", ((TextView) comms.findViewById(R.id.alpha_comms_headline)).getText().toString());
        assertEquals("1", ((TextView) comms.findViewById(R.id.alpha_comms_badge)).getText().toString());
        assertEquals(View.GONE, comms.findViewById(R.id.alpha_comms_detail).getVisibility());
        assertEquals(AlphaWidgetTheme.NATIVE_MESSAGES_PACKAGE,
            AlphaCommsWidgetProvider.resolveTarget(cache, pkg -> true, activity -> true).packageName());
        assertEquals("99+", AlphaWidgetTheme.formatUnreadBadge(121, true));
        assertEquals("", AlphaWidgetTheme.formatUnreadBadge(0, true));
    }

    @Test
    public void allSixMinimalWidgetsInflateCleanlyThroughRemoteViewsAndBindStructuredFields() {
        FrameLayout parent = new FrameLayout(app);

        View dayDefault = AlphaDayWidgetProvider.buildViews(app).apply(app, parent);
        assertNotNull(dayDefault.findViewById(R.id.alpha_day_date_tile));
        TextView dayDow = dayDefault.findViewById(R.id.alpha_day_badge_dow);
        TextView dayNum = dayDefault.findViewById(R.id.alpha_day_badge_num);
        TextView daySummary = dayDefault.findViewById(R.id.alpha_day_summary);
        TextView dayMeta = dayDefault.findViewById(R.id.alpha_day_meta);
        assertFalse(dayDow.getText().toString().isBlank());
        assertFalse(dayNum.getText().toString().isBlank());
        assertEquals(BuildConfig.ALPHA_CORE_HEADLESS ? "Open Calendar" : "Nothing scheduled", daySummary.getText().toString());
        assertEquals(View.GONE, dayMeta.getVisibility());
        assertEquals(View.GONE, dayDefault.findViewById(R.id.alpha_day_weekday).getVisibility());
        assertEquals(View.GONE, dayDefault.findViewById(R.id.alpha_day_date).getVisibility());

        AlphaDayWidgetProvider.updateSummary(app, "Product review", "2:30 PM - Studio B");
        View dayLive = AlphaDayWidgetProvider.buildViews(app).apply(app, parent);
        assertEquals("Product review", ((TextView) dayLive.findViewById(R.id.alpha_day_summary)).getText().toString());
        assertEquals("2:30 PM - Studio B", ((TextView) dayLive.findViewById(R.id.alpha_day_meta)).getText().toString());
        assertEquals(View.VISIBLE, dayLive.findViewById(R.id.alpha_day_meta).getVisibility());

        View commsEmpty = AlphaCommsWidgetProvider.buildViews(app).apply(app, parent);
        assertEquals(BuildConfig.ALPHA_CORE_HEADLESS ? "Open messages" : "No new messages",
            ((TextView) commsEmpty.findViewById(R.id.alpha_comms_headline)).getText().toString());
        assertEquals(View.GONE, commsEmpty.findViewById(R.id.alpha_comms_eyebrow).getVisibility());
        assertEquals(View.GONE, commsEmpty.findViewById(R.id.alpha_comms_detail).getVisibility());
        assertEquals(View.GONE, commsEmpty.findViewById(R.id.alpha_comms_status).getVisibility());
        assertEquals(View.GONE, commsEmpty.findViewById(R.id.alpha_comms_badge).getVisibility());

        AlphaCommsWidgetProvider.updateSummary(app, "Nubs", "Meet at 5", 3, "Signal");
        View commsView = AlphaCommsWidgetProvider.buildViews(app).apply(app, parent);
        assertNotNull(commsView.findViewById(R.id.alpha_comms_icon_plate));
        assertEquals("3", ((TextView) commsView.findViewById(R.id.alpha_comms_badge)).getText().toString());
        assertEquals(View.VISIBLE, commsView.findViewById(R.id.alpha_comms_badge).getVisibility());
        assertEquals("Signal", ((TextView) commsView.findViewById(R.id.alpha_comms_status)).getText().toString());
        assertEquals(View.VISIBLE, commsView.findViewById(R.id.alpha_comms_status).getVisibility());
        assertEquals("Nubs", ((TextView) commsView.findViewById(R.id.alpha_comms_headline)).getText().toString());
        assertEquals("Meet at 5", ((TextView) commsView.findViewById(R.id.alpha_comms_detail)).getText().toString());
        assertEquals(View.VISIBLE, commsView.findViewById(R.id.alpha_comms_detail).getVisibility());

        View mailEmpty = AlphaMailWidgetProvider.buildViews(app).apply(app, parent);
        assertEquals(BuildConfig.ALPHA_CORE_HEADLESS ? "Open Inbox" : "Inbox clear",
            ((TextView) mailEmpty.findViewById(R.id.alpha_mail_subject)).getText().toString());
        assertEquals(View.GONE, mailEmpty.findViewById(R.id.alpha_mail_eyebrow).getVisibility());
        assertEquals(View.GONE, mailEmpty.findViewById(R.id.alpha_mail_sender).getVisibility());
        assertEquals(View.GONE, mailEmpty.findViewById(R.id.alpha_mail_status).getVisibility());

        AlphaMailWidgetProvider.updateSummary(app, "Release cut ready", "ops@alphacompute.ai", 5, "2m ago");
        View mailView = AlphaMailWidgetProvider.buildViews(app).apply(app, parent);
        assertNotNull(mailView.findViewById(R.id.alpha_mail_icon_plate));
        assertEquals("5", ((TextView) mailView.findViewById(R.id.alpha_mail_badge)).getText().toString());
        assertEquals("Release cut ready", ((TextView) mailView.findViewById(R.id.alpha_mail_subject)).getText().toString());
        assertEquals("ops@alphacompute.ai", ((TextView) mailView.findViewById(R.id.alpha_mail_sender)).getText().toString());
        assertEquals(View.VISIBLE, mailView.findViewById(R.id.alpha_mail_sender).getVisibility());

        View clockEmpty = AlphaClockWidgetProvider.buildViews(app).apply(app, parent);
        assertNotNull(clockEmpty.findViewById(R.id.alpha_clock_date));
        assertEquals(View.GONE, clockEmpty.findViewById(R.id.alpha_clock_date).getVisibility());
        assertNotNull(clockEmpty.findViewById(R.id.alpha_clock_time));
        assertEquals("No alarms", ((TextView) clockEmpty.findViewById(R.id.alpha_clock_status)).getText().toString());

        AlphaClockWidgetProvider.updateSummary(app, "08:15 left", "Espresso timer");
        View clockView = AlphaClockWidgetProvider.buildViews(app).apply(app, parent);
        assertEquals("08:15 left - Espresso timer", ((TextView) clockView.findViewById(R.id.alpha_clock_status)).getText().toString());

        View briefEmpty = AlphaBriefWidgetProvider.buildViews(app).apply(app, parent);
        assertEquals("No brief yet", ((TextView) briefEmpty.findViewById(R.id.alpha_brief_summary)).getText().toString());
        assertEquals(View.GONE, briefEmpty.findViewById(R.id.alpha_brief_eyebrow).getVisibility());
        assertEquals(View.GONE, briefEmpty.findViewById(R.id.alpha_brief_detail).getVisibility());
        assertEquals(View.GONE, briefEmpty.findViewById(R.id.alpha_brief_status).getVisibility());

        AlphaBriefWidgetProvider.updateSummary(app, "2 meetings, 1 reminder", "Review Pixel 10a notes", "Ran 7:00 AM");
        View briefView = AlphaBriefWidgetProvider.buildViews(app).apply(app, parent);
        assertNotNull(briefView.findViewById(R.id.alpha_brief_icon_plate));
        assertEquals("2 meetings, 1 reminder", ((TextView) briefView.findViewById(R.id.alpha_brief_summary)).getText().toString());
        assertEquals("Ran 7:00 AM", ((TextView) briefView.findViewById(R.id.alpha_brief_status)).getText().toString());
        assertEquals(View.VISIBLE, briefView.findViewById(R.id.alpha_brief_status).getVisibility());

        View searchView = AlphaSearchWidgetProvider.buildViews(app).apply(app, parent);
        assertNotNull(searchView.findViewById(R.id.alpha_search_mark_plate));
        assertNotNull(searchView.findViewById(R.id.alpha_search_widget_mic));
    }
}

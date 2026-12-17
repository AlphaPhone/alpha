package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync;
import android.Manifest;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.view.View;
import android.widget.RemoteViews;
import androidx.core.content.ContextCompat;
import java.util.function.Predicate;

/** Native Alpha Comms widget summarizing Messages, Calls, Telegram, Slack, and Signal. */
public final class AlphaCommsWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.COMMS_REFRESH";
    public static final String ACTION_OPEN_COMMS = "ai.alphacompute.alphaphone.widget.COMMS_OPEN";

    private static final String KEY_HEADLINE = "comms_summary_headline";
    private static final String KEY_DETAIL = "comms_summary_detail";
    private static final String KEY_STATUS = "comms_summary_status";
    private static final String KEY_UNREAD_COUNT = "comms_unread_count";
    private static final String KEY_MESSAGES = "comms_includes_messages";
    private static final String KEY_SOURCE = "comms_unread_source";

    // spec/app/home/cards.md, "Story: Open my day from a card"
    public enum Source {
        TELEGRAM("ai.alphacompute.native.telegram", "ai.alphacompute.nativeapp.telegram.TelegramActivity"),
        SIGNAL("ai.alphacompute.native.signal", "ai.alphacompute.nativeapp.signal.SignalActivity"),
        SLACK("ai.alphacompute.native.slack", "ai.alphacompute.nativeapp.slack.SlackActivity");

        private final AlphaWidgetTheme.LaunchTarget target;

        Source(String app, String activity) {
            target = new AlphaWidgetTheme.LaunchTarget(app, activity, Intent.ACTION_MAIN, "comms-widget", false);
        }
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        AlphaWidgetTheme.publish(context, appWidgetIds, AlphaCommsWidgetProvider::buildViews, manager::updateAppWidget);
        AlphaHeadlessWidgetSync.onWidgetUpdate(context);
    }

    @Override public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent == null) return;
        String action = intent.getAction();
        if (ACTION_REFRESH.equals(action)) {
            refreshAll(context);
        } else if (ACTION_OPEN_COMMS.equals(action)) {
            retireRevokedMessages(context);
            AlphaWidgetTheme.LaunchTarget target = resolveTarget(context);
            AlphaWidgetTheme.launchOrFallbackOverlay(context, target, "comms-widget", false);
        }
    }

    /** Persists a bounded comms summary headline and refreshes all active Alpha Comms widgets. */
    public static void updateSummary(Context context, String headline, String detail) {
        updateSummary(context, headline, detail, 0, null);
    }

    /** Persists a bounded comms summary with unread badge count and status meta, then refreshes widgets. */
    public static void updateSummary(
        Context context,
        String headline,
        String detail,
        int unreadCount,
        String channelStatus
    ) {
        updateSummary(context, headline, detail, unreadCount, channelStatus, null);
    }

    public static void updateSummary(
        Context context, String headline, String detail, int unreadCount, String channelStatus, Source source
    ) {
        updateSummary(context, headline, detail, unreadCount, channelStatus, source, false);
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    public static void updateSummary(
        Context context, String headline, String detail, int unreadCount, String channelStatus, Source source, boolean includesMessages
    ) {
        if (context == null) return;
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            if (includesMessages && !canReadMessages(context)) {
                store(context, null, null, 0, "Unavailable", null, false);
            } else {
                store(context, headline, detail, unreadCount, channelStatus, source, includesMessages);
            }
            refreshAll(context);
        }
    }

    private static void store(
        Context context, String headline, String detail, int unreadCount, String channelStatus, Source source, boolean includesMessages
    ) {
        SharedPreferences.Editor editor = context
            .getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE)
            .edit();
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_HEADLINE, headline, AlphaWidgetTheme.MAX_HEADLINE_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_DETAIL, detail, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_STATUS, channelStatus, AlphaWidgetTheme.MAX_STATUS_CHARS);
        editor.putBoolean(KEY_MESSAGES, includesMessages);
        editor.putInt(KEY_UNREAD_COUNT, Math.max(0, unreadCount));
        editor.putString(KEY_SOURCE, source != null && unreadCount > 0 && headline != null && !headline.isBlank()
            ? source.name() : null);
        editor.apply();
    }

    public static boolean canReadMessages(Context context) {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    public static void retireRevokedMessages(Context context) {
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            if (clearRevoked(context)) refreshAll(context);
        }
    }

    private static boolean clearRevoked(Context context) {
        var cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        boolean hasCachedUnread = BuildConfig.ALPHA_CORE_HEADLESS && cache.contains(KEY_UNREAD_COUNT);
        if (!cache.getBoolean(KEY_MESSAGES, hasCachedUnread) || canReadMessages(context)) return false;
        store(context, null, null, 0, "Unavailable", null, false);
        return true;
    }

    /** Re-renders all placed instances of {@link AlphaCommsWidgetProvider}. */
    public static void refreshAll(Context context) {
        AlphaWidgetTheme.refreshProvider(context, AlphaCommsWidgetProvider.class, AlphaCommsWidgetProvider::buildViews);
    }

    private static AlphaWidgetTheme.LaunchTarget resolveTarget(Context context) {
        var cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        return resolveTarget(cache, pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg), target -> {
            try {
                var component = new ComponentName(target.packageName(), target.className());
                var activity = context.getPackageManager().getActivityInfo(component, 0);
                return activity.exported && activity.enabled && activity.applicationInfo.enabled && activity.permission == null;
            } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
                return false;
            }
        });
    }

    static AlphaWidgetTheme.LaunchTarget resolveTarget(
        SharedPreferences cache, Predicate<String> trusted, Predicate<AlphaWidgetTheme.LaunchTarget> available
    ) {
        String selected = cache.getString(KEY_SOURCE, null);
        if (selected != null && cache.getInt(KEY_UNREAD_COUNT, 0) > 0 && cache.contains(KEY_HEADLINE)) {
            for (Source source : Source.values()) {
                if (source.name().equals(selected) && trusted.test(source.target.packageName()) && available.test(source.target)) {
                    return source.target;
                }
            }
        }
        return AlphaWidgetTheme.resolveCommsTarget(trusted);
    }

    static RemoteViews buildViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.alpha_comms_widget);
        AlphaWidgetTheme.WidgetPalette palette = AlphaWidgetTheme.resolve(context);
        views.setInt(R.id.alpha_comms_widget_root, "setBackgroundResource", palette.dayBackgroundRes());
        views.setInt(R.id.alpha_comms_icon_plate, "setBackgroundResource", palette.iconPlateBackgroundRes());
        views.setInt(R.id.alpha_comms_widget_icon, "setColorFilter", palette.iconTintColor());
        views.setTextColor(R.id.alpha_comms_eyebrow, palette.mutedColor());
        views.setTextColor(R.id.alpha_comms_status, palette.mutedColor());
        views.setTextColor(R.id.alpha_comms_headline, palette.foregroundColor());
        views.setTextColor(R.id.alpha_comms_detail, palette.mutedColor());

        clearRevoked(context);
        SharedPreferences cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        int unreadCount = cache.getInt(KEY_UNREAD_COUNT, 0);
        String status = cache.getString(KEY_STATUS, null);
        boolean syncStatus = "Partial".equals(status) || "Unavailable".equals(status) || "Live".equals(status);
        if (!syncStatus && status != null && !status.isBlank()) {
            views.setTextViewText(R.id.alpha_comms_status, status);
            views.setViewVisibility(R.id.alpha_comms_status, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.alpha_comms_status, View.GONE);
        }

        views.setTextViewText(
            R.id.alpha_comms_headline,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_HEADLINE,
                BuildConfig.ALPHA_CORE_HEADLESS
                    ? AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_comms_widget_open, "Open messages")
                    : AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_comms_widget_default_headline, "No new messages")
            )
        );
        views.setViewVisibility(R.id.alpha_comms_eyebrow, View.GONE);
        String detail = cache.getString(KEY_DETAIL, null);
        if (!syncStatus && detail != null && !detail.isBlank()) {
            views.setTextViewText(R.id.alpha_comms_detail, detail);
            views.setViewVisibility(R.id.alpha_comms_detail, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.alpha_comms_detail, View.GONE);
        }

        String badge = AlphaWidgetTheme.formatUnreadBadge(unreadCount, "Partial".equals(status));
        if (badge.isEmpty()) {
            views.setViewVisibility(R.id.alpha_comms_badge, View.GONE);
        } else {
            views.setTextViewText(R.id.alpha_comms_badge, badge);
            views.setViewVisibility(R.id.alpha_comms_badge, View.VISIBLE);
        }

        AlphaWidgetTheme.LaunchTarget nativeTarget = resolveTarget(context);
        Intent fallbackBroadcast = new Intent(context, AlphaCommsWidgetProvider.class).setAction(ACTION_OPEN_COMMS);
        PendingIntent pendingOpen = AlphaWidgetTheme.buildPendingIntent(context, 301, nativeTarget, fallbackBroadcast);
        views.setOnClickPendingIntent(R.id.alpha_comms_widget_root, pendingOpen);
        return views;
    }
}

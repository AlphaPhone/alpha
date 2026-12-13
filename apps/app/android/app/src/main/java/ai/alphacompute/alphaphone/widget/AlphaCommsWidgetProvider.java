package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;

/** Native Alpha Comms widget summarizing Messages, Calls, Telegram, Slack, and Signal. */
public final class AlphaCommsWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.COMMS_REFRESH";
    public static final String ACTION_OPEN_COMMS = "ai.alphacompute.alphaphone.widget.COMMS_OPEN";

    private static final String KEY_HEADLINE = "comms_summary_headline";
    private static final String KEY_DETAIL = "comms_summary_detail";
    private static final String KEY_STATUS = "comms_summary_status";
    private static final String KEY_UNREAD_COUNT = "comms_unread_count";

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        var views = buildViews(context);
        for (int widgetId : appWidgetIds) {
            manager.updateAppWidget(widgetId, views);
        }
        AlphaHeadlessWidgetSync.onWidgetUpdate(context);
    }

    @Override public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent == null) return;
        String action = intent.getAction();
        if (ACTION_REFRESH.equals(action)) {
            refreshAll(context);
        } else if (ACTION_OPEN_COMMS.equals(action)) {
            AlphaWidgetTheme.LaunchTarget target = AlphaWidgetTheme.resolveCommsTarget(
                pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
            );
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
        if (context == null) return;
        SharedPreferences.Editor editor = context
            .getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE)
            .edit();
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_HEADLINE, headline, AlphaWidgetTheme.MAX_HEADLINE_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_DETAIL, detail, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_STATUS, channelStatus, AlphaWidgetTheme.MAX_STATUS_CHARS);
        editor.putInt(KEY_UNREAD_COUNT, Math.max(0, unreadCount));
        editor.apply();
        refreshAll(context);
    }

    /** Re-renders all placed instances of {@link AlphaCommsWidgetProvider}. */
    public static void refreshAll(Context context) {
        AlphaWidgetTheme.refreshProvider(context, AlphaCommsWidgetProvider.class, AlphaCommsWidgetProvider::buildViews);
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

        AlphaWidgetTheme.LaunchTarget nativeTarget = AlphaWidgetTheme.resolveCommsTarget(
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent fallbackBroadcast = new Intent(context, AlphaCommsWidgetProvider.class).setAction(ACTION_OPEN_COMMS);
        PendingIntent pendingOpen = AlphaWidgetTheme.buildPendingIntent(context, 301, nativeTarget, fallbackBroadcast);
        views.setOnClickPendingIntent(R.id.alpha_comms_widget_root, pendingOpen);
        return views;
    }
}

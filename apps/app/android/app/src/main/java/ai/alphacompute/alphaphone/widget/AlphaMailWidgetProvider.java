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

/** Native Alpha Inbox widget displaying latest unread email summary and unread count. */
public final class AlphaMailWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.MAIL_REFRESH";
    public static final String ACTION_OPEN_MAIL = "ai.alphacompute.alphaphone.widget.MAIL_OPEN";

    private static final String KEY_SUBJECT = "mail_summary_subject";
    private static final String KEY_SENDER = "mail_summary_sender";
    private static final String KEY_STATUS = "mail_summary_status";
    private static final String KEY_UNREAD_COUNT = "mail_unread_count";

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
        } else if (ACTION_OPEN_MAIL.equals(action)) {
            AlphaWidgetTheme.LaunchTarget target = AlphaWidgetTheme.resolveMailTarget(
                pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
            );
            AlphaWidgetTheme.launchOrFallbackOverlay(context, target, "mail-widget", false);
        }
    }

    /** Persists a bounded latest email summary and refreshes all active Alpha Inbox widgets. */
    public static void updateSummary(Context context, String subject, String sender) {
        updateSummary(context, subject, sender, 0, null);
    }

    public static void showUnavailable(Context context) {
        updateSummary(context, null, null, 0,
            AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_mail_widget_unavailable, "Mail unavailable"));
    }

    /** Persists a bounded latest email summary with unread count and status meta, then refreshes widgets. */
    public static void updateSummary(
        Context context,
        String subject,
        String sender,
        int unreadCount,
        String updatedStatus
    ) {
        if (context == null) return;
        SharedPreferences.Editor editor = context
            .getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE)
            .edit();
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_SUBJECT, subject, AlphaWidgetTheme.MAX_HEADLINE_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_SENDER, sender, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_STATUS, updatedStatus, AlphaWidgetTheme.MAX_STATUS_CHARS);
        editor.putInt(KEY_UNREAD_COUNT, Math.max(0, unreadCount));
        editor.apply();
        refreshAll(context);
    }

    /** Re-renders all placed instances of {@link AlphaMailWidgetProvider}. */
    public static void refreshAll(Context context) {
        AlphaWidgetTheme.refreshProvider(context, AlphaMailWidgetProvider.class, AlphaMailWidgetProvider::buildViews);
    }

    static RemoteViews buildViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.alpha_mail_widget);
        AlphaWidgetTheme.WidgetPalette palette = AlphaWidgetTheme.resolve(context);
        views.setInt(R.id.alpha_mail_widget_root, "setBackgroundResource", palette.dayBackgroundRes());
        views.setInt(R.id.alpha_mail_icon_plate, "setBackgroundResource", palette.iconPlateBackgroundRes());
        views.setInt(R.id.alpha_mail_widget_icon, "setColorFilter", palette.iconTintColor());
        views.setTextColor(R.id.alpha_mail_eyebrow, palette.mutedColor());
        views.setTextColor(R.id.alpha_mail_status, palette.mutedColor());
        views.setTextColor(R.id.alpha_mail_subject, palette.foregroundColor());
        views.setTextColor(R.id.alpha_mail_sender, palette.mutedColor());

        SharedPreferences cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        int unreadCount = cache.getInt(KEY_UNREAD_COUNT, 0);
        String status = cache.getString(KEY_STATUS, null);
        boolean unavailable = AlphaWidgetTheme.stringOrFallback(context,
            R.string.alpha_mail_widget_unavailable, "Mail unavailable").equals(status);
        boolean more = "More results".equals(status);
        if (status != null && !status.isBlank() && !unavailable && !more && !"Synced".equals(status)) {
            views.setTextViewText(R.id.alpha_mail_status, status);
            views.setViewVisibility(R.id.alpha_mail_status, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.alpha_mail_status, View.GONE);
        }

        views.setTextViewText(
            R.id.alpha_mail_subject,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_SUBJECT,
                BuildConfig.ALPHA_CORE_HEADLESS || unavailable
                    ? AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_mail_widget_open, "Open Inbox")
                    : AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_mail_widget_default_subject, "Inbox clear")
            )
        );
        views.setViewVisibility(R.id.alpha_mail_eyebrow, View.GONE);
        String sender = cache.getString(KEY_SENDER, null);
        if (sender != null && !sender.isBlank() && (unreadCount > 0 || status == null)) {
            views.setTextViewText(R.id.alpha_mail_sender, sender);
            views.setViewVisibility(R.id.alpha_mail_sender, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.alpha_mail_sender, View.GONE);
        }

        String badge = AlphaWidgetTheme.formatUnreadBadge(unreadCount, more);
        if (badge.isEmpty()) {
            views.setViewVisibility(R.id.alpha_mail_badge, View.GONE);
        } else {
            views.setTextViewText(R.id.alpha_mail_badge, badge);
            views.setViewVisibility(R.id.alpha_mail_badge, View.VISIBLE);
        }

        AlphaWidgetTheme.LaunchTarget nativeTarget = AlphaWidgetTheme.resolveMailTarget(
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent fallbackBroadcast = new Intent(context, AlphaMailWidgetProvider.class).setAction(ACTION_OPEN_MAIL);
        PendingIntent pendingOpen = AlphaWidgetTheme.buildPendingIntent(context, 401, nativeTarget, fallbackBroadcast);
        views.setOnClickPendingIntent(R.id.alpha_mail_widget_root, pendingOpen);
        return views;
    }
}

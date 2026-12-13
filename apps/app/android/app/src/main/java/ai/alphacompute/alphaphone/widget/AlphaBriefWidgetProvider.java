package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.R;
import android.app.PendingIntent;
import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;

/** Native Alpha Brief widget summarizing the latest daily brief. */
public final class AlphaBriefWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.BRIEF_REFRESH";
    public static final String ACTION_OPEN_BRIEF = "ai.alphacompute.alphaphone.widget.BRIEF_OPEN";

    private static final String KEY_SUMMARY = "brief_summary_headline";
    private static final String KEY_DETAIL = "brief_summary_detail";
    private static final String KEY_VISIBLE_DETAIL = "brief_visible_detail";
    private static final String KEY_STATUS = "brief_summary_status";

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
        } else if (ACTION_OPEN_BRIEF.equals(action)) {
            AlphaWidgetTheme.LaunchTarget target = AlphaWidgetTheme.resolveBriefTarget(
                pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
            );
            AlphaWidgetTheme.launchOrFallbackOverlay(context, target, "brief-widget", false);
        }
    }

    /** Persists a bounded daily brief summary and refreshes all active Alpha Brief widgets. */
    public static void updateSummary(Context context, String summary, String detail) {
        updateSummary(context, summary, detail, null);
    }

    /** Persists a bounded daily brief summary with status metadata and refreshes all active widgets. */
    public static void updateSummary(Context context, String summary, String detail, String statusMeta) {
        updateSummary(context, summary, detail, statusMeta, detail);
    }

    public static void updateSummary(Context context, String summary, String detail, String statusMeta, String displayDetail) {
        if (context == null) return;
        SharedPreferences.Editor editor = context
            .getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE)
            .edit();
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_SUMMARY, summary, AlphaWidgetTheme.MAX_HEADLINE_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_DETAIL, detail, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_STATUS, statusMeta, AlphaWidgetTheme.MAX_STATUS_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_VISIBLE_DETAIL, displayDetail, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        editor.apply();
        refreshAll(context);
    }

    /** Re-renders all placed instances of {@link AlphaBriefWidgetProvider}. */
    public static void refreshAll(Context context) {
        AlphaWidgetTheme.refreshProvider(context, AlphaBriefWidgetProvider.class, AlphaBriefWidgetProvider::buildViews);
    }

    static RemoteViews buildViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.alpha_brief_widget);
        AlphaWidgetTheme.WidgetPalette palette = AlphaWidgetTheme.resolve(context);
        views.setInt(R.id.alpha_brief_widget_root, "setBackgroundResource", palette.dayBackgroundRes());
        views.setInt(R.id.alpha_brief_icon_plate, "setBackgroundResource", palette.iconPlateBackgroundRes());
        views.setInt(R.id.alpha_brief_widget_icon, "setColorFilter", palette.iconTintColor());
        views.setTextColor(R.id.alpha_brief_eyebrow, palette.mutedColor());
        views.setTextColor(R.id.alpha_brief_status, palette.mutedColor());
        views.setTextColor(R.id.alpha_brief_summary, palette.foregroundColor());
        views.setTextColor(R.id.alpha_brief_detail, palette.mutedColor());

        SharedPreferences cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        String status = cache.getString(KEY_STATUS, null);
        boolean syncStatus = "Partial".equals(status) || "Unavailable".equals(status) || "Synced".equals(status);
        if (!syncStatus && status != null && !status.isBlank()) {
            views.setTextViewText(R.id.alpha_brief_status, status);
            views.setViewVisibility(R.id.alpha_brief_status, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.alpha_brief_status, View.GONE);
        }

        views.setTextViewText(
            R.id.alpha_brief_summary,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_SUMMARY,
                AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_brief_widget_default_summary, "No brief yet")
            )
        );
        views.setViewVisibility(R.id.alpha_brief_eyebrow, View.GONE);
        String detail = cache.getString(KEY_VISIBLE_DETAIL, null);
        if (detail != null && !detail.isBlank()) {
            views.setTextViewText(R.id.alpha_brief_detail, detail);
            views.setViewVisibility(R.id.alpha_brief_detail, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.alpha_brief_detail, View.GONE);
        }

        AlphaWidgetTheme.LaunchTarget nativeTarget = AlphaWidgetTheme.resolveBriefTarget(
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent fallbackBroadcast = new Intent(context, AlphaBriefWidgetProvider.class).setAction(ACTION_OPEN_BRIEF);
        PendingIntent pendingOpen = AlphaWidgetTheme.buildPendingIntent(context, 601, nativeTarget, fallbackBroadcast);
        views.setOnClickPendingIntent(R.id.alpha_brief_widget_root, pendingOpen);
        return views;
    }
}

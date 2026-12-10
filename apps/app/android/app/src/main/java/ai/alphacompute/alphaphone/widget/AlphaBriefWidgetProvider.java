package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.R;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

/** Native Alpha Brief widget summarizing the daily brief, notes, and reminders. */
public final class AlphaBriefWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.BRIEF_REFRESH";
    public static final String ACTION_OPEN_BRIEF = "ai.alphacompute.alphaphone.widget.BRIEF_OPEN";

    private static final String KEY_SUMMARY = "brief_summary_headline";
    private static final String KEY_DETAIL = "brief_summary_detail";
    private static final String KEY_STATUS = "brief_summary_status";

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int widgetId : appWidgetIds) {
            manager.updateAppWidget(widgetId, buildViews(context));
        }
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
        if (context == null) return;
        SharedPreferences.Editor editor = context
            .getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE)
            .edit();
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_SUMMARY, summary, AlphaWidgetTheme.MAX_HEADLINE_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_DETAIL, detail, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_STATUS, statusMeta, AlphaWidgetTheme.MAX_STATUS_CHARS);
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
        views.setInt(R.id.alpha_brief_status, "setBackgroundResource", palette.chipBackgroundRes());
        views.setInt(R.id.alpha_brief_widget_icon, "setColorFilter", palette.accentColor());
        views.setImageViewResource(R.id.alpha_brief_divider, palette.dividerDrawableRes());
        views.setInt(R.id.alpha_brief_footer_dot, "setColorFilter", palette.accentColor());
        views.setInt(R.id.alpha_brief_footer_chevron, "setColorFilter", palette.mutedColor());
        views.setTextColor(R.id.alpha_brief_eyebrow, palette.foregroundColor());
        views.setTextColor(R.id.alpha_brief_status, palette.mutedColor());
        views.setTextColor(R.id.alpha_brief_summary, palette.foregroundColor());
        views.setTextColor(R.id.alpha_brief_detail, palette.mutedColor());
        views.setTextColor(R.id.alpha_brief_footer_label, palette.mutedColor());

        SharedPreferences cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        views.setTextViewText(
            R.id.alpha_brief_status,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_STATUS,
                AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_brief_widget_default_status, "Notes & Reminders")
            )
        );
        views.setTextViewText(
            R.id.alpha_brief_summary,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_SUMMARY,
                AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_brief_widget_default_summary, "Your daily brief")
            )
        );
        views.setTextViewText(
            R.id.alpha_brief_detail,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_DETAIL,
                AlphaWidgetTheme.stringOrFallback(
                    context,
                    R.string.alpha_brief_widget_default_detail,
                    "Pinned notes, reminders, and morning summaries"
                )
            )
        );

        AlphaWidgetTheme.LaunchTarget nativeTarget = AlphaWidgetTheme.resolveBriefTarget(
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent fallbackBroadcast = new Intent(context, AlphaBriefWidgetProvider.class).setAction(ACTION_OPEN_BRIEF);
        PendingIntent pendingOpen = AlphaWidgetTheme.buildPendingIntent(context, 601, nativeTarget, fallbackBroadcast);
        views.setOnClickPendingIntent(R.id.alpha_brief_widget_root, pendingOpen);
        return views;
    }
}

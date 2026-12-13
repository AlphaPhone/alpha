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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Native Alpha Day widget styled after OG HomeAgendaCard with date badge and schedule readout. */
public final class AlphaDayWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.DAY_REFRESH";
    public static final String ACTION_OPEN_DAY = "ai.alphacompute.alphaphone.widget.DAY_OPEN";
    public static final String ACTION_OPEN_ASK = "ai.alphacompute.alphaphone.widget.DAY_ASK";

    private static final String KEY_SUMMARY_TITLE = "day_summary_title";
    private static final String KEY_SUMMARY_SUBTITLE = "day_summary_subtitle";
    private static final String KEY_VISIBLE_META = "day_visible_meta";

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
        } else if (ACTION_OPEN_DAY.equals(action)) {
            AlphaWidgetTheme.LaunchTarget target = AlphaWidgetTheme.resolveDayTarget(
                pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
            );
            AlphaWidgetTheme.launchOrFallbackOverlay(context, target, "day-widget", false);
        } else if (ACTION_OPEN_ASK.equals(action)) {
            AlphaWidgetTheme.LaunchTarget target = AlphaWidgetTheme.resolveSearchTarget(
                false,
                pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
            );
            AlphaWidgetTheme.launchOrFallbackOverlay(context, target, "day-widget-ask", false);
        }
    }

    /** Persists a bounded day-summary card headline and refreshes all active Alpha Day widgets. */
    public static void updateSummary(Context context, String title, String subtitle) {
        updateSummary(context, title, subtitle, subtitle);
    }

    public static void updateSummary(Context context, String title, String subtitle, String displayMeta) {
        if (context == null) return;
        SharedPreferences.Editor editor = context
            .getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE)
            .edit();
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_SUMMARY_TITLE, title, AlphaWidgetTheme.MAX_HEADLINE_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_SUMMARY_SUBTITLE, subtitle, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_VISIBLE_META, displayMeta, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        editor.apply();
        refreshAll(context);
    }

    /** Re-renders all placed instances of {@link AlphaDayWidgetProvider}. */
    public static void refreshAll(Context context) {
        AlphaWidgetTheme.refreshProvider(context, AlphaDayWidgetProvider.class, AlphaDayWidgetProvider::buildViews);
    }

    static RemoteViews buildViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.alpha_day_widget);
        AlphaWidgetTheme.WidgetPalette palette = AlphaWidgetTheme.resolve(context);
        views.setInt(R.id.alpha_day_widget_root, "setBackgroundResource", palette.agendaBackgroundRes());
        views.setInt(R.id.alpha_day_date_tile, "setBackgroundResource", palette.dayTileBackgroundRes());
        views.setTextColor(R.id.alpha_day_badge_dow, palette.dayTileSecondaryColor());
        views.setTextColor(R.id.alpha_day_badge_num, palette.dayTilePrimaryColor());
        views.setTextColor(R.id.alpha_day_weekday, palette.agendaSecondaryColor());
        views.setTextColor(R.id.alpha_day_date, palette.agendaSecondaryColor());
        views.setTextColor(R.id.alpha_day_summary, palette.agendaPrimaryColor());
        views.setTextColor(R.id.alpha_day_meta, palette.agendaSecondaryColor());

        Date now = new Date();
        Locale locale = Locale.getDefault();
        String shortDow = new SimpleDateFormat("EEE", locale).format(now).toUpperCase(locale);
        String dayNum = new SimpleDateFormat("d", locale).format(now);
        String weekday = new SimpleDateFormat("EEEE", locale).format(now);
        String dateText = new SimpleDateFormat("MMM d", locale).format(now);
        SharedPreferences cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);

        views.setTextViewText(R.id.alpha_day_badge_dow, shortDow);
        views.setTextViewText(R.id.alpha_day_badge_num, dayNum);
        views.setTextViewText(R.id.alpha_day_weekday, weekday);
        views.setTextViewText(R.id.alpha_day_date, dateText);
        views.setTextViewText(
            R.id.alpha_day_summary,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_SUMMARY_TITLE,
                BuildConfig.ALPHA_CORE_HEADLESS
                    ? AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_day_widget_open, "Open Calendar")
                    : AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_day_widget_default_summary, "Nothing scheduled")
            )
        );
        String meta = cache.getString(KEY_VISIBLE_META, null);
        views.setViewVisibility(R.id.alpha_day_weekday, View.GONE);
        views.setViewVisibility(R.id.alpha_day_date, View.GONE);
        if (meta != null && !meta.isBlank()) {
            views.setTextViewText(R.id.alpha_day_meta, meta);
            views.setViewVisibility(R.id.alpha_day_meta, View.VISIBLE);
        } else {
            views.setViewVisibility(R.id.alpha_day_meta, View.GONE);
        }

        AlphaWidgetTheme.LaunchTarget nativeTarget = AlphaWidgetTheme.resolveDayTarget(
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent fallbackBroadcast = new Intent(context, AlphaDayWidgetProvider.class).setAction(ACTION_OPEN_DAY);
        PendingIntent pendingOpen = AlphaWidgetTheme.buildPendingIntent(context, 101, nativeTarget, fallbackBroadcast);
        views.setOnClickPendingIntent(R.id.alpha_day_widget_root, pendingOpen);
        return views;
    }
}

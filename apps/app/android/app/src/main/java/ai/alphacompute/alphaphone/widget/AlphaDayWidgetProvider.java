package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.R;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Native Alpha Day widget styled in Alpha Ink Dark with 30dp radius and the Alpha starburst mark. */
public final class AlphaDayWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.DAY_REFRESH";
    public static final String ACTION_OPEN_DAY = "ai.alphacompute.alphaphone.widget.DAY_OPEN";
    public static final String ACTION_OPEN_ASK = "ai.alphacompute.alphaphone.widget.DAY_ASK";

    private static final String KEY_SUMMARY_TITLE = "day_summary_title";
    private static final String KEY_SUMMARY_SUBTITLE = "day_summary_subtitle";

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
        if (context == null) return;
        SharedPreferences.Editor editor = context
            .getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE)
            .edit();
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_SUMMARY_TITLE, title, AlphaWidgetTheme.MAX_HEADLINE_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_SUMMARY_SUBTITLE, subtitle, AlphaWidgetTheme.MAX_DETAIL_CHARS);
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
        views.setInt(R.id.alpha_day_widget_root, "setBackgroundResource", palette.dayBackgroundRes());
        views.setInt(R.id.alpha_day_date_tile, "setBackgroundResource", palette.tileBackgroundRes());
        views.setInt(R.id.alpha_day_status_pill, "setBackgroundResource", palette.chipBackgroundRes());
        views.setInt(R.id.alpha_day_ask_chip, "setBackgroundResource", palette.chipBackgroundRes());
        views.setInt(R.id.alpha_day_widget_mark, "setColorFilter", palette.accentColor());
        views.setInt(R.id.alpha_day_status_dot, "setColorFilter", palette.accentColor());
        views.setImageViewResource(R.id.alpha_day_divider, palette.dividerDrawableRes());
        views.setInt(R.id.alpha_day_footer_chevron, "setColorFilter", palette.mutedColor());
        views.setInt(R.id.alpha_day_ask_icon, "setColorFilter", palette.accentColor());
        views.setTextColor(R.id.alpha_day_badge_dow, palette.accentColor());
        views.setTextColor(R.id.alpha_day_badge_num, palette.foregroundColor());
        views.setTextColor(R.id.alpha_day_weekday, palette.mutedColor());
        views.setTextColor(R.id.alpha_day_date, palette.foregroundColor());
        views.setTextColor(R.id.alpha_day_eyebrow_sub, palette.mutedColor());
        views.setTextColor(R.id.alpha_day_status_label, palette.foregroundColor());
        views.setTextColor(R.id.alpha_day_summary, palette.foregroundColor());
        views.setTextColor(R.id.alpha_day_meta, palette.mutedColor());
        views.setTextColor(R.id.alpha_day_footer_label, palette.mutedColor());
        views.setTextColor(R.id.alpha_day_ask_label, palette.foregroundColor());

        Date now = new Date();
        Locale locale = Locale.getDefault();
        String shortDow = new SimpleDateFormat("EEE", locale).format(now).toUpperCase(locale);
        String dayNum = new SimpleDateFormat("d", locale).format(now);
        String weekday = new SimpleDateFormat("EEEE", locale).format(now);
        String dateText = new SimpleDateFormat("MMM d", locale).format(now);
        SharedPreferences cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        String cachedSummary = cache.getString(KEY_SUMMARY_TITLE, null);
        boolean hasLiveSummary = cachedSummary != null && !cachedSummary.isBlank();

        views.setTextViewText(R.id.alpha_day_badge_dow, shortDow);
        views.setTextViewText(R.id.alpha_day_badge_num, dayNum);
        views.setTextViewText(R.id.alpha_day_weekday, weekday);
        views.setTextViewText(R.id.alpha_day_date, dateText);
        views.setTextViewText(
            R.id.alpha_day_status_label,
            hasLiveSummary
                ? AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_day_widget_status_synced, "Live")
                : AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_day_widget_status_today, "Today")
        );
        views.setTextViewText(
            R.id.alpha_day_summary,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_SUMMARY_TITLE,
                AlphaWidgetTheme.stringOrFallback(
                    context,
                    R.string.alpha_day_widget_default_summary,
                    "Your day at a glance"
                )
            )
        );
        views.setTextViewText(
            R.id.alpha_day_meta,
            AlphaWidgetTheme.readOrDefault(
                cache,
                KEY_SUMMARY_SUBTITLE,
                AlphaWidgetTheme.stringOrFallback(
                    context,
                    R.string.alpha_day_widget_default_meta,
                    "Calendar and reminders ready"
                )
            )
        );

        AlphaWidgetTheme.LaunchTarget nativeTarget = AlphaWidgetTheme.resolveDayTarget(
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent fallbackBroadcast = new Intent(context, AlphaDayWidgetProvider.class).setAction(ACTION_OPEN_DAY);
        PendingIntent pendingOpen = AlphaWidgetTheme.buildPendingIntent(context, 101, nativeTarget, fallbackBroadcast);
        views.setOnClickPendingIntent(R.id.alpha_day_widget_root, pendingOpen);

        AlphaWidgetTheme.LaunchTarget askTarget = AlphaWidgetTheme.resolveSearchTarget(
            false,
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent askFallback = new Intent(context, AlphaDayWidgetProvider.class).setAction(ACTION_OPEN_ASK);
        PendingIntent pendingAsk = AlphaWidgetTheme.buildPendingIntent(context, 102, askTarget, askFallback);
        views.setOnClickPendingIntent(R.id.alpha_day_ask_chip, pendingAsk);
        return views;
    }
}

package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.R;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.text.format.DateFormat;
import android.widget.RemoteViews;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Native Alpha Clock widget with live TextClock, AlarmManager next-alarm readout, and active timer summary. */
public final class AlphaClockWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.CLOCK_REFRESH";
    public static final String ACTION_OPEN_CLOCK = "ai.alphacompute.alphaphone.widget.CLOCK_OPEN";

    private static final String KEY_ACTIVE_SUMMARY = "clock_active_summary";
    private static final String KEY_ACTIVE_DETAIL = "clock_active_detail";

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int widgetId : appWidgetIds) {
            manager.updateAppWidget(widgetId, buildViews(context));
        }
    }

    @Override public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent == null) return;
        String action = intent.getAction();
        if (ACTION_REFRESH.equals(action) || AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED.equals(action)) {
            refreshAll(context);
        } else if (ACTION_OPEN_CLOCK.equals(action)) {
            AlphaWidgetTheme.LaunchTarget target = AlphaWidgetTheme.resolveClockTarget(
                pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
            );
            AlphaWidgetTheme.launchOrFallbackOverlay(context, target, "clock-widget", false);
        }
    }

    /**
     * Persists a bounded active timer or alarm summary (or clears it when null/blank so live
     * {@link AlarmManager#getNextAlarmClock()} takes over) and refreshes all Alpha Clock widgets.
     */
    public static void updateSummary(Context context, String summary, String detail) {
        if (context == null) return;
        SharedPreferences.Editor editor = context
            .getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE)
            .edit();
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_ACTIVE_SUMMARY, summary, AlphaWidgetTheme.MAX_HEADLINE_CHARS);
        AlphaWidgetTheme.writeBoundedPref(editor, KEY_ACTIVE_DETAIL, detail, AlphaWidgetTheme.MAX_DETAIL_CHARS);
        editor.apply();
        refreshAll(context);
    }

    /** Re-renders all placed instances of {@link AlphaClockWidgetProvider}. */
    public static void refreshAll(Context context) {
        AlphaWidgetTheme.refreshProvider(context, AlphaClockWidgetProvider.class, AlphaClockWidgetProvider::buildViews);
    }

    /** Formats a live next-alarm trigger timestamp using the device 12/24-hour preference. */
    static String formatNextAlarmSummary(Context context, long triggerTimeMs, Locale locale) {
        if (context == null || triggerTimeMs <= 0L) return null;
        boolean use24Hour = DateFormat.is24HourFormat(context);
        String pattern = use24Hour ? "EEE HH:mm" : "EEE h:mm a";
        String formatted = new SimpleDateFormat(pattern, locale != null ? locale : Locale.getDefault())
            .format(new Date(triggerTimeMs));
        return AlphaWidgetTheme.stringOrFallback(
            context,
            R.string.alpha_clock_widget_next_alarm,
            "Next alarm: " + formatted,
            formatted
        );
    }

    /** Resolves the status line: cached active timer first, then live AlarmManager next alarm, then default copy. */
    static String resolveStatusLine(Context context) {
        SharedPreferences cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        String activeSummary = cache.getString(KEY_ACTIVE_SUMMARY, null);
        String activeDetail = cache.getString(KEY_ACTIVE_DETAIL, null);
        if (activeSummary != null && !activeSummary.isBlank()) {
            if (activeDetail != null && !activeDetail.isBlank()) {
                return activeSummary + " - " + activeDetail;
            }
            return activeSummary;
        }
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms != null) {
            try {
                AlarmManager.AlarmClockInfo next = alarms.getNextAlarmClock();
                if (next != null && next.getTriggerTime() > 0L) {
                    String alarmSummary = formatNextAlarmSummary(context, next.getTriggerTime(), Locale.getDefault());
                    if (alarmSummary != null && !alarmSummary.isBlank()) {
                        return alarmSummary;
                    }
                }
            } catch (RuntimeException unavailable) {
            }
        }
        return AlphaWidgetTheme.stringOrFallback(context, R.string.alpha_clock_widget_default_status, "No alarms set");
    }

    static RemoteViews buildViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.alpha_clock_widget);
        AlphaWidgetTheme.WidgetPalette palette = AlphaWidgetTheme.resolve(context);
        views.setInt(R.id.alpha_clock_widget_root, "setBackgroundResource", palette.dayBackgroundRes());
        views.setInt(R.id.alpha_clock_icon_plate, "setBackgroundResource", palette.iconPlateBackgroundRes());
        views.setInt(R.id.alpha_clock_date, "setBackgroundResource", palette.chipBackgroundRes());
        views.setInt(R.id.alpha_clock_status_chip, "setBackgroundResource", palette.chipBackgroundRes());
        views.setInt(R.id.alpha_clock_widget_icon, "setColorFilter", palette.accentColor());
        views.setInt(R.id.alpha_clock_footer_chevron, "setColorFilter", palette.mutedColor());
        views.setTextColor(R.id.alpha_clock_eyebrow, palette.foregroundColor());
        views.setTextColor(R.id.alpha_clock_date, palette.mutedColor());
        views.setTextColor(R.id.alpha_clock_time, palette.foregroundColor());

        SharedPreferences cache = context.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
        String activeSummary = cache.getString(KEY_ACTIVE_SUMMARY, null);
        boolean hasActiveTimer = activeSummary != null && !activeSummary.isBlank();
        String statusLine = resolveStatusLine(context);
        String defaultStatus = AlphaWidgetTheme.stringOrFallback(
            context,
            R.string.alpha_clock_widget_default_status,
            "No alarms set"
        );
        boolean hasScheduledAlarm = !hasActiveTimer && !defaultStatus.equals(statusLine);
        views.setInt(
            R.id.alpha_clock_status_dot,
            "setColorFilter",
            (hasActiveTimer || hasScheduledAlarm) ? palette.accentColor() : palette.mutedColor()
        );
        views.setTextColor(
            R.id.alpha_clock_status,
            hasActiveTimer
                ? palette.accentColor()
                : (hasScheduledAlarm ? palette.foregroundColor() : palette.mutedColor())
        );
        views.setTextViewText(R.id.alpha_clock_status, statusLine);

        AlphaWidgetTheme.LaunchTarget nativeTarget = AlphaWidgetTheme.resolveClockTarget(
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent fallbackBroadcast = new Intent(context, AlphaClockWidgetProvider.class).setAction(ACTION_OPEN_CLOCK);
        PendingIntent pendingOpen = AlphaWidgetTheme.buildPendingIntent(context, 501, nativeTarget, fallbackBroadcast);
        views.setOnClickPendingIntent(R.id.alpha_clock_widget_root, pendingOpen);
        return views;
    }
}

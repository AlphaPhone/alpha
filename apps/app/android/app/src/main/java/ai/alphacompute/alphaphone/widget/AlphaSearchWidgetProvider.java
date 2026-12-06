package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.R;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Tier-1 standalone Ask Alpha search bar AppWidget synchronized with {@link AlphaWidgetTheme}. */
public final class AlphaSearchWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "ai.alphacompute.alphaphone.widget.SEARCH_REFRESH";
    public static final String ACTION_LAUNCH_ASK = "ai.alphacompute.alphaphone.widget.SEARCH_ASK";
    public static final String ACTION_LAUNCH_VOICE = "ai.alphacompute.alphaphone.widget.SEARCH_VOICE";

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
        } else if (ACTION_LAUNCH_ASK.equals(action) || ACTION_LAUNCH_VOICE.equals(action)) {
            boolean startVoice = ACTION_LAUNCH_VOICE.equals(action);
            AlphaWidgetTheme.LaunchTarget target = AlphaWidgetTheme.resolveSearchTarget(
                startVoice,
                pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
            );
            AlphaWidgetTheme.launchOrFallbackOverlay(context, target, "search-widget", startVoice);
        }
    }

    /** Re-renders all placed instances of {@link AlphaSearchWidgetProvider}. */
    public static void refreshAll(Context context) {
        if (context == null) return;
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        if (manager == null) return;
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, AlphaSearchWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        RemoteViews views = buildViews(context);
        for (int widgetId : ids) {
            manager.updateAppWidget(widgetId, views);
        }
    }

    private static RemoteViews buildViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.alpha_search_widget);
        AlphaWidgetTheme.WidgetPalette palette = AlphaWidgetTheme.resolve(context);
        views.setInt(R.id.alpha_search_widget_root, "setBackgroundResource", palette.searchBackgroundRes());
        views.setInt(R.id.alpha_search_widget_dot, "setColorFilter", palette.accentColor());
        views.setTextColor(R.id.alpha_search_widget_label, palette.mutedColor());
        views.setInt(R.id.alpha_search_widget_mic, "setColorFilter", palette.foregroundColor());

        AlphaWidgetTheme.LaunchTarget askTarget = AlphaWidgetTheme.resolveSearchTarget(
            false,
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent askFallback = new Intent(context, AlphaSearchWidgetProvider.class).setAction(ACTION_LAUNCH_ASK);
        PendingIntent askPending = AlphaWidgetTheme.buildPendingIntent(context, 201, askTarget, askFallback);
        views.setOnClickPendingIntent(R.id.alpha_search_widget_root, askPending);

        AlphaWidgetTheme.LaunchTarget voiceTarget = AlphaWidgetTheme.resolveSearchTarget(
            true,
            pkg -> AlphaWidgetTheme.isTrustedCompanionInstalled(context, pkg)
        );
        Intent voiceFallback = new Intent(context, AlphaSearchWidgetProvider.class).setAction(ACTION_LAUNCH_VOICE);
        PendingIntent voicePending = AlphaWidgetTheme.buildPendingIntent(context, 202, voiceTarget, voiceFallback);
        views.setOnClickPendingIntent(R.id.alpha_search_widget_mic, voicePending);
        return views;
    }
}

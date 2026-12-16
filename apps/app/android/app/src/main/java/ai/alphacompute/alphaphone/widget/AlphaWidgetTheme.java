package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.widget.RemoteViews;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Resolves curated OKLCH Home widget palettes from Core-signed {@code AlphaThemeProvider},
 * routes widget taps to trusted Alpha companions before falling back to the Core overlay,
 * and provides shared bounded cache and refresh helpers across all native Home widgets.
 */
public final class AlphaWidgetTheme {
    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    public static final Object PUBLICATION = new Object();
    public static final String CACHE_PREFS = "alpha-widget-cache";
    public static final int MAX_HEADLINE_CHARS = 120;
    public static final int MAX_DETAIL_CHARS = 160;
    public static final int MAX_STATUS_CHARS = 48;

    public static final String SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    public static final String THEME_AUTHORITY = "ai.alphacompute.os.settings.theme";
    public static final Uri ACTIVE_THEME_URI = Uri.parse("content://" + THEME_AUTHORITY + "/active");
    public static final String COLUMN_THEME_MODE = "active_theme_mode";

    public static final String NATIVE_OVERLAY_PACKAGE = "ai.alphacompute.os.overlay";
    public static final String NATIVE_OVERLAY_ACTIVITY = "ai.alphacompute.os.overlay.AlphaAssistSheetActivity";
    public static final String ACTION_OVERLAY_ASK_ALPHA = "ai.alphacompute.os.overlay.ASK_ALPHA";

    public static final String NATIVE_ASSISTANT_PACKAGE = "ai.alphacompute.native.assistant";
    public static final String NATIVE_ASSISTANT_ACTIVITY = "ai.alphacompute.nativeapp.assistant.AssistantActivity";

    public static final String NATIVE_MESSAGES_PACKAGE = "ai.alphacompute.native.messages";
    public static final String NATIVE_MESSAGES_ACTIVITY = "ai.alphacompute.nativeapp.messages.MessagesActivity";

    public static final String NATIVE_PHONE_PACKAGE = "ai.alphacompute.native.phone";
    public static final String NATIVE_PHONE_ACTIVITY = "ai.alphacompute.nativeapp.phone.PhoneActivity";

    public static final String NATIVE_NOTES_PACKAGE = "ai.alphacompute.native.notes";
    public static final String NATIVE_NOTES_ACTIVITY = "ai.alphacompute.nativeapp.notes.NotesActivity";

    public static final String NATIVE_CALENDAR_PACKAGE = "ai.alphacompute.native.calendar";
    public static final String NATIVE_CALENDAR_ACTIVITY = "ai.alphacompute.nativeapp.calendar.CalendarActivity";

    public static final String NATIVE_INBOX_PACKAGE = "ai.alphacompute.native.inbox";
    public static final String NATIVE_INBOX_ACTIVITY = "ai.alphacompute.nativeapp.inbox.InboxActivity";

    public static final String NATIVE_CLOCK_PACKAGE = "ai.alphacompute.native.clock";
    public static final String NATIVE_CLOCK_ACTIVITY = "ai.alphacompute.nativeapp.clock.ClockActivity";

    public static final String NATIVE_WORKFLOWS_PACKAGE = "ai.alphacompute.native.workflows";
    public static final String NATIVE_WORKFLOWS_ACTIVITY = "ai.alphacompute.nativeapp.workflows.WorkflowsActivity";

    public static final String NATIVE_REMINDERS_PACKAGE = "ai.alphacompute.native.reminders";
    public static final String NATIVE_REMINDERS_ACTIVITY = "ai.alphacompute.nativeapp.reminders.RemindersActivity";

    public static final String SUITE_CALENDAR_PACKAGE = "ai.alphacompute.calendar";
    public static final String SUITE_MESSAGES_PACKAGE = "ai.alphacompute.messages";
    public static final String SUITE_INBOX_PACKAGE = "ai.alphacompute.inbox";
    public static final String SUITE_CLOCK_PACKAGE = "ai.alphacompute.clock";
    public static final String SUITE_WORKFLOWS_PACKAGE = "ai.alphacompute.workflows";
    public static final String SUITE_NOTES_PACKAGE = "ai.alphacompute.notes";
    public static final String SUITE_REMINDERS_PACKAGE = "ai.alphacompute.reminders";
    public static final String SUITE_APP_ACTIVITY = "ai.alphacompute.suiteapp.SuiteAppActivity";

    public static final String EXTRA_LAUNCH_SOURCE = "launch_source";
    public static final String EXTRA_START_VOICE = "start_voice";

    /** Immutable Home widget visual palette synchronized with {@code AlphaThemeTokens}. */
    public record WidgetPalette(
        String id,
        boolean isDark,
        int dayBackgroundRes,
        int searchBackgroundRes,
        int foregroundColor,
        int mutedColor,
        int accentColor
    ) {
        public boolean isCuratedPack() {
            return id != null && !id.isEmpty();
        }

        public boolean isAlphaDefaultPalette() {
            return id == null || id.isEmpty() || "ink-dark".equals(id) || "crisp-light".equals(id);
        }

        public int iconPlateBackgroundRes() {
            return isDark ? R.drawable.alpha_widget_icon_plate_dark : R.drawable.alpha_widget_icon_plate_light;
        }

        public int iconTintColor() {
            return isAlphaDefaultPalette() ? foregroundColor : accentColor;
        }

        public int dayTileBackgroundRes() {
            if (isAlphaDefaultPalette()) {
                return R.drawable.alpha_widget_tile_alpha;
            }
            return isDark ? R.drawable.alpha_widget_tile_dark : R.drawable.alpha_widget_tile_light;
        }

        public int agendaBackgroundRes() {
            return isAlphaDefaultPalette() ? R.drawable.alpha_agenda_widget_bg_alpha : dayBackgroundRes();
        }

        public int agendaPrimaryColor() {
            return isAlphaDefaultPalette() ? 0xFFFFFFFF : foregroundColor;
        }

        public int agendaSecondaryColor() {
            return isAlphaDefaultPalette() ? 0xD9FFFFFF : mutedColor;
        }

        public int dayTilePrimaryColor() {
            return isAlphaDefaultPalette() ? 0xFFFFFFFF : foregroundColor;
        }

        public int dayTileSecondaryColor() {
            return isAlphaDefaultPalette() ? 0xCCFFFFFF : accentColor;
        }

        public int searchMarkBackgroundRes() {
            return isAlphaDefaultPalette() ? R.drawable.alpha_widget_mark_plate_alpha : iconPlateBackgroundRes();
        }

        public int searchMarkTintColor() {
            return isAlphaDefaultPalette() ? 0xFFFFFFFF : accentColor;
        }
    }

    /** Resolved Activity launch target for a Home widget tap, or null when falling back to Core overlay. */
    public record LaunchTarget(
        String packageName,
        String className,
        String action,
        String launchSource,
        boolean startVoice
    ) {}

    public static final WidgetPalette INK_DARK = new WidgetPalette(
        "ink-dark",
        true,
        R.drawable.alpha_day_widget_bg_ink_dark,
        R.drawable.alpha_search_widget_bg_ink_dark,
        0xFFFFFFFF,
        0xFF9A9A9A,
        0xFFFFFFFF
    );

    public static final WidgetPalette CRISP_LIGHT = new WidgetPalette(
        "crisp-light",
        false,
        R.drawable.alpha_day_widget_bg_crisp_light,
        R.drawable.alpha_search_widget_bg_crisp_light,
        0xFF000000,
        0xFF666666,
        0xFF0000FF
    );

    public static final WidgetPalette TOKYO_NIGHT = new WidgetPalette(
        "tokyo-night",
        true,
        R.drawable.alpha_day_widget_bg_tokyo_night,
        R.drawable.alpha_search_widget_bg_tokyo_night,
        0xFFC7D2F3,
        0xFF9CA4BB,
        0xFF7AA8FE
    );

    public static final WidgetPalette GRUVBOX = new WidgetPalette(
        "gruvbox",
        true,
        R.drawable.alpha_day_widget_bg_gruvbox,
        R.drawable.alpha_search_widget_bg_gruvbox,
        0xFFEADBBE,
        0xFFBAAE9C,
        0xFFF1BA44
    );

    public static final WidgetPalette CATPPUCCIN = new WidgetPalette(
        "catppuccin",
        true,
        R.drawable.alpha_day_widget_bg_catppuccin,
        R.drawable.alpha_search_widget_bg_catppuccin,
        0xFFCED7F0,
        0xFFAAAFC2,
        0xFFCCA6FC
    );

    public static final WidgetPalette EVERFOREST = new WidgetPalette(
        "everforest",
        true,
        R.drawable.alpha_day_widget_bg_everforest,
        R.drawable.alpha_search_widget_bg_everforest,
        0xFFD9D1BA,
        0xFFADB2A2,
        0xFFA7C788
    );

    public static final WidgetPalette DYNAMIC_LIGHT = new WidgetPalette(
        "",
        false,
        R.drawable.alpha_day_widget_bg,
        R.drawable.alpha_search_widget_bg,
        0xFF000000,
        0xFF666666,
        0xFF0000FF
    );

    public static final WidgetPalette DYNAMIC_DARK = new WidgetPalette(
        "",
        true,
        R.drawable.alpha_day_widget_bg,
        R.drawable.alpha_search_widget_bg,
        0xFFFFFFFF,
        0xFF9A9A9A,
        0xFFFFFFFF
    );

    private static final Map<String, WidgetPalette> CURATED_BY_ID = Map.of(
        INK_DARK.id(), INK_DARK,
        CRISP_LIGHT.id(), CRISP_LIGHT,
        TOKYO_NIGHT.id(), TOKYO_NIGHT,
        GRUVBOX.id(), GRUVBOX,
        CATPPUCCIN.id(), CATPPUCCIN,
        EVERFOREST.id(), EVERFOREST
    );

    private AlphaWidgetTheme() {}

    /** Resolves a curated pack palette or falls back cleanly to Ink Dark / Crisp Light dynamic styling. */
    public static WidgetPalette resolvePalette(String rawThemeId, boolean systemNightMode) {
        if (rawThemeId != null) {
            String normalized = rawThemeId.trim().toLowerCase(Locale.ROOT);
            WidgetPalette curated = CURATED_BY_ID.get(normalized);
            if (curated != null) {
                return curated;
            }
        }
        return systemNightMode ? DYNAMIC_DARK : DYNAMIC_LIGHT;
    }

    /** Queries Core-signed {@code AlphaThemeProvider} and resolves the active Home widget palette. */
    public static WidgetPalette resolve(Context context) {
        boolean systemNight = isSystemNightMode(context);
        String rawThemeId = queryActiveThemeModeId(context);
        return resolvePalette(rawThemeId, systemNight);
    }

    /** Queries the active theme mode ID from Core-signed {@code AlphaOsSettings}, or returns null. */
    public static String queryActiveThemeModeId(Context context) {
        if (context == null || !AlphaIpcContract.hasCoreSignature(context, SETTINGS_PACKAGE)) {
            return null;
        }
        try (Cursor cursor = context.getContentResolver().query(
            ACTIVE_THEME_URI,
            new String[] { COLUMN_THEME_MODE },
            null,
            null,
            null
        )) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            int col = cursor.getColumnIndex(COLUMN_THEME_MODE);
            return cursor.getString(col >= 0 ? col : 0);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Resolves the preferred native launch target for the Ask Alpha search widget. */
    public static LaunchTarget resolveSearchTarget(boolean startVoice, Predicate<String> isTrustedInstalled) {
        return resolveOverlayOrAssistant("search-widget", startVoice, isTrustedInstalled);
    }

    /** Resolves the preferred native launch target for the Alpha Day widget. */
    public static LaunchTarget resolveDayTarget(Predicate<String> isTrustedInstalled) {
        if (isInstalled(isTrustedInstalled, NATIVE_CALENDAR_PACKAGE)) {
            return mainTarget(NATIVE_CALENDAR_PACKAGE, NATIVE_CALENDAR_ACTIVITY, "day-widget");
        }
        if (isInstalled(isTrustedInstalled, SUITE_CALENDAR_PACKAGE)) {
            return mainTarget(SUITE_CALENDAR_PACKAGE, SUITE_APP_ACTIVITY, "day-widget");
        }
        return resolveOverlayOrAssistant("day-widget", false, isTrustedInstalled);
    }

    /** Resolves the preferred native launch target for the Alpha Comms widget. */
    public static LaunchTarget resolveCommsTarget(Predicate<String> isTrustedInstalled) {
        if (isInstalled(isTrustedInstalled, NATIVE_MESSAGES_PACKAGE)) {
            return mainTarget(NATIVE_MESSAGES_PACKAGE, NATIVE_MESSAGES_ACTIVITY, "comms-widget");
        }
        if (isInstalled(isTrustedInstalled, SUITE_MESSAGES_PACKAGE)) {
            return mainTarget(SUITE_MESSAGES_PACKAGE, SUITE_APP_ACTIVITY, "comms-widget");
        }
        if (isInstalled(isTrustedInstalled, NATIVE_PHONE_PACKAGE)) {
            return mainTarget(NATIVE_PHONE_PACKAGE, NATIVE_PHONE_ACTIVITY, "comms-widget");
        }
        return resolveOverlayOrAssistant("comms-widget", false, isTrustedInstalled);
    }

    /** Resolves the preferred native launch target for the Alpha Inbox widget. */
    public static LaunchTarget resolveMailTarget(Predicate<String> isTrustedInstalled) {
        if (isInstalled(isTrustedInstalled, NATIVE_INBOX_PACKAGE)) {
            return mainTarget(NATIVE_INBOX_PACKAGE, NATIVE_INBOX_ACTIVITY, "mail-widget");
        }
        if (isInstalled(isTrustedInstalled, SUITE_INBOX_PACKAGE)) {
            return mainTarget(SUITE_INBOX_PACKAGE, SUITE_APP_ACTIVITY, "mail-widget");
        }
        return resolveOverlayOrAssistant("mail-widget", false, isTrustedInstalled);
    }

    /** Resolves the preferred native launch target for the Alpha Clock widget. */
    public static LaunchTarget resolveClockTarget(Predicate<String> isTrustedInstalled) {
        if (isInstalled(isTrustedInstalled, NATIVE_CLOCK_PACKAGE)) {
            return mainTarget(NATIVE_CLOCK_PACKAGE, NATIVE_CLOCK_ACTIVITY, "clock-widget");
        }
        if (isInstalled(isTrustedInstalled, SUITE_CLOCK_PACKAGE)) {
            return mainTarget(SUITE_CLOCK_PACKAGE, SUITE_APP_ACTIVITY, "clock-widget");
        }
        return resolveOverlayOrAssistant("clock-widget", false, isTrustedInstalled);
    }

    /** Resolves the preferred native launch target for the Alpha Brief widget. */
    public static LaunchTarget resolveBriefTarget(Predicate<String> isTrustedInstalled) {
        if (isInstalled(isTrustedInstalled, NATIVE_NOTES_PACKAGE)) {
            return mainTarget(NATIVE_NOTES_PACKAGE, NATIVE_NOTES_ACTIVITY, "brief-widget");
        }
        if (isInstalled(isTrustedInstalled, NATIVE_WORKFLOWS_PACKAGE)) {
            return mainTarget(NATIVE_WORKFLOWS_PACKAGE, NATIVE_WORKFLOWS_ACTIVITY, "brief-widget");
        }
        if (isInstalled(isTrustedInstalled, NATIVE_REMINDERS_PACKAGE)) {
            return mainTarget(NATIVE_REMINDERS_PACKAGE, NATIVE_REMINDERS_ACTIVITY, "brief-widget");
        }
        if (isInstalled(isTrustedInstalled, SUITE_WORKFLOWS_PACKAGE)) {
            return mainTarget(SUITE_WORKFLOWS_PACKAGE, SUITE_APP_ACTIVITY, "brief-widget");
        }
        if (isInstalled(isTrustedInstalled, SUITE_NOTES_PACKAGE)) {
            return mainTarget(SUITE_NOTES_PACKAGE, SUITE_APP_ACTIVITY, "brief-widget");
        }
        if (isInstalled(isTrustedInstalled, SUITE_REMINDERS_PACKAGE)) {
            return mainTarget(SUITE_REMINDERS_PACKAGE, SUITE_APP_ACTIVITY, "brief-widget");
        }
        return resolveOverlayOrAssistant("brief-widget", false, isTrustedInstalled);
    }

    /** Materializes an explicit new-task Activity intent for {@code target}. */
    public static Intent buildActivityIntent(LaunchTarget target) {
        Intent intent = new Intent(target.action())
            .setComponent(new ComponentName(target.packageName(), target.className()))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (target.launchSource() != null && !target.launchSource().isBlank()) {
            intent.putExtra(EXTRA_LAUNCH_SOURCE, target.launchSource());
            intent.putExtra(AlphaVoiceInteractionService.EXTRA_ENTRY_SOURCE, target.launchSource());
        }
        if (target.startVoice()) {
            if (NATIVE_OVERLAY_PACKAGE.equals(target.packageName()) || NATIVE_ASSISTANT_PACKAGE.equals(target.packageName())) {
                intent.setClassName(target.packageName(), target.packageName() + ".AlphaTrustedAsk");
            }
            intent.putExtra(EXTRA_START_VOICE, true);
            intent.putExtra(AlphaVoiceInteractionService.EXTRA_START_VOICE, true);
        }
        return intent;
    }

    /** Builds a direct Activity PendingIntent for native targets (avoiding Android 14+ BAL broadcast limits) or falls back to broadcast. */
    public static PendingIntent buildPendingIntent(
        Context context,
        int requestCode,
        LaunchTarget nativeTarget,
        Intent fallbackBroadcastIntent
    ) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        if (nativeTarget != null) {
            return PendingIntent.getActivity(context, requestCode, buildActivityIntent(nativeTarget), flags);
        }
        return PendingIntent.getBroadcast(context, requestCode, fallbackBroadcastIntent, flags);
    }

    /** Launches {@code target} directly when available, or falls back to {@link AlphaVoiceInteractionService#showOverlay}. */
    public static boolean launchOrFallbackOverlay(
        Context context,
        LaunchTarget nativeTarget,
        String entrySource,
        boolean startVoice
    ) {
        if (context == null) return false;
        if (nativeTarget != null) {
            try {
                context.startActivity(buildActivityIntent(nativeTarget));
                return true;
            } catch (RuntimeException unavailable) {
            }
        }
        Bundle args = new Bundle();
        if (entrySource != null && !entrySource.isBlank()) {
            args.putString(AlphaVoiceInteractionService.EXTRA_ENTRY_SOURCE, entrySource);
        }
        args.putBoolean(AlphaVoiceInteractionService.EXTRA_START_VOICE, startVoice);
        return AlphaVoiceInteractionService.showOverlay(context, args);
    }

    /** Returns true when {@code packageName} is installed and shares Alpha Core's signing certificate. */
    public static boolean isTrustedCompanionInstalled(Context context, String packageName) {
        if (context == null || packageName == null || packageName.isBlank()) return false;
        try {
            return AlphaIpcContract.hasCoreSignature(context, packageName);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Re-renders every placed instance of all six native Alpha Home screen widgets. */
    public static void refreshAllWidgets(Context context) {
        if (context == null) return;
        AlphaDayWidgetProvider.refreshAll(context);
        AlphaSearchWidgetProvider.refreshAll(context);
        AlphaCommsWidgetProvider.refreshAll(context);
        AlphaMailWidgetProvider.refreshAll(context);
        AlphaClockWidgetProvider.refreshAll(context);
        AlphaBriefWidgetProvider.refreshAll(context);
    }

    /** Re-renders all placed instances of a single {@link AppWidgetProvider}. */
    static void refreshProvider(
        Context context,
        Class<? extends AppWidgetProvider> providerClass,
        Function<Context, RemoteViews> viewBuilder
    ) {
        if (context == null || providerClass == null || viewBuilder == null) return;
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        if (manager == null) return;
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, providerClass));
        publish(context, ids, viewBuilder, manager::updateAppWidget);
    }

    static void publish(
        Context context, int[] ids, Function<Context, RemoteViews> viewBuilder, BiConsumer<int[], RemoteViews> host
    ) {
        if (ids == null || ids.length == 0) return;
        synchronized (PUBLICATION) {
            host.accept(ids, viewBuilder.apply(context));
        }
    }

    /** Formats an unread count badge capped at {@code 99+}, or empty string when zero or negative. */
    public static String formatUnreadBadge(int count) {
        if (count <= 0) return "";
        return count > 99 ? "99+" : Integer.toString(count);
    }

    static String formatUnreadBadge(int count, boolean more) {
        String badge = formatUnreadBadge(count);
        return more && !badge.isEmpty() && !badge.endsWith("+") ? badge + "+" : badge;
    }

    /** Trims and bounds cached widget summary text so RemoteViews IPC payloads stay small and single-line safe. */
    static String sanitizeText(String raw, int maxLength) {
        if (raw == null || maxLength <= 0) return null;
        String collapsed = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (collapsed.isEmpty()) return null;
        if (collapsed.length() <= maxLength) return collapsed;
        return collapsed.substring(0, maxLength).trim();
    }

    /** Writes or clears a bounded string entry in the shared Alpha widget cache. */
    static void writeBoundedPref(SharedPreferences.Editor editor, String key, String value, int maxLength) {
        String clean = sanitizeText(value, maxLength);
        if (clean == null) editor.remove(key);
        else editor.putString(key, clean);
    }

    /** Reads a non-blank cached preference string or returns {@code fallback}. */
    static String readOrDefault(SharedPreferences prefs, String key, String fallback) {
        String value = prefs.getString(key, null);
        return value != null && !value.isBlank() ? value : fallback;
    }

    /** Resolves an Android string resource or returns {@code fallback} when resources are unavailable. */
    static String stringOrFallback(Context context, int resId, String fallback, Object... formatArgs) {
        if (context == null) return fallback;
        try {
            return formatArgs != null && formatArgs.length > 0
                ? context.getString(resId, formatArgs)
                : context.getString(resId);
        } catch (RuntimeException unavailable) {
            return fallback;
        }
    }

    private static boolean isInstalled(Predicate<String> isTrustedInstalled, String packageName) {
        return isTrustedInstalled != null && isTrustedInstalled.test(packageName);
    }

    private static LaunchTarget mainTarget(String packageName, String className, String launchSource) {
        return new LaunchTarget(packageName, className, Intent.ACTION_MAIN, launchSource, false);
    }

    private static LaunchTarget resolveOverlayOrAssistant(
        String launchSource,
        boolean startVoice,
        Predicate<String> isTrustedInstalled
    ) {
        if (isInstalled(isTrustedInstalled, NATIVE_OVERLAY_PACKAGE)) {
            return new LaunchTarget(
                NATIVE_OVERLAY_PACKAGE,
                NATIVE_OVERLAY_ACTIVITY,
                ACTION_OVERLAY_ASK_ALPHA,
                launchSource,
                startVoice
            );
        }
        if (isInstalled(isTrustedInstalled, NATIVE_ASSISTANT_PACKAGE)) {
            return new LaunchTarget(
                NATIVE_ASSISTANT_PACKAGE,
                NATIVE_ASSISTANT_ACTIVITY,
                Intent.ACTION_MAIN,
                launchSource,
                startVoice
            );
        }
        return null;
    }

    private static boolean isSystemNightMode(Context context) {
        if (context == null || context.getResources() == null || context.getResources().getConfiguration() == null) {
            return false;
        }
        int uiMode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return uiMode == Configuration.UI_MODE_NIGHT_YES;
    }
}

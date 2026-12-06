package ai.alphacompute.alphaphone.widget;

import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Resolves curated OKLCH Home widget palettes from Core-signed {@code AlphaThemeProvider}
 * and routes widget taps to native-UI companions (Overlay, Assistant, Calendar) before
 * falling back to the legacy Core overlay path.
 */
public final class AlphaWidgetTheme {
    public static final String SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    public static final String THEME_AUTHORITY = "ai.alphacompute.os.settings.theme";
    public static final Uri ACTIVE_THEME_URI = Uri.parse("content://" + THEME_AUTHORITY + "/active");
    public static final String COLUMN_THEME_MODE = "active_theme_mode";

    public static final String NATIVE_OVERLAY_PACKAGE = "ai.alphacompute.os.overlay";
    public static final String NATIVE_OVERLAY_ACTIVITY = "ai.alphacompute.os.overlay.AlphaAssistSheetActivity";
    public static final String ACTION_OVERLAY_ASK_ALPHA = "ai.alphacompute.os.overlay.ASK_ALPHA";

    public static final String NATIVE_ASSISTANT_PACKAGE = "ai.alphacompute.native.assistant";
    public static final String NATIVE_ASSISTANT_ACTIVITY = "ai.alphacompute.nativeapp.assistant.AssistantActivity";

    public static final String THIN_CALENDAR_PACKAGE = "ai.alphacompute.calendar";
    public static final String THIN_APP_ACTIVITY = "ai.alphacompute.thinapp.ThinAppActivity";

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
        0xFF8F8F8F,
        0xFF8A93FF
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
        0xFF909090,
        0xFF8A93FF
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

    /** Resolves a curated pack palette or falls back cleanly to system dark/light dynamic styling. */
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
        if (isTrustedInstalled != null && isTrustedInstalled.test(NATIVE_OVERLAY_PACKAGE)) {
            return new LaunchTarget(
                NATIVE_OVERLAY_PACKAGE,
                NATIVE_OVERLAY_ACTIVITY,
                ACTION_OVERLAY_ASK_ALPHA,
                "search-widget",
                startVoice
            );
        }
        if (isTrustedInstalled != null && isTrustedInstalled.test(NATIVE_ASSISTANT_PACKAGE)) {
            return new LaunchTarget(
                NATIVE_ASSISTANT_PACKAGE,
                NATIVE_ASSISTANT_ACTIVITY,
                Intent.ACTION_MAIN,
                "search-widget",
                startVoice
            );
        }
        return null;
    }

    /** Resolves the preferred native launch target for the Alpha Day widget. */
    public static LaunchTarget resolveDayTarget(Predicate<String> isTrustedInstalled) {
        if (isTrustedInstalled != null && isTrustedInstalled.test(THIN_CALENDAR_PACKAGE)) {
            return new LaunchTarget(
                THIN_CALENDAR_PACKAGE,
                THIN_APP_ACTIVITY,
                Intent.ACTION_MAIN,
                "day-widget",
                false
            );
        }
        if (isTrustedInstalled != null && isTrustedInstalled.test(NATIVE_OVERLAY_PACKAGE)) {
            return new LaunchTarget(
                NATIVE_OVERLAY_PACKAGE,
                NATIVE_OVERLAY_ACTIVITY,
                ACTION_OVERLAY_ASK_ALPHA,
                "day-widget",
                false
            );
        }
        if (isTrustedInstalled != null && isTrustedInstalled.test(NATIVE_ASSISTANT_PACKAGE)) {
            return new LaunchTarget(
                NATIVE_ASSISTANT_PACKAGE,
                NATIVE_ASSISTANT_ACTIVITY,
                Intent.ACTION_MAIN,
                "day-widget",
                false
            );
        }
        return null;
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

    private static boolean isSystemNightMode(Context context) {
        if (context == null || context.getResources() == null || context.getResources().getConfiguration() == null) {
            return false;
        }
        int uiMode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return uiMode == Configuration.UI_MODE_NIGHT_YES;
    }
}

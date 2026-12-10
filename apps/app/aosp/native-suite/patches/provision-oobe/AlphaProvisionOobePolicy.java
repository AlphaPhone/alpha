package com.android.provision;

import android.content.pm.ApplicationInfo;
import java.util.Locale;

/**
 * Pure policy helpers for routing fresh primary-user setup through Alpha's
 * privileged OOBE wizard while keeping enterprise, managed, secondary-user,
 * and recovery paths fail-safe.
 */
final class AlphaProvisionOobePolicy {
    static final String SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    static final String WELCOME_ACTIVITY = "ai.alphacompute.os.settings.AlphaWelcomeActivity";
    static final String ACTION_WELCOME_SETUP = "ai.alphacompute.os.settings.ACTION_WELCOME_SETUP";
    static final String EXTRA_PROVISION_MODE = "ai.alphacompute.os.settings.EXTRA_PROVISION_MODE";
    static final String EXTRA_AUTO_LAUNCH = "ai.alphacompute.os.settings.EXTRA_AUTO_LAUNCH";
    static final String EXTRA_RESULT_THEME_MODE = "ai.alphacompute.os.settings.EXTRA_RESULT_THEME_MODE";
    static final String EXTRA_RESULT_NAV_MODE = "ai.alphacompute.os.settings.EXTRA_RESULT_NAV_MODE";
    static final String OOBE_STATUS_URI = "content://ai.alphacompute.os.settings.oobe/status";
    static final String COLUMN_OOBE_COMPLETED = "oobe_completed";

    static final String THEME_INK_DARK = "ink_dark";
    static final String THEME_CRISP_LIGHT = "crisp_light";
    static final String THEME_MATERIAL_YOU = "material_you";
    static final String THEME_TOKYO_NIGHT = "tokyo_night";
    static final String THEME_GRUVBOX = "gruvbox";
    static final String THEME_CATPPUCCIN = "catppuccin";
    static final String THEME_EVERFOREST = "everforest";

    static final String NAV_MODE_GESTURAL = "gestural";
    static final String NAV_MODE_THREE_BUTTON = "three_button";

    static final String GESTURE_OVERLAY = "com.android.internal.systemui.navbar.gestural";
    static final String THREE_BUTTON_OVERLAY = "com.android.internal.systemui.navbar.threebutton";
    static final String NAVIGATION_CATEGORY = "com.android.internal.navigation_bar_mode";

    static final String LATIN_IME_PACKAGE = "com.android.inputmethod.latin";
    static final String LATIN_IME_SERVICE = "com.android.inputmethod.latin.LatinIME";

    static final String SETTING_ASSIST_STRUCTURE_ENABLED = "assist_structure_enabled";
    static final String SETTING_ASSIST_SCREENSHOT_ENABLED = "assist_screenshot_enabled";
    static final String SETTING_UI_NIGHT_MODE = "ui_night_mode";

    static final int MODE_NIGHT_NO = 1;
    static final int MODE_NIGHT_YES = 2;

    static final int MAX_OOBE_ATTEMPTS = 2;

    private AlphaProvisionOobePolicy() {}

    /**
     * Returns true only for an unprovisioned primary system user without
     * enterprise ownership, managed profile, demo, or test harness flags.
     */
    static boolean shouldLaunchAlphaOobe(
            boolean deviceProvisioned,
            boolean userSetupComplete,
            boolean isSystemUser,
            boolean hasDeviceOwner,
            boolean isManagedProfile,
            boolean isDemoUser,
            boolean isTestHarness) {
        if (deviceProvisioned && userSetupComplete) {
            return false;
        }
        return isSystemUser
                && !hasDeviceOwner
                && !isManagedProfile
                && !isDemoUser
                && !isTestHarness;
    }

    /** Confirms the OOBE host APK is an enabled preinstalled system package. */
    static boolean isTrustedPreinstalledApp(boolean enabled, int appFlags) {
        int systemMask = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        return enabled && (appFlags & systemMask) != 0;
    }

    /**
     * Retries once after an unexpected cancel only when the OOBE provider has
     * not already recorded completion and attempts remain below the fail-safe cap.
     */
    static boolean shouldRetryAfterCancel(int attemptsMade, boolean oobeCompletedInProvider) {
        return !oobeCompletedInProvider && attemptsMade < MAX_OOBE_ATTEMPTS;
    }

    /** Normalizes wire or enum theme identifiers onto canonical snake_case IDs. */
    static String normalizeThemeMode(String rawThemeMode) {
        if (rawThemeMode == null) {
            return THEME_INK_DARK;
        }
        String compact = rawThemeMode.trim()
                .toLowerCase(Locale.US)
                .replace('-', '_')
                .replace(" ", "_");
        switch (compact) {
            case "crisp_light":
            case "crisplight":
                return THEME_CRISP_LIGHT;
            case "material_you":
            case "materialyou":
                return THEME_MATERIAL_YOU;
            case "tokyo_night":
            case "tokyonight":
                return THEME_TOKYO_NIGHT;
            case "gruvbox":
                return THEME_GRUVBOX;
            case "catppuccin":
                return THEME_CATPPUCCIN;
            case "everforest":
                return THEME_EVERFOREST;
            case "ink_dark":
            case "inkdark":
            default:
                return THEME_INK_DARK;
        }
    }

    /**
     * Returns the THEME_CUSTOMIZATION_OVERLAY_PACKAGES JSON payload for the
     * selected theme, or null for Material You so dynamic wallpaper colors apply.
     */
    static String paletteJsonForTheme(String rawThemeMode) {
        String normalized = normalizeThemeMode(rawThemeMode);
        if (THEME_MATERIAL_YOU.equals(normalized)) {
            return null;
        }
        String hex;
        switch (normalized) {
            case THEME_TOKYO_NIGHT:
                hex = "7AA2F7";
                break;
            case THEME_GRUVBOX:
                hex = "D79921";
                break;
            case THEME_CATPPUCCIN:
                hex = "CBA6F7";
                break;
            case THEME_EVERFOREST:
                hex = "A7C080";
                break;
            case THEME_CRISP_LIGHT:
            case THEME_INK_DARK:
            default:
                hex = "0000FF";
                break;
        }
        return "{\"android.theme.customization.system_palette\":\"" + hex + "\","
                + "\"android.theme.customization.accent_color\":\"" + hex + "\","
                + "\"android.theme.customization.theme_style\":\"TONAL_SPOT\","
                + "\"android.theme.customization.color_source\":\"preset\"}";
    }

    /** Maps the chosen Alpha theme to UiModeManager night mode (NO=1, YES=2). */
    static int nightModeForTheme(String rawThemeMode) {
        return THEME_CRISP_LIGHT.equals(normalizeThemeMode(rawThemeMode))
                ? MODE_NIGHT_NO
                : MODE_NIGHT_YES;
    }

    /** Maps the chosen navigation mode wire ID to AOSP's stock navbar overlay package. */
    static String navigationOverlayForMode(String rawNavMode) {
        if (rawNavMode == null) {
            return GESTURE_OVERLAY;
        }
        String compact = rawNavMode.trim()
                .toLowerCase(Locale.US)
                .replace('-', '_')
                .replace(" ", "_");
        if ("three_button".equals(compact) || "3button".equals(compact) || "threebutton".equals(compact)) {
            return THREE_BUTTON_OVERLAY;
        }
        return GESTURE_OVERLAY;
    }

    /** Idempotently appends an IME id to Settings.Secure.ENABLED_INPUT_METHODS. */
    static String appendEnabledIme(String currentEnabled, String imeId) {
        if (imeId == null || imeId.trim().isEmpty()) {
            return currentEnabled == null ? "" : currentEnabled;
        }
        if (currentEnabled == null || currentEnabled.trim().isEmpty()) {
            return imeId;
        }
        String[] entries = currentEnabled.split(":");
        for (String entry : entries) {
            int semi = entry.indexOf(';');
            String base = semi >= 0 ? entry.substring(0, semi) : entry;
            if (imeId.equals(base)) {
                return currentEnabled;
            }
        }
        return currentEnabled + ":" + imeId;
    }
}

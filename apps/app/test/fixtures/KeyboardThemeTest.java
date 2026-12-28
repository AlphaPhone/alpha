package com.android.inputmethod.keyboard;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.UserManager;

import java.util.List;
import java.util.Map;

/** spec/app/image/index.md, "Story: Update an Alpha Pixel by cable, and get back". */
public final class KeyboardThemeTest {
    private static final String THEME = "pref_keyboard_theme_20140509";
    private static final String BUILD = "alpha_keyboard_theme_build";
    private static final String LEGACY = "alpha_keyboard_theme_v1";
    private final Context context = new Context();
    private final DevicePolicyManager policy = new DevicePolicyManager();
    private final UserManager users = new UserManager();
    private final SharedPreferences prefs = new SharedPreferences();

    private KeyboardThemeTest() {
        context.devicePolicyManager = policy;
        context.userManager = users;
    }

    private void open(Map<String, ?> expected) {
        AlphaKeyboardTheme.migrate(context, prefs, THEME, 3, 4);
        if (!expected.equals(prefs.getAll())) {
            throw new AssertionError(Build.FINGERPRINT + " expected " + expected + " but found " + prefs.getAll());
        }
    }

    private void consecutiveUpdates() {
        prefs.edit().putString(THEME, "3").putBoolean(LEGACY, true).apply();
        Build.FINGERPRINT = "release-a";
        open(Map.of(THEME, "4", BUILD, "release-a", LEGACY, true));
        AlphaKeyboardTheme.save(prefs, THEME, 3);
        open(Map.of(THEME, "3", BUILD, "release-a", LEGACY, true));
        Build.FINGERPRINT = "release-b";
        open(Map.of(THEME, "4", BUILD, "release-b", LEGACY, true));
        AlphaKeyboardTheme.save(prefs, THEME, 2);
        Build.FINGERPRINT = "release-c";
        open(Map.of(THEME, "2", BUILD, "release-c", LEGACY, true));
    }

    private void choiceBeforeFirstOpen() {
        Build.FINGERPRINT = "release-a";
        AlphaKeyboardTheme.save(prefs, THEME, 3);
        open(Map.of(THEME, "3", BUILD, "release-a", LEGACY, true));
    }

    private void retryWhenEligible() {
        Build.FINGERPRINT = "release-a";
        prefs.edit().putString(THEME, "3").apply();
        context.userManager = null;
        open(Map.of(THEME, "3"));
        context.userManager = users;
        users.systemUser = false;
        open(Map.of(THEME, "3"));
        users.systemUser = true;
        context.devicePolicyManager = null;
        open(Map.of(THEME, "3"));
        context.devicePolicyManager = policy;
        policy.organizationOwned = true;
        open(Map.of(THEME, "3"));
        policy.organizationOwned = false;
        policy.activeAdmins = List.of(new ComponentName());
        open(Map.of(THEME, "3"));
        policy.activeAdmins = List.of();
        open(Map.of(THEME, "4", BUILD, "release-a", LEGACY, true));
    }

    public static void main(String[] args) {
        new KeyboardThemeTest().consecutiveUpdates();
        new KeyboardThemeTest().choiceBeforeFirstOpen();
        new KeyboardThemeTest().retryWhenEligible();
    }
}

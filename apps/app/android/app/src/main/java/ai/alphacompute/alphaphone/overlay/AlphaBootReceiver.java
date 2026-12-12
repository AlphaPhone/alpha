package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaApplication;
import ai.alphacompute.alphaphone.BuildConfig;
import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;

/**
 * Boot and unlock receiver of both flavors. On Alpha's own image, where it is a system app holding
 * {@code WRITE_SECURE_SETTINGS}, it switches {@code AlphaAccessibilityService} on once, during the phone's
 * first boot as Android counts boots, and never on a later boot, so cleared storage or an image update
 * that newly grants the permission never overrides the owner's choice. The headless {@code core} flavor
 * also starts the resident Node 26 agent and launches {@link AlphaFloatingOverlayService}, and the
 * {@code launcher} flavor restarts the zero-cloud local resident agent when local AI mode is active.
 */
public final class AlphaBootReceiver extends BroadcastReceiver {
    private static final String TAG = "AlphaBootReceiver";
    private static final String PREFS_NAME = "alpha_boot_setup";
    private static final String KEY_A11Y_INITIALIZED = "alpha_a11y_boot_initialized";
    private static final String ALPHA_ACCESSIBILITY_COMPONENT =
        "ai.alphacompute.alphaphone/ai.alphacompute.control.AlphaAccessibilityService";

    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (action == null) return;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
            && !Intent.ACTION_USER_UNLOCKED.equals(action)
            && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        UserManager users = context.getSystemService(UserManager.class);
        if (users == null || !users.isUserUnlocked()) {
            Log.i(TAG, "Deferring Alpha boot startup until user unlock (" + action + ")");
            return;
        }
        Context appContext = context.getApplicationContext();
        AlphaApplication.ensureUnlockedInit(context);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            AlphaAgentService.clearOwnerStopped(appContext);
        }
        if (imageGrantsSecureSettings(appContext) && phonesFirstBoot(appContext)) enableAccessibilityOnceOnFirstBoot(appContext);
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            bootstrapHeadlessCore(appContext, action);
        } else if (AlphaAgentService.shouldUseLocalRunner(appContext)) {
            restartLocalAgent(appContext, action);
        }
    }

    /** Starts the zero-cloud local resident agent on boot, unlock, or package replacement for the launcher flavor. */
    public static void restartLocalAgent(Context context, String trigger) {
        if (context == null || BuildConfig.ALPHA_CORE_HEADLESS) return;
        Context appContext = context.getApplicationContext();
        try {
            AlphaAgentService.ensureAgentStarted(appContext);
            Log.i(TAG, "Started zero-cloud local agent (" + trigger + ")");
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Local agent start deferred (" + trigger + "): " + unavailable.getMessage());
        }
    }

    /** Starts the resident agent and the floating overlay of the headless core flavor. */
    public static void bootstrapHeadlessCore(Context context, String trigger) {
        if (context == null || !BuildConfig.ALPHA_CORE_HEADLESS) return;
        Context appContext = context.getApplicationContext();
        try {
            AlphaAgentService.ensureAgentStarted(appContext);
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Resident agent start deferred (" + trigger + "): " + unavailable.getMessage());
        }
        AlphaFloatingOverlayService.start(appContext);
        Log.i(TAG, "Bootstrapped headless AlphaCore (" + trigger + ")");
    }

    static boolean imageGrantsSecureSettings(Context context) {
        ApplicationInfo info = context.getApplicationInfo();
        return (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0
            && context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    /** Whether this is the phone's first boot: Android counts boots in {@code Settings.Global.BOOT_COUNT}, set to 1 before any app runs on a fresh install and kept across app data and image updates. */
    static boolean phonesFirstBoot(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, 0) == 1;
    }

    private static void enableAccessibilityOnceOnFirstBoot(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_A11Y_INITIALIZED, false)) return;
        try {
            String existing = Settings.Secure.getString(
                context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            );
            Settings.Secure.putString(
                context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                appendComponent(existing, ALPHA_ACCESSIBILITY_COMPONENT)
            );
            Settings.Secure.putInt(
                context.getContentResolver(),
                Settings.Secure.ACCESSIBILITY_ENABLED,
                1
            );
            prefs.edit().putBoolean(KEY_A11Y_INITIALIZED, true).apply();
            Log.i(TAG, "Enabled AlphaAccessibilityService on first boot");
        } catch (RuntimeException denied) {
            Log.w(TAG, "Skipping automatic accessibility enablement: " + denied.getMessage());
        }
    }

    static String appendComponent(String existing, String component) {
        if (existing == null || existing.isBlank()) return component;
        String[] parts = existing.split(":");
        for (String part : parts) {
            if (component.equals(part.trim())) return existing;
        }
        return existing + ":" + component;
    }
}

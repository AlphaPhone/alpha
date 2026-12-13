package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaAppearanceClaim;
import android.content.Context;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Only signed local Settings can claim one display change. Never launches an activity or opens settings grants. */
public final class AlphaDisplayRequest {
    private AlphaDisplayRequest() {}
    private static final String SETTINGS = "ai.alphacompute.os.settings";
    private static final String AUTHORITY = SETTINGS + ".theme";
    private static final String MODE = "active_theme_mode";

    static final class Unconfirmed extends RuntimeException {}

    static BooleanSupplier owner(Context context, long epoch, BooleanSupplier current) {
        var session = AlphaAgentService.servingSession(context);
        return () -> session != null && session.epoch() == epoch && current.getAsBoolean()
            && AlphaIpcContract.isInteractiveAndUnlocked(context) && session.equals(AlphaAgentService.servingSession(context));
    }

    static boolean supportedSize(int value) {
        return value == 75 || value == 100 || value == 115 || value == 130 || value == 150;
    }

    public static int readTextSize(Context context) {
        int stored = storedTextSize(context);
        return supportedSize(stored) ? stored : 0;
    }

    static int storedTextSize(Context context) {
        try {
            String raw = AlphaPreferencesProvider.readForCore(context, AlphaIpcContract.KEY_TEXT_SCALE);
            if (raw == null) return 100;
            return Integer.parseInt(raw);
        } catch (RuntimeException unreadable) {
            return 0;
        }
    }

    private static int settingsUid(Context context) {
        var pm = context.getPackageManager();
        var provider = pm.resolveContentProvider(AUTHORITY, 0);
        if (provider == null || !SETTINGS.equals(provider.packageName)
            || !AlphaIpcContract.hasCoreSignature(context, SETTINGS)) return -1;
        int uid = provider.applicationInfo.uid;
        String[] packages = pm.getPackagesForUid(uid);
        return packages != null && packages.length == 1 && SETTINGS.equals(packages[0]) ? uid : -1;
    }

    public static String readTheme(Context context) {
        try {
            if (settingsUid(context) < 0) return null;
            try (var cursor = context.getContentResolver().query(Uri.parse("content://" + AUTHORITY + "/active"),
                    new String[] { MODE }, null, null, null)) {
                if (cursor == null || !cursor.moveToFirst()) return null;
                return cursor.getString(cursor.getColumnIndexOrThrow(MODE));
            }
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    static AlphaHeadlessDeviceActionClient.SystemAppearanceResult appearance(
        Context context, String theme, long epoch, BooleanSupplier current
    ) {
        var unavailable = AlphaHeadlessDeviceActionClient.SystemAppearanceResult.unavailable();
        var authorized = owner(context, epoch, current);
        if (!authorized.getAsBoolean()) return unavailable;
        String expected = switch (theme) {
            case "light" -> "crisp-light";
            case "dark" -> "ink-dark";
            case "system" -> "material-you";
            default -> null;
        };
        if (expected == null) return unavailable;
        AtomicBoolean claimed = new AtomicBoolean();
        try {
            int uid = settingsUid(context);
            if (uid < 0) return unavailable;
            Bundle grant = new Bundle();
            grant.putBinder(AlphaIpcContract.APPEARANCE_CLAIM, new IAlphaAppearanceClaim.Stub() {
                @Override public boolean claim(String requested) {
                    if (Binder.getCallingUid() != uid || !Binder.getCallingUserHandle().equals(Process.myUserHandle())
                        || !theme.equals(requested)) return false;
                    long identity = Binder.clearCallingIdentity();
                    try {
                        return authorized.getAsBoolean() && claimed.compareAndSet(false, true);
                    } finally {
                        Binder.restoreCallingIdentity(identity);
                    }
                }
            });
            Bundle result = context.getContentResolver().call(Uri.parse("content://" + AUTHORITY),
                AlphaIpcContract.APPEARANCE_APPLY, theme, grant);
            if (!claimed.get()) return unavailable;
            if (result != null && expected.equals(result.getString(AlphaIpcContract.APPEARANCE_CONFIRMED))
                && expected.equals(readTheme(context)) && authorized.getAsBoolean()) {
                return new AlphaHeadlessDeviceActionClient.SystemAppearanceResult(true, theme);
            }
        } catch (RuntimeException unavailableOrPartial) {
            if (!claimed.get()) return unavailable;
        }
        throw new Unconfirmed();
    }
}

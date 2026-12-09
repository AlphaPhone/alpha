// spec/app/account/billing.md, "Coming back from the browser, giving up on it, or waiting too long for it, confirms a checkout of this sign-in with Cloud and checks the plan; the return itself changes nothing"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * Translucent, no-history trampoline receiving {@code https://cloud.alphaphone.dev/alphaphone/billing/return},
 * capturing the verified Stripe return state, broadcasting it across AlphaCore and thin apps,
 * and returning focus to whichever Alpha app initiated checkout without spawning the monolith launcher.
 */
public final class AlphaBillingReturnActivity extends Activity {
    static final String NATIVE_SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    static final String NATIVE_INBOX_PACKAGE = "ai.alphacompute.native.inbox";
    static final String LEGACY_SETTINGS_PACKAGE = "ai.alphacompute.settings";
    static final String ACTION_WELCOME_SETUP = "ai.alphacompute.os.settings.ACTION_WELCOME_SETUP";
    private static final Uri OOBE_STATUS_URI = Uri.parse("content://ai.alphacompute.os.settings.oobe/status");
    private static final String COLUMN_OOBE_COMPLETED = "oobe_completed";
    private static final String COLUMN_OOBE_CONFIGURED = "configured";

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean captured = BillingReturn.capture(getIntent());
        if (captured) {
            MainActivity.notifyBillingReturn();
            String callerPkg = BillingReturn.consumeCheckoutCaller();
            boolean callerTrusted = callerPkg != null && AlphaIpcContract.hasCoreSignature(this, callerPkg);
            boolean nativeSettingsInstalled = AlphaIpcContract.hasCoreSignature(this, NATIVE_SETTINGS_PACKAGE);
            boolean legacySettingsInstalled = AlphaIpcContract.hasCoreSignature(this, LEGACY_SETTINGS_PACKAGE);
            String target = resolveReturnPackage(
                callerPkg,
                callerTrusted,
                MainActivity.isLive(),
                nativeSettingsInstalled,
                legacySettingsInstalled,
                getPackageName()
            );
            if (target != null && !target.isBlank()) {
                bringPackageToFront(this, target);
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }

    static String resolveReturnPackage(
        String callerPkg,
        boolean callerTrusted,
        boolean mainLive,
        boolean settingsInstalled,
        String corePackage
    ) {
        return resolveReturnPackage(
            callerPkg,
            callerTrusted,
            mainLive,
            false,
            settingsInstalled,
            corePackage
        );
    }

    static String resolveReturnPackage(
        String callerPkg,
        boolean callerTrusted,
        boolean mainLive,
        boolean nativeSettingsInstalled,
        boolean legacySettingsInstalled,
        String corePackage
    ) {
        if (callerPkg != null && !AlphaIpcContract.CORE_PACKAGE.equals(callerPkg) && callerTrusted) {
            return callerPkg;
        }
        if (mainLive) {
            return corePackage;
        }
        if (nativeSettingsInstalled) {
            return NATIVE_SETTINGS_PACKAGE;
        }
        if (legacySettingsInstalled) {
            return LEGACY_SETTINGS_PACKAGE;
        }
        return corePackage;
    }

    static boolean isNativeOobeIncomplete(Context context) {
        if (context == null || !AlphaIpcContract.hasCoreSignature(context, NATIVE_SETTINGS_PACKAGE)) {
            return false;
        }
        try (Cursor cursor = context.getContentResolver().query(
            OOBE_STATUS_URI,
            new String[] { COLUMN_OOBE_COMPLETED, COLUMN_OOBE_CONFIGURED },
            null,
            null,
            null
        )) {
            if (cursor == null || !cursor.moveToFirst()) return false;
            int completedCol = cursor.getColumnIndex(COLUMN_OOBE_COMPLETED);
            int configuredCol = cursor.getColumnIndex(COLUMN_OOBE_CONFIGURED);
            boolean completed = completedCol >= 0 && !cursor.isNull(completedCol) && cursor.getInt(completedCol) != 0;
            boolean configured = configuredCol >= 0 && !cursor.isNull(configuredCol) && cursor.getInt(configuredCol) != 0;
            return !completed && !configured;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static Intent buildReturnIntent(Context from, String packageName, boolean oobeIncomplete) {
        if (NATIVE_SETTINGS_PACKAGE.equals(packageName) && oobeIncomplete) {
            return new Intent(ACTION_WELCOME_SETUP)
                .setPackage(NATIVE_SETTINGS_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        }
        Intent launch = from.getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) {
            launch = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(packageName);
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return launch;
    }

    static void bringPackageToFront(Context from, String packageName) {
        if (from == null || packageName == null || packageName.isBlank()) return;
        try {
            boolean oobeIncomplete = NATIVE_SETTINGS_PACKAGE.equals(packageName) && isNativeOobeIncomplete(from);
            from.startActivity(buildReturnIntent(from, packageName, oobeIncomplete));
        } catch (RuntimeException ignored) {
        }
    }
}

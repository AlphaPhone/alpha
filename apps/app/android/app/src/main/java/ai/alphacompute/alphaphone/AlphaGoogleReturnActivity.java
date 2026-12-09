// spec/app/inbox/index.md, "The owner authorizes Gmail in Google and Inbox checks access on return"; spec/cloud/index.md, "Each return is on the environment's web origin, at the paths Alpha's App Links open, and a Google connection returns to Alpha's own connect return"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.os.Bundle;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Translucent, no-history trampoline receiving Alpha's Google connect return: it brings Alpha back to the front,
 * where Inbox or Alpha Settings checks access again on its own, and closes the browser task the return arrived in.
 * Nothing the link carries is read or kept, since the cloud's account list is what Alpha believes.
 */
public final class AlphaGoogleReturnActivity extends Activity {
    private static final AtomicReference<String> connectCallerPackage = new AtomicReference<>();

    /** Records the Alpha suite package that initiated the active Google OAuth connection flow. */
    public static void recordConnectCaller(String packageName) {
        if (packageName != null && !packageName.isBlank()) {
            connectCallerPackage.set(packageName);
        }
    }

    static String consumeConnectCaller() {
        return connectCallerPackage.getAndSet(null);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getIntent().setData(null);
        String callerPkg = consumeConnectCaller();
        boolean callerTrusted = callerPkg != null && AlphaIpcContract.hasCoreSignature(this, callerPkg);
        boolean nativeSettingsInstalled = AlphaIpcContract.hasCoreSignature(
            this,
            AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE
        );
        boolean nativeInboxInstalled = AlphaIpcContract.hasCoreSignature(
            this,
            AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE
        );
        boolean legacySettingsInstalled = AlphaIpcContract.hasCoreSignature(
            this,
            AlphaBillingReturnActivity.LEGACY_SETTINGS_PACKAGE
        );
        boolean oobeIncomplete = nativeSettingsInstalled && AlphaBillingReturnActivity.isNativeOobeIncomplete(this);
        String target = resolveReturnPackage(
            callerPkg,
            callerTrusted,
            MainActivity.isLive(),
            oobeIncomplete,
            nativeSettingsInstalled,
            nativeInboxInstalled,
            legacySettingsInstalled,
            getPackageName()
        );
        if (target != null && !target.isBlank()) {
            AlphaBillingReturnActivity.bringPackageToFront(this, target);
        }
        if (getTaskId() == MainActivity.liveTaskId()) finish();
        else finishAndRemoveTask();
        overridePendingTransition(0, 0);
    }

    static String resolveReturnPackage(
        String callerPkg,
        boolean callerTrusted,
        boolean mainLive,
        boolean oobeIncomplete,
        boolean nativeSettingsInstalled,
        boolean nativeInboxInstalled,
        boolean legacySettingsInstalled,
        String corePackage
    ) {
        if (callerPkg != null && !AlphaIpcContract.CORE_PACKAGE.equals(callerPkg) && callerTrusted) {
            return callerPkg;
        }
        if (mainLive) {
            return corePackage;
        }
        if (oobeIncomplete && nativeSettingsInstalled) {
            return AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        }
        if (nativeInboxInstalled) {
            return AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE;
        }
        if (nativeSettingsInstalled) {
            return AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        }
        if (legacySettingsInstalled) {
            return AlphaBillingReturnActivity.LEGACY_SETTINGS_PACKAGE;
        }
        return corePackage;
    }
}

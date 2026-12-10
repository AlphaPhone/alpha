package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaReturnRoutingTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaGoogleReturnActivity.consumeConnectCaller();
    }

    @Test
    public void billingReturnPrefersNativeSettingsOverLegacyWhenHeadless() {
        String core = "ai.alphacompute.alphaphone";
        String nativeSettings = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        String legacySettings = AlphaBillingReturnActivity.LEGACY_SETTINGS_PACKAGE;
        String nativeInbox = AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE;

        assertEquals(
            nativeInbox,
            AlphaBillingReturnActivity.resolveReturnPackage(nativeInbox, true, false, true, true, core)
        );
        assertEquals(
            core,
            AlphaBillingReturnActivity.resolveReturnPackage(null, false, true, true, true, core)
        );
        assertEquals(
            nativeSettings,
            AlphaBillingReturnActivity.resolveReturnPackage(null, false, false, true, true, core)
        );
        assertEquals(
            legacySettings,
            AlphaBillingReturnActivity.resolveReturnPackage(null, false, false, false, true, core)
        );
        assertEquals(
            nativeSettings,
            AlphaBillingReturnActivity.resolveReturnPackage(nativeInbox, false, false, true, false, core)
        );
        assertEquals(
            core,
            AlphaBillingReturnActivity.resolveReturnPackage(null, false, false, false, false, core)
        );
    }

    @Test
    public void googleReturnResolvesInitiatingAppOrOobeOrInboxOnHeadlessCore() {
        String core = "ai.alphacompute.alphaphone";
        String nativeSettings = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        String nativeInbox = AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE;
        String legacySettings = AlphaBillingReturnActivity.LEGACY_SETTINGS_PACKAGE;

        assertEquals(
            nativeSettings,
            AlphaGoogleReturnActivity.resolveReturnPackage(nativeSettings, true, false, false, true, true, false, core)
        );
        assertEquals(
            nativeInbox,
            AlphaGoogleReturnActivity.resolveReturnPackage(nativeInbox, true, false, true, true, true, false, core)
        );
        assertEquals(
            core,
            AlphaGoogleReturnActivity.resolveReturnPackage(null, false, true, false, true, true, true, core)
        );
        assertEquals(
            nativeSettings,
            AlphaGoogleReturnActivity.resolveReturnPackage(null, false, false, true, true, true, false, core)
        );
        assertEquals(
            nativeInbox,
            AlphaGoogleReturnActivity.resolveReturnPackage(null, false, false, false, true, true, false, core)
        );
        assertEquals(
            nativeSettings,
            AlphaGoogleReturnActivity.resolveReturnPackage(null, false, false, false, true, false, false, core)
        );
        assertEquals(
            legacySettings,
            AlphaGoogleReturnActivity.resolveReturnPackage(null, false, false, false, false, false, true, core)
        );
        assertEquals(
            core,
            AlphaGoogleReturnActivity.resolveReturnPackage(null, false, false, false, false, false, false, core)
        );

        AlphaGoogleReturnActivity.recordConnectCaller(nativeSettings);
        assertEquals(nativeSettings, AlphaGoogleReturnActivity.consumeConnectCaller());
        assertNull(AlphaGoogleReturnActivity.consumeConnectCaller());
    }

    @Test
    public void returnIntentResumesWelcomeSetupDuringOobeAndLauncherAfterOobe() {
        Intent oobeIntent = AlphaBillingReturnActivity.buildReturnIntent(
            app,
            AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE,
            true
        );
        assertEquals(AlphaBillingReturnActivity.ACTION_WELCOME_SETUP, oobeIntent.getAction());
        assertEquals(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, oobeIntent.getPackage());
        assertTrue(oobeIntent.getBooleanExtra(AlphaBillingReturnActivity.EXTRA_AUTO_LAUNCH, false));
        assertTrue(oobeIntent.getBooleanExtra(AlphaBillingReturnActivity.EXTRA_RESUME_RETURN, false));
        assertTrue((oobeIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
        assertTrue((oobeIntent.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0);
        assertTrue((oobeIntent.getFlags() & Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) != 0);

        Intent hubIntent = AlphaBillingReturnActivity.buildReturnIntent(
            app,
            AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE,
            false
        );
        assertEquals(Intent.ACTION_MAIN, hubIntent.getAction());
        assertTrue(hubIntent.hasCategory(Intent.CATEGORY_LAUNCHER));
        assertEquals(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, hubIntent.getPackage());
    }

    @Test
    public void signInHostAndReturnHelperDetectCoreSignedOobeStatus() {
        Signature coreSig = new Signature(new byte[] {0x11, 0x22, 0x33, 0x44});
        Signature foreignSig = new Signature(new byte[] {0x55, 0x66, 0x77, 0x01});
        installSignedPackage(AlphaIpcContract.CORE_PACKAGE, coreSig);
        installSignedPackage(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, foreignSig);
        final boolean[] completed = {false};
        final boolean[] configured = {false};
        ShadowContentResolver.registerProviderInternal("ai.alphacompute.os.settings.oobe", new ContentProvider() {
            @Override public boolean onCreate() {
                return true;
            }

            @Override public Cursor query(
                Uri uri,
                String[] projection,
                String selection,
                String[] selectionArgs,
                String sortOrder
            ) {
                MatrixCursor cursor = new MatrixCursor(new String[] {"oobe_completed", "configured"});
                cursor.addRow(new Object[] {completed[0] ? 1 : 0, configured[0] ? 1 : 0});
                return cursor;
            }

            @Override public String getType(Uri uri) {
                return null;
            }

            @Override public Uri insert(Uri uri, ContentValues values) {
                return null;
            }

            @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
                return 0;
            }

            @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
                return 0;
            }
        });

        assertFalse(AlphaBillingReturnActivity.isNativeOobeIncomplete(app));

        installSignedPackage(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, coreSig);
        assertTrue(AlphaBillingReturnActivity.isNativeOobeIncomplete(app));

        configured[0] = true;
        assertTrue(AlphaBillingReturnActivity.isNativeOobeIncomplete(app));

        AlphaCoreSignInHost host = new AlphaCoreSignInHost(app);
        host.restoreCallerPackage(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE);
        Intent startedOobe = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(startedOobe);
        assertEquals(AlphaBillingReturnActivity.ACTION_WELCOME_SETUP, startedOobe.getAction());
        assertEquals(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, startedOobe.getPackage());
        assertTrue(startedOobe.getBooleanExtra(AlphaBillingReturnActivity.EXTRA_AUTO_LAUNCH, false));
        assertTrue(startedOobe.getBooleanExtra(AlphaBillingReturnActivity.EXTRA_RESUME_RETURN, false));

        completed[0] = true;
        assertFalse(AlphaBillingReturnActivity.isNativeOobeIncomplete(app));

        host.restoreCallerPackage(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE);
        Intent startedHub = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(startedHub);
        assertEquals(Intent.ACTION_MAIN, startedHub.getAction());
        assertEquals(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, startedHub.getPackage());
    }

    private void installSignedPackage(String packageName, Signature signature) {
        PackageInfo info = new PackageInfo();
        info.packageName = packageName;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = packageName;
        info.signatures = new Signature[] {signature};
        info.signingInfo = new SigningInfo();
        Shadows.shadowOf(info.signingInfo).setSignatures(info.signatures);
        Shadows.shadowOf(app.getPackageManager()).installPackage(info);
    }
}

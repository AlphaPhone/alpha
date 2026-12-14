package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CompletableFuture;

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
    }

    private static final String LINK = "https://" + BuildConfig.CLOUD_APP_LINK_HOST + "/alphaphone/connect/return";

    private static Uri request(String state) {
        return Uri.parse(LINK + "?state=" + state);
    }

    private static Intent returned(String state) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse(LINK + "#state=" + state + "&result=connected&connectionId=fixture"));
    }

    @Test public void aManagedBrowserReturnRequiresTheSameOriginAndConfirmedVisit() throws Exception {
        String inbox = AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE;
        String state = "0123456789_abcdefghijklmnopqrstuvwxyz-ABCDE";
        android.provider.Settings.Global.putInt(app.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 11);
        byte[] body = new org.json.JSONObject().put("redirectUrl", request(state).toString()).toString()
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Runnable confirm = AlphaGoogleReturnActivity.begin(app, inbox, 9, body);
        assertNotNull(confirm);
        long now = android.os.SystemClock.elapsedRealtime();
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(state), 9, 11, now));
        confirm.run();
        var stored = app.getSharedPreferences("google-return-visits", Application.MODE_PRIVATE).getString(inbox, "");
        assertFalse(stored.isEmpty());
        assertFalse(stored.contains(state));
        assertFalse(stored.contains("https"));
        for (String wrong : new String[] {
            "https://other.example/alphaphone/connect/return",
            LINK.replace("https:", "http:"), LINK + "/extra", LINK + "?state=" + state
        }) {
            var foreign = new Intent(Intent.ACTION_VIEW, Uri.parse(wrong + "#state=" + state + "&result=failed"));
            assertNull(AlphaGoogleReturnActivity.consume(app, foreign, 9, 11, now));
        }
        var failed = new Intent(Intent.ACTION_VIEW, Uri.parse(LINK + "#state=" + state + "&result=failed"));
        assertEquals(inbox, AlphaGoogleReturnActivity.consume(app, failed, 9, 11, now));
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(state), 9, 11, now));
    }

    @Test public void independentGoogleReturnsReopenTheirOwnAppOnceAndPreserveSetup() {
        String settings = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        String inbox = AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE;
        String first = "A".repeat(43), second = "B".repeat(43);
        AlphaGoogleReturnActivity.reserve(app, settings, 3, request(first), 5, 100).run();
        AlphaGoogleReturnActivity.reserve(app, inbox, 3, request(second), 5, 101).run();
        var resumed = new android.content.ContextWrapper(app);
        assertEquals(settings, AlphaGoogleReturnActivity.consume(resumed, returned(first), 3, 5, 102));
        assertNull(AlphaGoogleReturnActivity.consume(resumed, returned(first), 3, 5, 103));
        var denied = new Intent(Intent.ACTION_VIEW, Uri.parse(LINK + "#state=" + second + "&result=denied"));
        assertEquals(inbox, AlphaGoogleReturnActivity.consume(resumed, denied, 3, 5, 104));
        assertNull(AlphaGoogleReturnActivity.consume(resumed, denied, 3, 5, 105));
        assertEquals("account", AlphaGoogleReturnActivity.returnIntent(app, settings, false).getStringExtra(settings + ".EXTRA_ROUTE"));
        assertEquals(AlphaBillingReturnActivity.ACTION_WELCOME_SETUP,
            AlphaGoogleReturnActivity.returnIntent(app, settings, true).getAction());
        assertFalse(AlphaGoogleReturnActivity.returnIntent(app, inbox, false).hasExtra(settings + ".EXTRA_ROUTE"));
    }

    @Test public void aSupersededOrUnconfirmedGoogleVisitNeverSelectsTheNewerCaller() {
        String settings = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        String first = "C".repeat(43), second = "D".repeat(43);
        Runnable old = AlphaGoogleReturnActivity.reserve(app, settings, 3, request(first), 5, 100);
        Runnable latest = AlphaGoogleReturnActivity.reserve(app, settings, 3, request(second), 5, 101);
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(second), 3, 5, 102));
        latest.run();
        old.run();
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(first), 3, 5, 103));
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(second), 4, 5, 104));
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(second), 3, 6, 105));
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(second).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY), 3, 5, 106));
        var repeated = new Intent(Intent.ACTION_VIEW, Uri.parse(LINK + "#state=" + second + "&result=failed&state=" + second));
        assertNull(AlphaGoogleReturnActivity.consume(app, repeated, 3, 5, 107));
        assertEquals(settings, AlphaGoogleReturnActivity.consume(app, returned(second), 3, 5, 108));
        latest.run();
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(second), 3, 5, 109));
        assertNull(AlphaGoogleReturnActivity.reserve(app, "other", 3, request(first), 5, 110));
        assertNull(AlphaGoogleReturnActivity.reserve(app, settings, 3, Uri.parse(LINK), 5, 111));
        AlphaGoogleReturnActivity.reserve(app, settings, 3, request(first), 5, 112).run();
        assertNull(AlphaGoogleReturnActivity.consume(app, returned(first), 3, 5, 600_112));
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
        var settings = AlphaCoreSignInHost.browserReturnPackage(
            AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, "startGoogle", null);
        var receipt = new org.json.JSONObject(java.util.Map.of("verdict", "factor-asked", "attempt", 1));
        host.resolvePending(settings, new CompletableFuture<>()).accept(receipt);
        Intent startedOobe = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(startedOobe);
        assertEquals(AlphaBillingReturnActivity.ACTION_WELCOME_SETUP, startedOobe.getAction());
        assertEquals(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, startedOobe.getPackage());
        assertTrue(startedOobe.getBooleanExtra(AlphaBillingReturnActivity.EXTRA_AUTO_LAUNCH, false));
        assertTrue(startedOobe.getBooleanExtra(AlphaBillingReturnActivity.EXTRA_RESUME_RETURN, false));

        completed[0] = true;
        assertFalse(AlphaBillingReturnActivity.isNativeOobeIncomplete(app));

        host.resolvePending(settings, new CompletableFuture<>()).accept(receipt);
        Intent startedHub = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(startedHub);
        assertEquals(Intent.ACTION_MAIN, startedHub.getAction());
        assertEquals(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, startedHub.getPackage());

        var replay = new org.json.JSONObject(java.util.Map.of(AlphaBillingReturnActivity.EXTRA_RESUME_RETURN, true));
        var welcome = AlphaCoreSignInHost.browserReturnPackage(
            AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, "startGoogle", replay);
        assertNull(welcome);
        var first = new CompletableFuture<String>();
        var finishHub = host.resolvePending(settings, first);
        var rejected = new CompletableFuture<String>();
        var finishWelcome = host.resolvePending(welcome, rejected);
        rejected.complete("busy");
        finishWelcome.accept(receipt);
        host.resolvePending(welcome, new CompletableFuture<>()).accept(receipt);
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());

        finishHub.accept(receipt);
        Intent resumed = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(resumed);
        assertEquals(Intent.ACTION_MAIN, resumed.getAction());
        assertEquals(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, resumed.getPackage());
        finishHub.accept(receipt);
        var timeout = new CompletableFuture<String>();
        var expired = host.resolvePending(settings, timeout);
        timeout.cancel(false);
        expired.accept(receipt);
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());

        assertEquals(AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE, AlphaCoreSignInHost.browserReturnPackage(
            AlphaBillingReturnActivity.NATIVE_INBOX_PACKAGE, "startGoogle", replay));
        assertEquals(AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, AlphaCoreSignInHost.browserReturnPackage(
            AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, "upgradeMailLease", replay));
        assertNull(AlphaCoreSignInHost.browserReturnPackage(
            AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE, "verify", replay));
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

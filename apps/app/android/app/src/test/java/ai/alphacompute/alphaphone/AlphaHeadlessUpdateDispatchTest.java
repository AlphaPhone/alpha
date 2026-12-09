package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.AlphaSuitePolicy;
import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import android.os.UserManager;
import android.provider.Settings;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaHeadlessUpdateDispatchTest {
    private static final String VALID_SHA = "a".repeat(64);
    private static final String VALID_MANIFEST_SHA = "b".repeat(64);
    private static final String VALID_URL = "https://updates.alphaphone.dev/alpha-core.apk";

    private Application app;

    @Before
    public void setUp() {
        LauncherUpdateCoordinator.resetForTest();
        app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).clearNextStartedActivities();
    }

    @After
    public void tearDown() {
        LauncherUpdateCoordinator.resetForTest();
    }

    @Test
    public void preflightHeadlessInstallValidatesAllFailClosedGuards() throws Exception {
        JSONObject validManual = new JSONObject()
            .put("apkUrl", VALID_URL)
            .put("sha256", VALID_SHA)
            .put("sizeBytes", 1024L * 1024L)
            .put("versionCode", 2000L)
            .put("manifestSha256", VALID_MANIFEST_SHA)
            .put("automatic", false);

        LauncherUpdateCoordinator.HeadlessInstallPreflight admittedManual =
            LauncherUpdateCoordinator.preflightHeadlessInstall(validManual, true, "supported", 1457L);
        assertTrue(admittedManual.admitted());
        assertFalse(admittedManual.automatic());
        assertEquals(VALID_URL, admittedManual.apkUrl());
        assertEquals(VALID_SHA, admittedManual.sha256());
        assertEquals(VALID_MANIFEST_SHA, admittedManual.manifestSha256());
        assertEquals(1024L * 1024L, admittedManual.sizeBytes());
        assertEquals(2000L, admittedManual.versionCode());

        LauncherUpdateCoordinator.HeadlessInstallPreflight needsPermManual =
            LauncherUpdateCoordinator.preflightHeadlessInstall(validManual, false, "permission-required", 1457L);
        assertFalse(needsPermManual.admitted());
        assertTrue(needsPermManual.needsPermissionSettings());
        assertEquals("permission-required", needsPermManual.immediateResult().getString("status"));

        JSONObject validAuto = new JSONObject(validManual.toString()).put("automatic", true);
        LauncherUpdateCoordinator.HeadlessInstallPreflight autoStarting =
            LauncherUpdateCoordinator.preflightHeadlessInstall(validAuto, true, "starting", 1457L);
        assertFalse(autoStarting.admitted());
        assertFalse(autoStarting.needsPermissionSettings());
        assertEquals("starting", autoStarting.immediateResult().getString("status"));

        LauncherUpdateCoordinator.HeadlessInstallPreflight autoNoPerm =
            LauncherUpdateCoordinator.preflightHeadlessInstall(validAuto, false, "supported", 1457L);
        assertFalse(autoNoPerm.admitted());
        assertFalse(autoNoPerm.needsPermissionSettings());
        assertEquals("permission-required", autoNoPerm.immediateResult().getString("status"));

        JSONObject autoMissingManifest = new JSONObject(validAuto.toString());
        autoMissingManifest.remove("manifestSha256");
        LauncherUpdateCoordinator.HeadlessInstallPreflight autoNoManifest =
            LauncherUpdateCoordinator.preflightHeadlessInstall(autoMissingManifest, true, "supported", 1457L);
        assertFalse(autoNoManifest.admitted());
        assertEquals("offer-unavailable", autoNoManifest.immediateResult().getString("status"));

        JSONObject badAutomatic = new JSONObject(validManual.toString()).put("automatic", "yes");
        LauncherUpdateCoordinator.HeadlessInstallPreflight badAutoRes =
            LauncherUpdateCoordinator.preflightHeadlessInstall(badAutomatic, true, "supported", 1457L);
        assertFalse(badAutoRes.admitted());
        assertEquals("INVALID", badAutoRes.errorCode());

        JSONObject badManifest = new JSONObject(validManual.toString()).put("manifestSha256", "not-hex");
        LauncherUpdateCoordinator.HeadlessInstallPreflight badManifestRes =
            LauncherUpdateCoordinator.preflightHeadlessInstall(badManifest, true, "supported", 1457L);
        assertFalse(badManifestRes.admitted());
        assertEquals("offer-unavailable", badManifestRes.immediateResult().getString("status"));

        JSONObject insecureUrl = new JSONObject(validManual.toString()).put("apkUrl", "http://updates.alphaphone.dev/a.apk");
        assertEquals("INVALID", LauncherUpdateCoordinator.preflightHeadlessInstall(insecureUrl, true, "supported", 1457L).errorCode());

        JSONObject badSha = new JSONObject(validManual.toString()).put("sha256", "xyz");
        assertEquals("INVALID", LauncherUpdateCoordinator.preflightHeadlessInstall(badSha, true, "supported", 1457L).errorCode());

        JSONObject downgrade = new JSONObject(validManual.toString()).put("versionCode", 1457L);
        assertEquals("INVALID", LauncherUpdateCoordinator.preflightHeadlessInstall(downgrade, true, "supported", 1457L).errorCode());

        JSONObject oversized = new JSONObject(validManual.toString()).put("sizeBytes", LauncherUpdatePolicy.UPDATE_MAX_BYTES + 1L);
        assertEquals("INVALID", LauncherUpdateCoordinator.preflightHeadlessInstall(oversized, true, "supported", 1457L).errorCode());
    }

    @Test
    public void dispatchInstallUpdateHandlesPermissionAndValidationThroughCoordinator() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        long higherVersion = BuildConfig.VERSION_CODE + 10L;
        JSONObject validPayload = new JSONObject()
            .put("apkUrl", VALID_URL)
            .put("sha256", VALID_SHA)
            .put("sizeBytes", 2048L)
            .put("versionCode", higherVersion)
            .put("manifestSha256", VALID_MANIFEST_SHA)
            .put("automatic", false);

        Shadows.shadowOf(app).denyPermissions("android.permission.INSTALL_SELF_UPDATES");
        JSONObject permReply = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaDevice", "installUpdate", validPayload.toString())
        );
        assertTrue(permReply.getBoolean("ok"));
        assertEquals("permission-required", permReply.getJSONObject("result").getString("status"));
        Intent settingsIntent = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(settingsIntent);
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settingsIntent.getAction());
        assertEquals("package:" + app.getPackageName(), String.valueOf(settingsIntent.getData()));
        assertTrue((settingsIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);

        Shadows.shadowOf(app).grantPermissions("android.permission.INSTALL_SELF_UPDATES");

        JSONObject invalidUrl = new JSONObject(validPayload.toString()).put("apkUrl", "http://example.com/a.apk");
        JSONObject invalidReply = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaDevice", "installUpdate", invalidUrl.toString())
        );
        assertFalse(invalidReply.getBoolean("ok"));
        assertEquals("INVALID", invalidReply.getString("error"));
        assertEquals("Update request is invalid", invalidReply.getString("message"));

        JSONObject badManifest = new JSONObject(validPayload.toString()).put("manifestSha256", "short");
        JSONObject offerReply = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaDevice", "installUpdate", badManifest.toString())
        );
        assertTrue(offerReply.getBoolean("ok"));
        assertEquals("offer-unavailable", offerReply.getJSONObject("result").getString("status"));
    }

    @Test
    public void dispatchContinueUpdateFailsClosedWithoutValidCommittingSession() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        JSONObject missingActivation = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaDevice", "continueUpdate", "{}")
        );
        assertFalse(missingActivation.getBoolean("ok"));
        assertEquals("UNAVAILABLE", missingActivation.getString("error"));
        assertEquals("Update confirmation unavailable", missingActivation.getString("message"));

        JSONObject wrongBridge = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(
                app,
                policy,
                "AlphaDevice",
                "continueUpdate",
                new JSONObject().put("activationId", "act-1").put("bridgeId", "other").toString()
            )
        );
        assertFalse(wrongBridge.getBoolean("ok"));
        assertEquals("UNAVAILABLE", wrongBridge.getString("error"));

        JSONObject absentRecord = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(
                app,
                policy,
                "AlphaDevice",
                "continueUpdate",
                new JSONObject().put("activationId", "act-1").put("bridgeId", "headless").toString()
            )
        );
        assertFalse(absentRecord.getBoolean("ok"));
        assertEquals("UNAVAILABLE", absentRecord.getString("error"));
        assertEquals("Update confirmation unavailable", absentRecord.getString("message"));
    }

    @Test
    public void dispatchUpdateStateAndHeadlessBridgeLaunchConfirmationSafely() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        JSONObject stateReply = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaDevice", "updateState", "{}")
        );
        assertTrue(stateReply.getBoolean("ok"));
        JSONObject state = stateReply.getJSONObject("result");
        assertEquals("headless", state.getString("bridgeId"));
        assertFalse(state.getBoolean("pending"));
        assertTrue(state.getBoolean("idle"));

        LauncherUpdateCoordinator.BridgeClient bridge = LauncherUpdateCoordinator.get(app).headlessBridge();
        assertEquals("headless", bridge.bridgeId());
        assertNull(bridge.activity());
        assertFalse(bridge.isDestroyed());

        UserManager userManager = app.getSystemService(UserManager.class);
        Shadows.shadowOf(userManager).setUserUnlocked(true);
        assertTrue(bridge.canLaunchConfirmation());
        AtomicBoolean ranOnMain = new AtomicBoolean(false);
        bridge.runConfirmationOnMain(() -> ranOnMain.set(true));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(ranOnMain.get());
        Intent confirm = new Intent("android.content.pm.action.CONFIRM_INSTALL");
        assertTrue(bridge.launchConfirmation(confirm));
        Intent launched = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(launched);
        assertEquals("android.content.pm.action.CONFIRM_INSTALL", launched.getAction());
        assertTrue((launched.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);

        Shadows.shadowOf(userManager).setUserUnlocked(false);
        assertFalse(bridge.canLaunchConfirmation());
        assertFalse(bridge.automaticUpdateReady());
        assertFalse(bridge.launchConfirmation(confirm));
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
    }
}

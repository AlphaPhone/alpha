package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.ipc.AlphaPlatformBrokerService;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.PowerManager;
import android.os.UserManager;
import android.provider.Settings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaHeadlessUpdateDispatchTest {
    private static final String VALID_SHA = "a".repeat(64);
    private static final String VALID_MANIFEST_SHA = "b".repeat(64);
    private static final String VALID_URL = "https://updates.alphaphone.dev/alpha-core.apk";
    private static final String INSTALLER_PACKAGE = "com.android.packageinstaller";
    private static final int TEST_BOOT_COUNT = 7;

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
    public void signedCoreAndLauncherArchivesAndOffersOnlyAdmitMatchingFlavor() throws Exception {
        var packages = Shadows.shadowOf(app.getPackageManager());
        LauncherUpdateCoordinator coordinator = LauncherUpdateCoordinator.get(app);
        long nextCode = (long) BuildConfig.VERSION_CODE + 10L;

        for (LauncherApkVariant installedFlavor : LauncherApkVariant.values()) {
            packages.installPackage(variantPackage(app, installedFlavor, BuildConfig.VERSION_CODE));
            String signer = LauncherUpdateCoordinator.appSigner(app);
            LauncherApkVariant oppositeFlavor =
                installedFlavor == LauncherApkVariant.CORE ? LauncherApkVariant.LAUNCHER : LauncherApkVariant.CORE;

            JSONObject matchingOffer = new JSONObject()
                .put("schema", "alpha-update/v1")
                .put("variant", installedFlavor.wireName)
                .put("signerSha256", signer)
                .put("apkUrl", VALID_URL)
                .put("sha256", VALID_SHA)
                .put("sizeBytes", 4096L)
                .put("versionCode", nextCode);
            JSONObject oppositeOffer = new JSONObject(matchingOffer.toString())
                .put("variant", oppositeFlavor.wireName);
            JSONObject indexManifest = new JSONObject()
                .put("schema", "alpha-update/index-v1")
                .put("releases", new JSONArray().put(oppositeOffer).put(matchingOffer));

            LauncherUpdateCoordinator.ParsedOffer selected = LauncherUpdateCoordinator.parseOfferForPhone(
                indexManifest.toString().getBytes(StandardCharsets.UTF_8),
                installedFlavor,
                signer
            );
            assertNotNull(selected);
            assertEquals(installedFlavor.wireName, selected.release().getString("variant"));
            assertNull(LauncherUpdateCoordinator.parseOfferForPhone(
                oppositeOffer.toString().getBytes(StandardCharsets.UTF_8),
                installedFlavor,
                signer
            ));

            Path stagedMatching = Files.createTempFile(app.getCacheDir().toPath(), "alpha-match-", ".apk");
            Path stagedCrossed = Files.createTempFile(app.getCacheDir().toPath(), "alpha-cross-", ".apk");
            try {
                packages.setPackageArchiveInfo(stagedMatching.toString(), variantPackage(app, installedFlavor, nextCode));
                assertEquals(35, coordinator.validateArchive(stagedMatching, nextCode, signer));

                packages.setPackageArchiveInfo(stagedCrossed.toString(), variantPackage(app, oppositeFlavor, nextCode));
                assertThrows(IOException.class, () -> coordinator.validateArchive(stagedCrossed, nextCode, signer));
                assertFalse(Files.exists(stagedCrossed));
            } finally {
                Files.deleteIfExists(stagedMatching);
                Files.deleteIfExists(stagedCrossed);
            }
        }

        packages.installPackage(variantPackage(app, LauncherApkVariant.CORE, BuildConfig.VERSION_CODE));
        String signer = LauncherUpdateCoordinator.appSigner(app);
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        int legacySessionId = installer.createSession(
            new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        );
        PackageInstaller.SessionInfo legacySession = installer.getSessionInfo(legacySessionId);
        String legacyReferrer = "alpha-update://" + app.getPackageName() + "/" + nextCode + "/" + VALID_SHA
            + "/" + signer + "/" + TEST_BOOT_COUNT + "/intent";
        ReflectionHelpers.setField(legacySession, "installerPackageName", app.getPackageName());
        ReflectionHelpers.setField(legacySession, "referrerUri", Uri.parse(legacyReferrer));
        assertNull(coordinator.findPendingSession(installer));
        assertNull(installer.getSessionInfo(legacySessionId));
    }

    @Test
    public void headlessPendingConfirmationAndPassiveWorkerNeverAutoLaunchUi() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        configureInteractiveUnlockedDevice(app, true, false, false, true);
        Settings.Global.putInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, TEST_BOOT_COUNT);
        Shadows.shadowOf(app.getPackageManager()).installPackage(
            variantPackage(app, LauncherApkVariant.CORE, BuildConfig.VERSION_CODE)
        );
        LauncherUpdateCoordinator coordinator = LauncherUpdateCoordinator.get(app);
        LauncherUpdateCoordinator.BridgeClient bridge = coordinator.headlessBridge();
        assertEquals("headless", bridge.bridgeId());
        assertNull(bridge.activity());
        assertFalse(bridge.inFront());
        assertFalse(bridge.canLaunchConfirmation());
        assertFalse(bridge.launchConfirmation(new Intent(UpdateConfirmationReceipt.ACTION_CONFIRM_INSTALL)));
        AtomicBoolean ranCallback = new AtomicBoolean(false);
        bridge.runConfirmationOnMain(() -> ranCallback.set(true));
        assertFalse(ranCallback.get());
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());

        long nextCode = (long) BuildConfig.VERSION_CODE + 10L;
        String activationId = "e115e240-34e4-4d3b-be7b-f634c9b80271";
        int sessionId = createSealedCoreSession(app, activationId, nextCode, false);
        Intent confirm = registerSystemConfirmIntent(app, sessionId);
        deliverStatusPendingUserAction(app, activationId, sessionId, confirm);
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());

        JSONObject stateReply = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaDevice", "updateState", "{}")
        );
        assertTrue(stateReply.getBoolean("ok"));
        JSONObject state = stateReply.getJSONObject("result");
        assertEquals("headless", state.getString("bridgeId"));
        assertTrue(state.getBoolean("pending"));
        assertEquals("paused", state.getString("phase"));
        assertEquals(activationId, state.getString("activationId"));
        assertTrue(state.getBoolean("canContinue"));
    }

    @Test
    public void passiveWorkerPendingConfirmationNeverOpensConfirmationUi() throws Exception {
        configureInteractiveUnlockedDevice(app, true, false, false, true);
        Settings.Global.putInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, TEST_BOOT_COUNT);
        Shadows.shadowOf(app.getPackageManager()).installPackage(
            variantPackage(app, LauncherApkVariant.CORE, BuildConfig.VERSION_CODE)
        );
        LauncherUpdateCoordinator.get(app);
        long nextCode = (long) BuildConfig.VERSION_CODE + 10L;
        String passiveActivationId = "e115e240-34e4-4d3b-be7b-f634c9b80272";
        int passiveSessionId = createSealedCoreSession(app, passiveActivationId, nextCode, true);
        Intent passiveConfirm = registerSystemConfirmIntent(app, passiveSessionId);
        deliverStatusPendingUserAction(app, passiveActivationId, passiveSessionId, passiveConfirm);
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
    }

    // spec/app/notices/collection.md, "The phone lists Alpha's own notices still out while their channel is on and the phone unlocked, whatever the listener consent"
    @Test
    public void signedCallersCannotReadTheAndroidShadeThroughTheCorePluginBridge() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("private", "Updates", NotificationManager.IMPORTANCE_DEFAULT));
        manager.notify("private-post-tag", 3, new Notification.Builder(app, "private")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Private appointment")
            .setContentText("Only the previous owner should see this")
            .build());
        var posted = java.util.Arrays.stream(manager.getActiveNotifications())
            .filter(row -> "private-post-tag".equals(row.getTag())).findFirst().orElseThrow();

        for (boolean locked : new boolean[] {false, true}) {
            configureInteractiveUnlockedDevice(app, true, locked, locked, true);
            for (String caller : new String[] {"ai.alphacompute.native.notes", AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE,
                    "ai.alphacompute.settings", AlphaIpcContract.CORE_PACKAGE}) {
                JSONObject reply = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                    app, policy, caller, "ElizaNotifications", "list", "{}"
                ));
                assertFalse(reply.getBoolean("ok"));
                assertEquals("UNIMPLEMENTED", reply.getString("error"));
                assertFalse(reply.has("result"));
                assertFalse(reply.toString().contains(posted.getKey()));
                assertFalse(reply.toString().contains(posted.getTag()));
                assertFalse(reply.toString().contains("Private appointment"));
            }
            JSONObject status = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                app, policy, AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE, "ElizaNotifications", "status", "{}"
            ));
            assertTrue(status.getBoolean("ok"));
            assertFalse(status.getJSONObject("result").has("items"));
        }
        assertTrue(java.util.Arrays.stream(manager.getActiveNotifications()).anyMatch(row -> row.getKey().equals(posted.getKey())));
        manager.cancel(posted.getTag(), posted.getId());
    }

    // spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
    @Test
    public void digestRowsLeasesAndNoticeTokensRequireAnUnlockedWorkflowsOrCoreCaller() throws Exception {
        var policy = AlphaSuitePolicy.defaults();
        String[] methods = {"read", "peekNotice", "settleNotice", "syncManual", "setBackground", "enableNotifications"};
        configureInteractiveUnlockedDevice(app, true, false, false, true);
        for (String caller : new String[] {null, "", "ai.alphacompute.native.notes", "ai.alphacompute.inbox",
                "ai.alphacompute.settings", "ai.alphacompute.workflows.other"}) {
            for (String method : methods) {
                JSONObject reply = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                    app, policy, caller, "AlphaHostedDigestDelivery", method, "{}"
                ));
                assertEquals("UNAUTHORIZED", reply.getString("error"));
                assertFalse(reply.has("result"));
            }
        }
        configureInteractiveUnlockedDevice(app, true, true, true, true);
        for (String caller : new String[] {AlphaIpcContract.CORE_PACKAGE, "ai.alphacompute.workflows", "ai.alphacompute.native.workflows"}) {
            for (String method : methods) {
                JSONObject reply = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                    app, policy, caller, "AlphaHostedDigestDelivery", method, "{}"
                ));
                assertEquals("LOCKED", reply.getString("error"));
                assertFalse(reply.has("result"));
            }
        }
    }

    @Test
    public void notificationPolicyAndHistoryRequireTheUnlockedSettingsCaller() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        for (String method : new String[] {"crossAppStatus", "notificationApps", "notificationHistory", "setNotificationPolicy",
                 "resumeCrossApp", "pauseCrossApp", "clearNotificationHistory"}) {
            JSONObject denied = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                app, policy, "ai.alphacompute.native.notes", "ElizaNotifications", method, "{}"
            ));
            assertFalse(denied.getBoolean("ok"));
            assertEquals("UNAUTHORIZED", denied.getString("error"));
        }
        configureInteractiveUnlockedDevice(app, true, true, true, true);
        for (String method : new String[] {"crossAppStatus", "notificationHistory", "notificationApps"}) {
            JSONObject locked = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                app, policy, AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE, "ElizaNotifications", method, "{}"
            ));
            assertEquals("LOCKED", locked.getString("error"));
        }
    }

    @Test
    public void explicitContinueUpdateRequiresVisibleOwnerSettingsAndReturnsOpenedOnlyAfterLaunch() throws Exception {
        assertTrue(AlphaPlatformBrokerService.isUpdateControlAllowed(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE));
        assertTrue(AlphaPlatformBrokerService.isUpdateControlAllowed("ai.alphacompute.settings"));
        assertTrue(AlphaPlatformBrokerService.isUpdateControlAllowed(AlphaIpcContract.CORE_PACKAGE));
        assertFalse(AlphaPlatformBrokerService.isUpdateControlAllowed("ai.alphacompute.notes"));
        assertFalse(AlphaPlatformBrokerService.isUpdateControlAllowed("com.example.untrusted"));
        assertFalse(AlphaPlatformBrokerService.isUpdateControlAllowed(null));

        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        Settings.Global.putInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, TEST_BOOT_COUNT);
        Shadows.shadowOf(app.getPackageManager()).installPackage(
            variantPackage(app, LauncherApkVariant.CORE, BuildConfig.VERSION_CODE)
        );
        LauncherUpdateCoordinator.get(app);
        configureInteractiveUnlockedDevice(app, true, false, false, true);

        long nextCode = (long) BuildConfig.VERSION_CODE + 12L;
        String activationId = "e115e240-34e4-4d3b-be7b-f634c9b80273";
        int sessionId = createSealedCoreSession(app, activationId, nextCode, false);
        Intent confirm = registerSystemConfirmIntent(app, sessionId);
        deliverStatusPendingUserAction(app, activationId, sessionId, confirm);
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());

        JSONObject missingOwnerFlag = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(
                app,
                policy,
                "AlphaDevice",
                "continueUpdate",
                new JSONObject().put("activationId", activationId).put("bridgeId", "headless").toString()
            )
        );
        assertFalse(missingOwnerFlag.getBoolean("ok"));
        assertEquals("UNAVAILABLE", missingOwnerFlag.getString("error"));
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());

        JSONObject assertedOwner = new JSONObject().put("activationId", activationId)
            .put("bridgeId", "headless").put("ownerInitiated", true);
        JSONObject reply = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaDevice", "continueUpdate", assertedOwner.toString())
        );
        assertFalse(reply.getBoolean("ok"));
        assertEquals("UNAVAILABLE", reply.getString("error"));
        String settings = AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE;
        installSettingsIdentity(new Signature(new byte[] {0x56}));
        assertEquals(Activity.RESULT_CANCELED, openConfirmation(settings, activationId));
        installSettingsIdentity(new Signature(new byte[] {0x12, 0x34}));
        assertEquals(Activity.RESULT_CANCELED, openConfirmation(null, activationId));
        assertEquals(Activity.RESULT_CANCELED, openConfirmation("ai.alphacompute.notes", activationId));
        assertEquals(Activity.RESULT_CANCELED, openConfirmation(settings, "stale-activation"));
        configureInteractiveUnlockedDevice(app, false, false, false, true);
        assertEquals(Activity.RESULT_CANCELED, openConfirmation(settings, activationId));
        configureInteractiveUnlockedDevice(app, true, false, true, true);
        assertEquals(Activity.RESULT_CANCELED, openConfirmation(settings, activationId));
        configureInteractiveUnlockedDevice(app, true, false, false, true);
        try (var owner = confirmationActivity(settings, activationId)) {
            owner.create().start().postCreate(null).resume().visible();
            assertNull(Shadows.shadowOf(app).getNextStartedActivity());
            owner.pause();
            assertTrue(owner.get().isFinishing());
            assertEquals(Activity.RESULT_CANCELED, Shadows.shadowOf(owner.get()).getResultCode());
        }
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
        assertEquals(Activity.RESULT_OK, openConfirmation(settings, activationId));
        Intent launched = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(launched);
        assertEquals(UpdateConfirmationReceipt.ACTION_CONFIRM_INSTALL, launched.getAction());
        assertEquals(INSTALLER_PACKAGE, launched.getPackage());
        assertEquals(sessionId, launched.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1));
        assertEquals(0, launched.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
        assertEquals(Activity.RESULT_CANCELED, openConfirmation(settings, activationId));
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
    }

    @Test
    @Config(shadows = MissingInstaller.class)
    public void explicitContinueUpdateFailsClosedWhenAndroidLaunchThrows() throws Exception {
        Settings.Global.putInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, TEST_BOOT_COUNT);
        Shadows.shadowOf(app.getPackageManager()).installPackage(
            variantPackage(app, LauncherApkVariant.CORE, BuildConfig.VERSION_CODE)
        );
        installSettingsIdentity(new Signature(new byte[] {0x12, 0x34}));
        configureInteractiveUnlockedDevice(app, true, false, false, true);
        LauncherUpdateCoordinator.get(app);
        String activationId = "e115e240-34e4-4d3b-be7b-f634c9b80274";
        int sessionId = createSealedCoreSession(app, activationId, (long) BuildConfig.VERSION_CODE + 14L, false);
        deliverStatusPendingUserAction(app, activationId, sessionId, registerSystemConfirmIntent(app, sessionId));
        assertEquals(Activity.RESULT_CANCELED, openConfirmation(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE, activationId));
        assertTrue(MissingInstaller.attempted);
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
    }

    @Implements(Activity.class)
    public static final class MissingInstaller extends ShadowActivity {
        static boolean attempted;
        @Implementation protected void startActivity(Intent intent) {
            assertEquals(UpdateConfirmationReceipt.ACTION_CONFIRM_INSTALL, intent.getAction());
            attempted = true;
            throw new ActivityNotFoundException("Installer unavailable");
        }
    }

    // spec/app/account/records.md, "Story: Restart after a failure that kept records"
    @Test
    public void onlyCurrentSignedSettingsCanPresentTheProtectedRecordsReview() {
        Shadows.shadowOf(app.getPackageManager()).installPackage(
            variantPackage(app, LauncherApkVariant.CORE, BuildConfig.VERSION_CODE)
        );
        String caller = AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE;
        installSettingsIdentity(new Signature(new byte[] {0x56}));
        try (var owner = recordsActivity(caller)) {
            assertTrue(owner.get().isFinishing());
        }
        installSettingsIdentity(new Signature(new byte[] {0x12, 0x34}));
        try (var owner = recordsActivity("ai.alphacompute.notes")) {
            assertTrue(owner.get().isFinishing());
        }
        try (var owner = recordsActivity(caller)) {
            assertFalse(owner.get().isFinishing());
            assertTrue((owner.get().getWindow().getAttributes().flags &
                android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0);
            var confirm = owner.get().findViewById(R.id.alpha_records_confirm);
            assertEquals(android.view.View.GONE, confirm.getVisibility());
            assertTrue(confirm.getFilterTouchesWhenObscured());
            owner.start().postCreate(null).resume().pause();
            assertTrue(owner.get().isFinishing());
        }
    }

    private ActivityController<AlphaRecordsActivity> recordsActivity(String caller) {
        var intent = new Intent(app, AlphaRecordsActivity.class)
            .putExtra(AlphaIpcContract.EXTRA_RECORDS_TICKET, "records-stale");
        var owner = Robolectric.buildActivity(AlphaRecordsActivity.class, intent);
        Shadows.shadowOf(owner.get()).setCallingPackage(caller);
        return owner.create();
    }

    private void installSettingsIdentity(Signature signature) {
        var settings = new PackageInfo();
        settings.packageName = AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE;
        settings.applicationInfo = new ApplicationInfo();
        settings.applicationInfo.packageName = settings.packageName;
        settings.signatures = new Signature[] {signature};
        settings.signingInfo = new SigningInfo();
        Shadows.shadowOf(settings.signingInfo).setSignatures(settings.signatures);
        Shadows.shadowOf(app.getPackageManager()).installPackage(settings);
    }

    private ActivityController<AlphaUpdateConfirmationActivity> confirmationActivity(String caller, String activationId) {
        var intent = new Intent(app, AlphaUpdateConfirmationActivity.class)
            .putExtra(AlphaIpcContract.EXTRA_UPDATE_ACTIVATION_ID, activationId);
        var controller = Robolectric.buildActivity(AlphaUpdateConfirmationActivity.class, intent);
        Shadows.shadowOf(controller.get()).setCallingPackage(caller);
        return controller;
    }

    private int openConfirmation(String caller, String activationId) {
        try (var owner = confirmationActivity(caller, activationId)) {
            owner.create().start().postCreate(null).resume().visible().windowFocusChanged(true);
            assertTrue(owner.get().isFinishing());
            return Shadows.shadowOf(owner.get()).getResultCode();
        }
    }

    private static void configureInteractiveUnlockedDevice(
        Application app,
        boolean interactive,
        boolean deviceLocked,
        boolean keyguardLocked,
        boolean userUnlocked
    ) {
        Shadows.shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(interactive);
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        Shadows.shadowOf(keyguard).setIsDeviceLocked(deviceLocked);
        Shadows.shadowOf(keyguard).setKeyguardLocked(keyguardLocked);
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(userUnlocked);
    }

    private static int createSealedCoreSession(
        Application app,
        String activationId,
        long targetCode,
        boolean automatic
    ) throws Exception {
        String signer = LauncherUpdateCoordinator.appSigner(app);
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        );
        params.setAppPackageName(app.getPackageName());
        int sessionId = installer.createSession(params);
        PackageInstaller.SessionInfo info = installer.getSessionInfo(sessionId);
        String referrer = "alpha-update://" + app.getPackageName() + "/" + targetCode + "/" + VALID_SHA
            + "/" + signer + "/" + TEST_BOOT_COUNT + "/intent/core" + (automatic ? "/automatic" : "");
        ReflectionHelpers.setField(info, "installerPackageName", app.getPackageName());
        ReflectionHelpers.setField(info, "referrerUri", Uri.parse(referrer));
        ReflectionHelpers.setField(info, "sealed", true);
        ReflectionHelpers.setField(info, "progress", 0.5f);
        ReflectionHelpers.setField(info, "active", false);

        RuntimeUpdatePause.Record record = new RuntimeUpdatePause.Record(
            activationId,
            sessionId,
            TEST_BOOT_COUNT,
            BuildConfig.VERSION_CODE,
            VALID_MANIFEST_SHA,
            targetCode,
            VALID_SHA,
            signer,
            true
        );
        LauncherUpdateCoordinator.UpdatePause.store().acquire(record);
        return sessionId;
    }

    private static Intent registerSystemConfirmIntent(Application app, int sessionId) {
        Intent confirm = new Intent(UpdateConfirmationReceipt.ACTION_CONFIRM_INSTALL)
            .setPackage(INSTALLER_PACKAGE)
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.activityInfo = new ActivityInfo();
        resolveInfo.activityInfo.packageName = INSTALLER_PACKAGE;
        resolveInfo.activityInfo.name = INSTALLER_PACKAGE + ".InstallConfirmActivity";
        resolveInfo.activityInfo.applicationInfo = new ApplicationInfo();
        resolveInfo.activityInfo.applicationInfo.packageName = INSTALLER_PACKAGE;
        resolveInfo.activityInfo.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM;
        Shadows.shadowOf(app.getPackageManager()).addResolveInfoForIntent(confirm, resolveInfo);
        return confirm;
    }

    private static void deliverStatusPendingUserAction(
        Context context,
        String activationId,
        int sessionId,
        Intent confirm
    ) {
        Intent callback = new Intent(context, AlphaUpdateStatusReceiver.class)
            .setAction("ai.alphacompute.alphaphone.UPDATE_PLATFORM_STATUS")
            .setData(Uri.parse("alpha-update-status:" + activationId + "/" + sessionId))
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, confirm);
        new AlphaUpdateStatusReceiver().onReceive(context, callback);
    }

    private static PackageInfo variantPackage(Application app, LauncherApkVariant flavor, long code) {
        PackageInfo info = new PackageInfo();
        info.packageName = app.getPackageName();
        info.setLongVersionCode(code);
        info.applicationInfo = new ApplicationInfo(app.getApplicationInfo());
        info.applicationInfo.targetSdkVersion = 35;
        info.requestedPermissions = new String[] {Manifest.permission.READ_CONTACTS};
        info.signingInfo = new SigningInfo();
        Signature key = new Signature(new byte[] {0x12, 0x34});
        info.signatures = new Signature[] {key};
        Shadows.shadowOf(info.signingInfo).setSignatures(info.signatures);

        ActivityInfo main = new ActivityInfo();
        main.packageName = info.packageName;
        main.applicationInfo = info.applicationInfo;
        main.name = MainActivity.class.getName();
        main.exported = flavor == LauncherApkVariant.LAUNCHER;
        info.activities = new ActivityInfo[] {main};

        ServiceInfo autofill = new ServiceInfo();
        autofill.packageName = info.packageName;
        autofill.applicationInfo = info.applicationInfo;
        autofill.name = "ai.eliza.plugins.passwords.ElizaPasswordAutofillService";
        autofill.exported = true;
        autofill.permission = Manifest.permission.BIND_AUTOFILL_SERVICE;
        info.services = new ServiceInfo[] {autofill};

        if (flavor == LauncherApkVariant.CORE) {
            ServiceInfo overlay = new ServiceInfo(autofill);
            overlay.name = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService";
            overlay.permission = "ai.alphacompute.permission.AGENT_IPC";
            info.services = new ServiceInfo[] {autofill, overlay};
        }
        return info;
    }
}

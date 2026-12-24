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
import ai.alphacompute.ipc.IAlphaWorkflowNoticeVisit;
import ai.eliza.plugins.notifications.NoticeDelivery;
import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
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
        int unsealedSessionId = installer.createSession(
            new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        );
        PackageInstaller.SessionInfo unsealedSession = installer.getSessionInfo(unsealedSessionId);
        String unsealedReferrer = "alpha-update://" + app.getPackageName() + "/" + nextCode + "/" + VALID_SHA
            + "/" + signer + "/" + TEST_BOOT_COUNT + "/intent";
        ReflectionHelpers.setField(unsealedSession, "installerPackageName", app.getPackageName());
        ReflectionHelpers.setField(unsealedSession, "referrerUri", Uri.parse(unsealedReferrer));
        assertNull(coordinator.findPendingSession(installer));
        assertNull(installer.getSessionInfo(unsealedSessionId));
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

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    @Test
    public void workflowNoticesRequireTheFocusedWorkflowsVisitEvenWithTheGenericBridge() throws Exception {
        configureInteractiveUnlockedDevice(app, true, false, false, true);
        assertTrue(AlphaWorkflowNotices.caller(AlphaIpcContract.WORKFLOWS_PACKAGE));
        assertTrue(AlphaWorkflowNotices.caller(AlphaIpcContract.NATIVE_WORKFLOWS_PACKAGE));
        for (String other : new String[] {null, "", "ai.alphacompute.notes", "ai.alphacompute.workflows.fake"}) {
            assertFalse(AlphaWorkflowNotices.caller(other));
        }
        var focus = new AtomicBoolean(true);
        var visit = new IAlphaWorkflowNoticeVisit.Stub() {
            @Override public boolean current() { return focus.get(); }
        };
        AlphaWorkflowNotices.requireVisit(app, visit);
        focus.set(false);
        assertThrows(SecurityException.class, () -> AlphaWorkflowNotices.requireVisit(app, visit));
        focus.set(true);
        configureInteractiveUnlockedDevice(app, true, true, true, true);
        assertThrows(SecurityException.class, () -> AlphaWorkflowNotices.requireVisit(app, visit));
        configureInteractiveUnlockedDevice(app, true, false, false, true);
        for (String method : new String[] {"workflowApprovalScope", "postWorkflowApproval", "pendingWorkflowTap",
                "consumeWorkflowTap", "noticeOwner", "workflowPresentationCapabilities"}) {
            var reply = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(app, AlphaSuitePolicy.defaults(),
                AlphaIpcContract.WORKFLOWS_PACKAGE, "ElizaNotifications", method, "{}"));
            assertEquals("UNIMPLEMENTED", reply.getString("error"));
            assertFalse(reply.has("result"));
        }
    }

    // spec/app/workflows/approvals.md, "When another owner signs in, the previous owner's approval and its notice are gone"
    @Test
    public void coldWorkflowRecoveryRetiresPreviousStepTextAndRetriesInterruptedCancellation() throws Exception {
        for (String returning : java.util.List.of("other:one", "team:one", "")) {
            var slots = new java.util.HashMap<String, String>();
            var shown = new java.util.HashSet<String>();
            var failCancel = new java.util.concurrent.atomic.AtomicBoolean();
            var failSave = new java.util.concurrent.atomic.AtomicBoolean();
            var failVisitSave = new java.util.concurrent.atomic.AtomicBoolean();
            var storage = new NoticeDelivery.Storage() {
                @Override public String read(String key) { return slots.get(key); }
                @Override public void write(String key, String value) throws Exception {
                    if (failSave.compareAndSet(true, false)) throw new java.io.IOException("cannot commit");
                    if ("deep-links:alpha-workflow-visit:v1".equals(key) && failVisitSave.compareAndSet(true, false)) {
                        throw new java.io.IOException("cannot commit visit");
                    }
                    slots.put(key, value);
                }
            };
            java.util.function.Supplier<AlphaWorkflowNotices> restart = () -> new AlphaWorkflowNotices(storage,
                (routes, ready) -> new NoticeDelivery.Poster() {
                    @Override public boolean allowed() { return true; }
                    @Override public boolean shown(String id) { return shown.contains(id); }
                    @Override public boolean matches(String id, String title, String body) { return shown.contains(id); }
                    @Override public void post(String id, String title, String body) { shown.add(id); }
                    @Override public void cancel(String id) {
                        if (failCancel.compareAndSet(true, false)) throw new IllegalStateException("shade unavailable");
                        shown.remove(id);
                    }
                }, (row, ids) -> { throw new AssertionError("No excerpt requested"); });
            var host = restart.get();
            var owner = new JSONObject().put("origin", "agent:local").put("ownerId", "team:one").put("agentId", "agent");
            var route = new JSONObject(owner.toString()).put("scope", VALID_SHA)
                .put("workflowId", "workflow").put("runId", "run").put("versionId", "version");
            String id = "step-" + VALID_SHA;
            var step = new JSONObject().put("route", route).put("operationId", id).put("bindingHash", VALID_MANIFEST_SHA)
                .put("title", "Private step").put("body", "Visible only for this sign-in");
            host.invoke(owner, "noticeOwner", new JSONObject().put("owner", owner), () -> {});
            host.invoke(owner, "postWorkflow", step, () -> {});
            assertTrue(shown.contains(id));
            failVisitSave.set(true);
            assertThrows(java.io.IOException.class, () -> restart.get().reconcile("team:one", VALID_SHA, null));
            assertTrue(shown.contains(id));
            restart.get().reconcile("team:one", VALID_SHA, null);
            restart.get().reconcile("team:one", VALID_SHA, VALID_MANIFEST_SHA);
            assertTrue(shown.contains(id));
            String next = returning.isEmpty() ? null : returning;
            String visit = next == null ? "-" : VALID_MANIFEST_SHA;
            failSave.set(true);
            assertThrows(java.io.IOException.class, () -> restart.get().reconcile(next, visit, null));
            assertTrue(shown.contains(id));
            failCancel.set(true);
            assertThrows(IllegalStateException.class, () -> restart.get().reconcile(next, visit, null));
            assertTrue(shown.contains(id));
            failVisitSave.set(true);
            assertThrows(java.io.IOException.class, () -> restart.get().reconcile(next, visit, null));
            assertTrue(shown.isEmpty());
            restart.get().reconcile(next, visit, null);
            assertTrue(shown.isEmpty());
        }
    }

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    @Test
    public void approvalTapRechecksItsExactOwnerAndReturnsWithANewTokenOnlyAfterQuietResume() throws Exception {
        var slots = new java.util.HashMap<String, String>();
        var storage = new NoticeDelivery.Storage() {
            @Override public String read(String key) { return slots.get(key); }
            @Override public void write(String key, String value) { slots.put(key, value); }
        };
        var tokens = new java.util.ArrayList<String>();
        var shown = new java.util.HashSet<String>();
        var host = new AlphaWorkflowNotices(storage, (routes, ready) -> new NoticeDelivery.Poster() {
            @Override public boolean allowed() { return true; }
            @Override public boolean shown(String id) { return shown.contains(id); }
            @Override public boolean matches(String id, String title, String body) { return shown.contains(id); }
            @Override public void cancel(String id) { shown.remove(id); }
            @Override public void post(String id, String title, String body) throws Exception {
                ready.run();
                shown.add(id);
                tokens.add(routes.token(id));
            }
            @Override public void postApproval(String id, String title, String body, long timeout) throws Exception {
                assertTrue(tokens.isEmpty());
                post(id, title, body);
            }
            @Override public void postApprovalQuiet(String id, String title, String body, long timeout) throws Exception {
                assertEquals(1, tokens.size());
                post(id, title, body);
            }
        }, (row, ids) -> { throw new AssertionError("An approval cannot request an excerpt"); });
        var owner = new JSONObject().put("origin", "agent:local").put("ownerId", "team:one").put("agentId", "agent");
        var other = new JSONObject(owner.toString()).put("ownerId", "team:two");
        var route = new JSONObject(owner.toString()).put("scope", VALID_SHA)
            .put("workflowId", "workflow").put("runId", "run").put("versionId", "version");
        String id = "approval-" + VALID_SHA;
        var approval = new JSONObject().put("route", route).put("id", id).put("bindingHash", VALID_MANIFEST_SHA)
            .put("expiresAt", System.currentTimeMillis() + 300_000L);
        var claim = new JSONObject().put("owner", owner);
        host.invoke(owner, "noticeOwner", claim, () -> {});
        assertThrows(SecurityException.class, () -> host.invoke(owner, "noticeOwner",
            new JSONObject().put("owner", other), () -> {}));
        for (int i = 0; i < 2; i++) {
            assertEquals("succeeded", host.invoke(owner, "postWorkflowApproval", approval, () -> {}).getString("status"));
        }
        assertEquals(1, tokens.size());
        var launcher = new Intent().setClassName(AlphaIpcContract.WORKFLOWS_PACKAGE, "Workflows");
        var launch = AlphaWorkflowPoster.launch(launcher, AlphaIpcContract.WORKFLOWS_PACKAGE, tokens.get(0), false);
        assertEquals(AlphaIpcContract.WORKFLOWS_PACKAGE, launch.getComponent().getPackageName());
        assertNull(launch.getExtras());
        assertEquals(AlphaIpcContract.WORKFLOW_NOTICE_PREFIX + tokens.get(0), launch.getDataString());
        assertThrows(SecurityException.class, () -> AlphaWorkflowPoster.launch(
            new Intent().setClassName("ai.alphacompute.notes", "Notes"), AlphaIpcContract.WORKFLOWS_PACKAGE, tokens.get(0), false));
        var tap = new JSONObject().put("action", launch.getAction()).put("data", launch.getDataString());
        var pending = host.invoke(owner, "pendingWorkflowTap", tap, () -> {});
        assertEquals(id, pending.getString("operationId"));
        assertEquals("run", pending.getString("runId"));
        assertEquals(VALID_MANIFEST_SHA, pending.getString("bindingHash"));
        assertTrue(pending.getBoolean("retained"));
        host.reconcile("team:one", VALID_SHA, null);
        host.reconcile("team:one", VALID_SHA, VALID_MANIFEST_SHA);
        assertEquals(tokens.get(0), host.invoke(owner, "pendingWorkflowTap", new JSONObject(), () -> {}).getString("token"));
        assertTrue(shown.contains(id));
        host.reconcile("team:one", VALID_SHA, VALID_SHA);
        assertTrue(shown.isEmpty());
        host.reconcile("team:two", VALID_MANIFEST_SHA, null);
        assertTrue(shown.isEmpty());
        host.invoke(other, "noticeOwner", new JSONObject().put("owner", other), () -> {});
        assertTrue(shown.isEmpty());
        assertEquals(0, host.invoke(other, "pendingWorkflowTap", tap, () -> {}).length());
        var suspended = host.invoke(owner, "noticeOwner", claim, () -> {}).getJSONArray("suspended");
        assertEquals(1, suspended.length());
        assertEquals("succeeded", host.invoke(owner, "resumeWorkflowApproval", suspended.getJSONObject(0), () -> {}).getString("status"));
        assertEquals(2, tokens.size());
        assertFalse(tokens.get(0).equals(tokens.get(1)));
        assertEquals(0, host.invoke(owner, "pendingWorkflowTap", tap, () -> {}).length());
        tap.put("data", AlphaIpcContract.WORKFLOW_NOTICE_PREFIX + tokens.get(1));
        host.invoke(owner, "pendingWorkflowTap", tap, () -> {});
        assertThrows(SecurityException.class, () -> host.invoke(owner, "consumeWorkflowTap", pending, () -> {}));
        var seen = new JSONObject().put("token", tokens.get(1));
        assertThrows(SecurityException.class, () -> host.invoke(owner, "consumeWorkflowTap", seen, () -> { throw new SecurityException(); }));
        assertTrue(shown.contains(id));
        var nativeTap = host.nativeApproval(owner, "pendingNativeApproval", tap, ignored -> approval, () -> {});
        assertEquals(4, nativeTap.length());
        assertEquals(tokens.get(1), nativeTap.getString("token"));
        assertFalse(nativeTap.has("ownerId"));
        assertFalse(nativeTap.has("bindingHash"));
        var changed = new JSONObject(approval.toString()).put("bindingHash", VALID_SHA);
        assertFalse(host.nativeApproval(owner, "matchNativeApproval", seen, ignored -> changed, () -> {}).getBoolean("matches"));
        assertThrows(SecurityException.class, () ->
            host.nativeApproval(owner, "consumeNativeApproval", seen, ignored -> changed, () -> {}));
        assertThrows(SecurityException.class, () ->
            host.nativeApproval(owner, "postWorkflow", approval, ignored -> approval, () -> {}));
        assertTrue(host.nativeApproval(owner, "matchNativeApproval", seen, ignored -> approval, () -> {}).getBoolean("matches"));
        assertTrue(shown.contains(id));
        host.nativeApproval(owner, "consumeNativeApproval", seen.put("expiresAt", approval.getLong("expiresAt")), ignored -> approval, () -> {});
        assertTrue(shown.isEmpty());
        assertEquals(0, host.invoke(owner, "pendingWorkflowTap", tap, () -> {}).length());
        host.invoke(owner, "withdrawWorkflowApproval", new JSONObject().put("id", id), () -> {});
        assertEquals("withdrawn", host.invoke(owner, "postWorkflowApproval", approval, () -> {}).getString("status"));
        assertEquals(2, tokens.size());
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

    // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
    @Test public void carrierIdentifiersCannotUseTheGenericBridgeButPhoneCanOpenVoicemail() throws Exception {
        configureInteractiveUnlockedDevice(app, true, false, false, true);
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        for (String caller : new String[] {null, "", AlphaIpcContract.CORE_PACKAGE, "ai.alphacompute.settings",
            "ai.alphacompute.os.settings", "ai.alphacompute.phone", "ai.alphacompute.native.notes"}) {
            for (String method : new String[] {"read", "readEid"}) {
                JSONObject reply = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
                    app, policy, caller, "AlphaCarrierSetup", method, "{\"current\":true}"
                ));
                assertEquals("UNAUTHORIZED", reply.getString("error"));
                assertFalse(reply.has("result"));
            }
        }
        JSONObject opened = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(
            app, policy, "ai.alphacompute.phone", "AlphaCarrierSetup", "openSettings", "{\"page\":\"voicemail\"}"
        ));
        assertEquals("opened", opened.getJSONObject("result").getString("status"));
        assertEquals("voicemail", opened.getJSONObject("result").getString("page"));
        assertEquals(android.telephony.TelephonyManager.ACTION_CONFIGURE_VOICEMAIL,
            Shadows.shadowOf(app).getNextStartedActivity().getAction());
    }

    // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
    @Test public void onlyTheSameLiveSettingsVisitCanReceiveCarrierFieldsOrEid() throws Exception {
        String settings = "ai.alphacompute.settings";
        AtomicBoolean retireDuringRead = new AtomicBoolean();
        AtomicBoolean current = new AtomicBoolean();
        Context noRadios = new ContextWrapper(app) {
            @Override public Object getSystemService(String name) {
                if (TELEPHONY_SERVICE.equals(name) || TELEPHONY_SUBSCRIPTION_SERVICE.equals(name) || EUICC_SERVICE.equals(name)) {
                    if (retireDuringRead.get()) current.set(false);
                    return null;
                }
                return super.getSystemService(name);
            }
        };
        for (boolean eidOnly : new boolean[] {false, true}) {
            for (String caller : new String[] {null, "", AlphaIpcContract.CORE_PACKAGE, "ai.alphacompute.phone",
                "ai.alphacompute.native.notes"}) {
                assertThrows(SecurityException.class, () -> AlphaCorePluginDispatch.readCarrierSetup(
                    noRadios, caller, eidOnly, () -> { throw new AssertionError("Unexpected visit callback"); }));
            }
            current.set(false);
            assertThrows(SecurityException.class, () -> AlphaCorePluginDispatch.readCarrierSetup(noRadios, settings, eidOnly, current::get));
            current.set(true);
            retireDuringRead.set(true);
            assertThrows(SecurityException.class, () -> AlphaCorePluginDispatch.readCarrierSetup(noRadios, settings, eidOnly, current::get));
            assertFalse(current.get());
            retireDuringRead.set(false);
            current.set(true);
            JSONObject answer = AlphaCorePluginDispatch.readCarrierSetup(noRadios, settings, eidOnly, current::get);
            assertEquals(eidOnly ? "unsupported" : "ready", answer.getString("status"));
            String nativeSettings = "ai.alphacompute.os.settings";
            JSONObject nativeAnswer = AlphaCorePluginDispatch.readCarrierSetup(noRadios, nativeSettings, eidOnly, current::get);
            assertEquals(answer.getString("status"), nativeAnswer.getString("status"));
            retireDuringRead.set(true);
            assertThrows(SecurityException.class, () -> AlphaCorePluginDispatch.readCarrierSetup(noRadios, nativeSettings, eidOnly, current::get));
            if (eidOnly) assertFalse(answer.has("value"));
            else assertEquals(0, answer.getJSONArray("slots").length());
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

    // spec/app/settings/android.md, "A channel's own page can open"
    @Test
    public void suiteSettingsOpensAListedChannelsOwnPageAndRefusesAnUnknownChannel() throws Exception {
        app.getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("reminders", "Reminders", NotificationManager.IMPORTANCE_DEFAULT));
        JSONObject unknown = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(app, AlphaSuitePolicy.defaults(),
            "ai.alphacompute.settings", "ElizaNotifications", "openChannelSettings", "{\"id\":\"gone\"}"));
        assertFalse(unknown.getBoolean("ok"));
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
        JSONObject opened = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(app, AlphaSuitePolicy.defaults(),
            "ai.alphacompute.settings", "ElizaNotifications", "openChannelSettings", "{\"id\":\"reminders\"}"));
        assertTrue(opened.getBoolean("ok"));
        Intent page = Shadows.shadowOf(app).getNextStartedActivity();
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, page.getAction());
        assertEquals(app.getPackageName(), page.getStringExtra(Settings.EXTRA_APP_PACKAGE));
        assertEquals("reminders", page.getStringExtra(Settings.EXTRA_CHANNEL_ID));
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

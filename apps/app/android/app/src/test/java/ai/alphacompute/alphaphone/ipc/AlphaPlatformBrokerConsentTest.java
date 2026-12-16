// spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer"; spec/agent/index.md, "The agent changes the owner's mail, calendar and Drive through Google only where the launch consents, and the pack's host file consents to none"
package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaLocalAgentRunner;
import ai.alphacompute.alphaphone.AlphaAgentServiceLocalHandoffTest.TestSlots;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.UnavailableVoiceBundle;
import ai.alphacompute.alphaphone.overlay.AlphaOverlayChatClient;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaCloudCallback;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaPlatformBroker;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.alphacompute.localllm.AlphaLocalLlmCatalog;
import ai.alphacompute.localllm.AlphaLocalModelManager;
import ai.eliza.plugins.signin.CloudRequestPolicy;
import ai.eliza.plugins.signin.CloudRequests;
import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.DeviceCredentialStore;
import ai.eliza.plugins.signin.DeviceCustody;
import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSettings;
import org.robolectric.util.ReflectionHelpers;

/**
 * Verifies {@link AlphaPlatformBrokerService#keepGoogleConsent(boolean, boolean)} delegates to
 * {@link AlphaAgentService#keep} so consent persistence and zero-cloud local runner restarts stay aligned.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaPlatformBrokerConsentTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaAgentService.stopAgent(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        AlphaAgentService.stopAgent(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    @Config(shadows = {UnavailableVoiceBundle.class, TestSlots.class}, instrumentedPackages = {"ai.eliza.voice", "ai.eliza.plugins.securestore.nativeonly"})
    public void brokerKeepGoogleConsentPersistsThroughAlphaAgentServiceInLocalMode() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        AlphaAgentService.startAgent(app);
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.isActive());

        AlphaPlatformBrokerService broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        assertTrue(broker.keepGoogleConsent(true, false));

        SharedPreferences prefs = app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE);
        assertTrue(prefs.getBoolean("google-gmail-changes", false));
        assertFalse(prefs.getBoolean("google-calendar-edits", true));
        assertTrue("Broker consent update in local mode must keep local runner active", runner.isActive());
    }

    private void installSignedCore(int... uids) {
        var packages = Shadows.shadowOf(app.getPackageManager());
        var core = new PackageInfo();
        core.packageName = AlphaIpcContract.CORE_PACKAGE;
        core.applicationInfo = new ApplicationInfo();
        core.applicationInfo.packageName = core.packageName;
        core.signatures = new Signature[] {new Signature(new byte[] {1, 2, 3})};
        core.signingInfo = new SigningInfo();
        Shadows.shadowOf(core.signingInfo).setSignatures(core.signatures);
        packages.installPackage(core);
        for (int uid : uids) packages.setPackagesForUid(uid, core.packageName);
    }

    // spec/agent/index.md, "In local mode the phone fetches the chosen on-device model over an unmetered network"
    @Test
    @Config(shadows = TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void automaticAndOwnerDownloadsReachEachLiveObserverOnce() throws Exception {
        int local = 12001;
        installSignedCore(local);
        var opened = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var models = new AlphaLocalModelManager(Files.createTempDirectory(app.getCacheDir().toPath(), "models").toFile(),
            () -> false, new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8192; }
                @Override public long freeDiskMb() { return 16384; }
            }, (url, from) -> {
                opened.countDown();
                try {
                    cancelled.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    throw new IOException(stopped);
                }
                throw new IOException("Transfer did not stop");
            });
        models.setMode("local", AlphaLocalLlmCatalog.DEFAULT_MODEL_ID);
        var staged = AlphaLocalLlmCatalog.byId(AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID);
        Files.createDirectories(models.modelFile(staged).toPath().getParent());
        try (var file = new RandomAccessFile(models.modelFile(staged), "rw")) {
            file.setLength(staged.sizeBytes());
        }
        var original = AlphaLocalModelManager.shared(app);
        AlphaLocalInferenceHost.shared(app);
        var service = Robolectric.buildService(AlphaPlatformBrokerService.class);
        var nativeEvents = new ArrayList<String>();
        var overlayEvents = new CopyOnWriteArrayList<String>();
        ReflectionHelpers.setStaticField(AlphaLocalModelManager.class, "sharedInstance", models);
        try {
            var host = service.create().get();
            var broker = IAlphaPlatformBroker.Stub.asInterface(host.onBind(new Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER)));
            ShadowBinder.setCallingUid(local);
            String args = new JSONObject().put("modelId", staged.id()).toString();
            broker.registerSignInObserver(new IAlphaEventCallback.Stub() {
                @Override public void onEvent(String name, long index, String json) {
                    if (!"downloadProgress".equals(name)) return;
                    try {
                        var event = new JSONObject(json);
                        String phase = event.getString("phase");
                        nativeEvents.add(phase);
                        if ("cancelled".equals(phase)) {
                            var result = AlphaCorePluginDispatch.invokeSyncJson(app, AlphaSuitePolicy.defaults(), "AlphaLocalLlm", "download", args);
                            assertTrue(new JSONObject(result).getBoolean("ok"));
                        }
                    } catch (org.json.JSONException invalid) {
                        throw new AssertionError(invalid);
                    }
                }
                @Override public void onEnd(String subId, String kind, String failCode) {}
            });
            try (var subscription = AlphaCorePluginDispatch.subscribeLocalLlmProgress(app, event -> {
                String phase = event.optString("phase");
                overlayEvents.add(phase);
                if ("cancelled".equals(phase)) cancelled.countDown();
            })) {
                models.fetchSelectedWhenLocal();
                assertTrue(opened.await(5, TimeUnit.SECONDS));
                assertTrue(new JSONObject(broker.corePluginCall("AlphaLocalLlm", "cancelDownload", "{}"))
                    .getJSONObject("result").getBoolean("ok"));
                assertTrue(cancelled.await(5, TimeUnit.SECONDS));
                Shadows.shadowOf(app.getMainLooper()).idle();
                assertEquals(List.of("downloading", "cancelled", "installed"), nativeEvents);
                assertEquals(nativeEvents, overlayEvents);
            }
            models.startDownload(staged.id(), false, null);
        } finally {
            ShadowBinder.reset();
            ReflectionHelpers.setStaticField(AlphaLocalModelManager.class, "sharedInstance", original);
            service.destroy();
        }
        Shadows.shadowOf(app.getMainLooper()).idle();
        assertEquals(3, nativeEvents.size());
        assertEquals(3, overlayEvents.size());
    }

    @Test
    @Config(shadows = TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void googleConsentCallsRequireALiveBrokerAndItsOwnAndroidUser() throws Exception {
        int local = 12001;
        int otherUser = 112001;
        installSignedCore(local, otherUser);
        var host = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        var broker = IAlphaPlatformBroker.Stub.asInterface(host.onBind(new Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER)));
        var custody = (DeviceCredentialStore) DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
        try {
            ShadowBinder.setCallingUid(local);
            assertTrue(broker.setAgentGoogleConsent(true, false));
            ShadowBinder.setCallingUid(otherUser);
            assertFalse(broker.setAgentGoogleConsent(false, true));
            assertTrue(AlphaAgentService.kept(app).gmailChanges());
            ShadowBinder.setCallingUid(local);
            var credential = activate(new CloudRequests.Custody(custody, null, null), "owner");
            assertTrue(broker.setAgentGoogleConsentForAccount(credential, true, false, true));
            var before = AlphaAgentService.kept(app);
            ShadowBinder.setCallingUid(otherUser);
            assertGoogleConsentRefused(broker, credential);
            ShadowBinder.setCallingUid(local);
            host.onDestroy();
            assertGoogleConsentRefused(broker, credential);
            assertEquals(before, AlphaAgentService.kept(app));
        } finally {
            ShadowBinder.reset();
            custody.signOut();
        }
    }

    private static void assertGoogleConsentRefused(IAlphaPlatformBroker broker, String credential) throws Exception {
        assertFalse(broker.setAgentGoogleConsentForAccount(credential, false, true, false));
        var args = new JSONObject().put("gmailChanges", false).put("calendarEdits", false)
            .put("driveChanges", false).put("expectedCredentialId", credential);
        var response = new JSONObject(broker.corePluginCall("AlphaDevice", "setAgentGoogleConsent", args.toString()));
        assertFalse(response.getBoolean("ok"));
        assertEquals("UNAUTHORIZED", response.getString("error"));
    }

    @Test
    public void brokerLocalLlmEvictAllowsCoreAndSettingsAndRefusesUnprivilegedApps() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, AlphaIpcContract.CORE_PACKAGE));
        assertTrue(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, "ai.alphacompute.settings"));
        assertTrue(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, "ai.alphacompute.os.settings"));
        assertFalse(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, "ai.alphacompute.notes"));
        assertFalse(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, "com.evil.app"));
        assertFalse(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, null));

        for (String method : new String[] {"avfStatus", "launchLinuxTerminal"}) {
            JSONObject refused = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", method, "{}"));
            assertFalse(refused.getBoolean("ok"));
            assertEquals("UNSUPPORTED_METHOD", refused.getString("error"));
        }
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void corePluginDispatchServesLocalLlmStatusModeAndUnloadForOsSettingsPolicy() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(policy.isKnownPackage("ai.alphacompute.os.settings"));

        JSONObject statusEnv = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "status", "{}")
        );
        assertTrue(statusEnv.getBoolean("ok"));
        JSONObject status = statusEnv.getJSONObject("result");
        assertTrue(status.getJSONArray("models").length() > 0);
        assertTrue(status.has("mode"));
        assertTrue(status.has("deviceRamMb"));
        assertTrue(status.has("freeDiskMb"));

        JSONObject setLocal = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "setMode", "{\"mode\":\"local\"}")
        );
        assertTrue(setLocal.getBoolean("ok"));
        assertEquals("local", setLocal.getJSONObject("result").getString("mode"));

        JSONObject unload = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "unload", "{}")
        );
        assertTrue(unload.getBoolean("ok"));
        assertEquals("idle", unload.getJSONObject("result").getString("activeStatus"));

        JSONObject invalidMode = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "setMode", "{\"mode\":\"auto\"}")
        );
        assertFalse(invalidMode.getBoolean("ok"));
        assertEquals("INVALID_MODE", invalidMode.getString("error"));

        JSONObject restoreCloud = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "setMode", "{\"mode\":\"cloud\"}")
        );
        assertTrue(restoreCloud.getBoolean("ok"));
    }

    private static CloudRequests.Custody emptyCloud() {
        DeviceCredentialStore.Slots slots = new DeviceCredentialStore.Slots() {
            private final Map<String, String> values = new HashMap<>();
            @Override public String read(String slot) { return values.get(slot); }
            @Override public void write(String slot, String value) { values.put(slot, value); }
            @Override public void remove(String slot) { values.remove(slot); }
        };
        return new CloudRequests.Custody(new DeviceCredentialStore(slots,
            DeviceCredentialStore.authorityDigest("https://cloud.alphaphone.dev"), System::currentTimeMillis), null, null);
    }

    private static String activate(CloudRequests.Custody cloud, String user) {
        var store = cloud.credentials();
        int attempt = store.beginSignIn();
        String id = "cred-" + attempt;
        long expires = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30);
        var token = new DeviceCredentialStore.Token(id, "synthetic-" + id, new CredentialPolicy.Account(user, "org"), expires);
        assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(attempt, token));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED, store.acknowledged(attempt, id, expires));
        return id;
    }

    private static final class CloudReply extends IAlphaCloudCallback.Stub {
        int calls;
        String failure;
        byte[] body;
        @Override public void onError(String id, String code, String message) {
            calls++;
            failure = code;
        }
        @Override public void onResponse(String id, int status, String headers, byte[] bytes, ParcelFileDescriptor fd) {
            calls++;
            body = bytes;
        }
        void assertRejected() {
            assertEquals(1, calls);
            assertEquals("sign-in-required", failure);
            assertNull(body);
        }
    }

    private static CloudRequests.Answered reply(String text) {
        return new CloudRequests.Answered(200, null, "text/plain", null, null, text.getBytes(StandardCharsets.UTF_8), null);
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    @Test
    public void onlySignedNativeMapsLookupsAndDriveUseTheResidentReference() {
        String session = "resident:17:" + "a".repeat(64);
        assertTrue(AlphaPlatformBrokerService.residentBound("ai.alphacompute.native.maps", session));
        assertFalse(AlphaPlatformBrokerService.residentBound("ai.alphacompute.native.maps", null));
        assertFalse(AlphaPlatformBrokerService.residentBound("ai.alphacompute.maps", session));
        assertTrue(AlphaPlatformBrokerService.residentBound(DriveCloudRequest.CALLER, null));
    }

    @Test
    public void drivePinsResidentAndCredentialWhileUsingTheRightGoogleAuthorization() {
        var cloud = emptyCloud();
        String owner = ai.eliza.os.agent.AgentDirectories.accountDigest("first", "org");
        var serving = new AlphaAgentService.Session(17, owner);
        String reference = "resident:17:" + owner;
        assertThrows(SecurityException.class, () -> AlphaPlatformBrokerService.residentCredential(serving, reference, cloud.credentials().state().custody()));
        String id = activate(cloud, "first");
        var active = cloud.credentials().state().custody();
        assertEquals(id, AlphaPlatformBrokerService.residentCredential(serving, reference, active));
        assertThrows(SecurityException.class, () -> AlphaPlatformBrokerService.residentCredential(null, reference, active));
        assertThrows(SecurityException.class, () -> AlphaPlatformBrokerService.residentCredential(serving, null, active));
        assertThrows(SecurityException.class, () -> AlphaPlatformBrokerService.residentCredential(new AlphaAgentService.Session(18, owner), reference, active));
        assertThrows(SecurityException.class, () -> AlphaPlatformBrokerService.residentCredential(new AlphaAgentService.Session(17, "other"), "resident:17:other", active));
        assertEquals(new AlphaPlatformBrokerService.CloudBinding(null, false), DriveCloudRequest.binding("GET", CloudRequestPolicy.Auth.MAIL, id));
        assertEquals(new AlphaPlatformBrokerService.CloudBinding(null, false), DriveCloudRequest.binding("PATCH", CloudRequestPolicy.Auth.SESSION, id));
        assertThrows(SecurityException.class, () -> DriveCloudRequest.binding("PATCH", CloudRequestPolicy.Auth.SESSION, null));
        assertThrows(SecurityException.class, () -> DriveCloudRequest.binding("PATCH", CloudRequestPolicy.Auth.MAIL, id));
        assertThrows(SecurityException.class, () -> DriveCloudRequest.binding("GET", CloudRequestPolicy.Auth.PUBLIC, id));
    }

    @Test
    public void nativeDriveEditsNeedASessionAndNeverReachTheWebPolicy() throws Exception {
        String drive = "/api/v1/eliza/google/drive";
        String files = drive + "/files";
        JSONArray shared = new JSONArray().put(new JSONObject()
            .put("prefixes", new JSONArray().put(drive)).put("id", "[A-Za-z0-9_-]{1,256}")
            .put("routes", new JSONArray().put(new JSONObject().put("method", "GET").put("path", files))));
        String original = shared.toString();
        JSONObject create = new JSONObject().put("method", "POST").put("path", files);
        JSONObject patch = new JSONObject().put("method", "PATCH").put("path", files + "/{fileId}");
        JSONObject edits = new JSONObject().put("changes", new JSONArray().put(create).put(patch));
        var web = new CloudRequestPolicy(original);
        var broker = new CloudRequestPolicy(DriveCloudRequest.brokerRoutes(shared, edits));
        assertTrue(web.loaded() && broker.loaded());
        assertEquals(original, shared.toString());
        var origin = CloudRequestPolicy.originOf("https://cloud.example.test");
        var owner = new CloudRequestPolicy.Holding(1, true, true, true, true);
        var readOnly = new CloudRequestPolicy.Holding(1, false, false, true, true);
        var headers = java.util.Map.of("content-type", "application/json");
        byte[] body = "{\"name\":\"sample\"}".getBytes(StandardCharsets.UTF_8);
        for (String method : new String[]{"POST", "PATCH"}) {
            String path = method.equals("POST") ? files : files + "/-file";
            assertTrue(web.plan(owner, origin, method, path, headers, body).plan() instanceof CloudRequestPolicy.Refuse);
            assertTrue(broker.plan(readOnly, origin, method, path, headers, body).plan() instanceof CloudRequestPolicy.Refuse);
            var request = broker.plan(owner, origin, method, path, headers, body);
            assertEquals(CloudRequestPolicy.Auth.SESSION, request.route().auth());
            assertTrue(request.plan() instanceof CloudRequestPolicy.Send);
        }
        assertTrue(broker.plan(owner, origin, "DELETE", files + "/one", java.util.Map.of(), null).plan()
            instanceof CloudRequestPolicy.Refuse);
        assertEquals(original, DriveCloudRequest.brokerRoutes(shared, null));
        patch.put("method", "DELETE");
        assertEquals(original, DriveCloudRequest.brokerRoutes(shared, edits));
        patch.put("method", "PATCH").put("query", new JSONArray());
        assertEquals(original, DriveCloudRequest.brokerRoutes(shared, edits));
    }

    @Test
    public void driveRestrictsQueriesAndWritesToTheReviewedShapes() throws Exception {
        String google = "/api/v1/eliza/google/";
        String files = google + "drive/files";
        String json = "{\"content-type\":\"application/json\"}";
        JSONObject scope = new JSONObject().put("side", "owner");
        assertNull(DriveCloudRequest.checkedBody("GET", google + "accounts", scope.toString(), "{}", null));
        scope.put("grantId", "grant");
        assertNull(DriveCloudRequest.checkedBody("GET", google + "status", scope.toString(), "{}", null));
        assertThrows(SecurityException.class, () -> DriveCloudRequest.checkedBody("GET", files, scope.toString(), "{}", null));
        scope.put("expectedAccountId", "subject");
        assertNull(DriveCloudRequest.checkedBody("GET", files + "/root", scope.toString(), "{}", null));
        scope.put("pageSize", "50");
        assertNull(DriveCloudRequest.checkedBody("GET", files, scope.toString(), "{}", null));
        scope.remove("pageSize");
        scope.put("previewKind", "pdf");
        assertNull(DriveCloudRequest.checkedBody("GET", files + "/file_1/content", scope.toString(), "{}", null));
        scope.remove("previewKind");
        for (String path : new String[] {files + "/id/download", files + "/id/permissions", files + "/id%2Fpart", google + "disconnect"}) {
            assertThrows(SecurityException.class, () -> DriveCloudRequest.checkedBody("GET", path, scope.toString(), "{}", null));
        }
        scope.put("trashed", true);
        byte[] trash = scope.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(new JSONObject(new String(DriveCloudRequest.checkedBody("PATCH", files + "/file", "{}", json, trash),
            StandardCharsets.UTF_8)).getBoolean("trashed"));
        assertThrows(SecurityException.class, () -> DriveCloudRequest.checkedBody("DELETE", files + "/file", "{}", json, trash));
        assertThrows(SecurityException.class, () -> DriveCloudRequest.checkedBody("PATCH", files + "/file", "{}", "{}", trash));
        assertThrows(SecurityException.class, () -> DriveCloudRequest.checkedBody("PATCH", files + "/file", "{\"permanent\":true}", json, trash));
        scope.put("name", "folder");
        assertThrows(SecurityException.class, () -> DriveCloudRequest.checkedBody("PATCH", files + "/file", "{}", json, scope.toString().getBytes(StandardCharsets.UTF_8)));
        scope.remove("trashed");
        scope.put("mimeType", "application/vnd.google-apps.folder").put("parents", new org.json.JSONArray().put("root"));
        assertTrue(DriveCloudRequest.checkedBody("POST", files, "{}", json, scope.toString().getBytes(StandardCharsets.UTF_8)).length > 0);
        scope.put("side", "agent");
        assertThrows(SecurityException.class, () -> DriveCloudRequest.checkedBody("POST", files, "{}", json, scope.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void cloudAdmissionPinsKeyAndFreshSessionWithoutApplyingADeviceKeyToMailOrOrdinarySessions() {
        var cloud = emptyCloud();
        String id = activate(cloud, "first");
        var permit = new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, null, null);
        assertEquals(new AlphaPlatformBrokerService.CloudBinding(id, false), permit.binding(CloudRequestPolicy.Auth.KEY_OR_SESSION));
        assertEquals(new AlphaPlatformBrokerService.CloudBinding(id, true), permit.binding(CloudRequestPolicy.Auth.FRESH_SESSION));
        for (var auth : new CloudRequestPolicy.Auth[] {CloudRequestPolicy.Auth.MAIL, CloudRequestPolicy.Auth.SESSION, CloudRequestPolicy.Auth.PUBLIC}) {
            assertEquals(new AlphaPlatformBrokerService.CloudBinding(null, false), permit.binding(auth));
        }
        assertThrows(SecurityException.class, () -> new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, "stale", null));
        assertThrows(SecurityException.class, () -> new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, null, "stale"));
        assertThrows(SecurityException.class, () -> new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, "other", id));
        assertThrows(SecurityException.class, () -> new AlphaPlatformBrokerService.CloudScope(cloud, () -> false, id, null));
    }

    // spec/app/account/google.md, "The accounts are read again on the owner's request, one read at a time, and only the newest read is taken"
    @Test
    public void settingsGoogleReadsCheckTheReviewedCredentialWithoutSendingItsKey() {
        var broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        String settings = AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE;
        var mail = CloudRequestPolicy.Auth.MAIL;
        for (String path : new String[] {"/api/v1/eliza/google/accounts", "/api/v1/eliza/google/status"}) {
            var cloud = emptyCloud();
            String id = activate(cloud, "first");
            var unbound = new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, null, null);
            var session = new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, null, id);
            var reviewed = new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, id, null);
            assertThrows(SecurityException.class, () -> unbound.requestBinding(settings, "GET", path, mail));
            assertThrows(SecurityException.class, () -> unbound.requestBinding(settings, "GET", path + "?side=owner", mail));
            assertThrows(SecurityException.class, () -> session.requestBinding(settings, "GET", path, mail));
            assertThrows(SecurityException.class, () -> reviewed.requestBinding(settings, "GET", path, CloudRequestPolicy.Auth.KEY_OR_SESSION));
            assertEquals(new AlphaPlatformBrokerService.CloudBinding(null, false), reviewed.requestBinding(settings, "GET", path, mail));
            assertEquals(new AlphaPlatformBrokerService.CloudBinding(id, false),
                reviewed.requestBinding(settings, "POST", "/api/v1/eliza/google/disconnect", CloudRequestPolicy.Auth.KEY_OR_SESSION));
            var delayed = new CloudReply();
            broker.executeCloud("list", "GET", path, null, null, reviewed, delayed, body -> {
                cloud.credentials().signOut();
                activate(cloud, "first");
                return reply("old account links");
            });
            delayed.assertRejected();
            assertThrows(SecurityException.class, () -> new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, id, null));
            var queued = new CloudReply();
            broker.executeCloud("stale", "GET", path, null, null, reviewed, queued, body -> {
                throw new AssertionError("Queued read crossed a new sign-in");
            });
            queued.assertRejected();
        }
    }

    @Test
    public void signedOutPublicCallWorksButCannotAcquireANewOwnerWhileQueued() {
        var broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        var cloud = emptyCloud();
        var permit = new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, null, null);
        assertNull(permit.binding(CloudRequestPolicy.Auth.PUBLIC).credentialId());
        assertThrows(SecurityException.class, () -> permit.binding(CloudRequestPolicy.Auth.KEY_OR_SESSION));
        var ok = new CloudReply();
        broker.executeCloud("plans", "GET", "/api/v1/subscriptions/plans", null, null, permit, ok, body -> reply("public"));
        assertEquals(1, ok.calls);
        assertArrayEquals("public".getBytes(StandardCharsets.UTF_8), ok.body);

        activate(cloud, "new");
        var changed = new CloudReply();
        broker.executeCloud("plans", "GET", "/api/v1/subscriptions/plans", null, null, permit, changed, body -> {
            throw new AssertionError("Queued request dispatched under a new account");
        });
        changed.assertRejected();
    }

    @Test
    public void queuedCloudMutationIsRejectedAfterAccountSwitchOrReturnToSameUser() {
        var broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        var cloud = emptyCloud();
        activate(cloud, "first");
        var permit = new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, null, null);
        for (String user : new String[] {"second", "first"}) {
            cloud.credentials().signOut();
            activate(cloud, user);
            var changed = new CloudReply();
            broker.executeCloud("calendar", "POST", "/api/v1/eliza/google/calendar/events",
                new byte[] {1}, null, permit, changed, body -> {
                    throw new AssertionError("An earlier owner's mutation was dispatched");
                });
            changed.assertRejected();
        }
    }

    @Test
    public void cloudCallerLossDuringUnpackOrBeforeResponsePreventsDispatchOrDelivery() {
        var broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        var cloud = emptyCloud();
        activate(cloud, "first");
        int[] checks = {0};
        var expiring = new AlphaPlatformBrokerService.CloudScope(cloud, () -> ++checks[0] <= 2, null, null);
        var changed = new CloudReply();
        broker.executeCloud("maps", "POST", "/api/v1/maps/routes", new byte[] {1}, null, expiring, changed, body -> {
            throw new AssertionError("Caller retired while the body was unpacked");
        });
        changed.assertRejected();

        boolean[] live = {true};
        var active = new AlphaPlatformBrokerService.CloudScope(cloud, () -> live[0], null, null);
        var retired = new CloudReply();
        broker.executeCloud("maps", "POST", "/api/v1/maps/routes", new byte[] {2}, null, active, retired, body -> {
            assertArrayEquals(new byte[] {2}, body);
            live[0] = false;
            return reply("private");
        });
        retired.assertRejected();
    }

    @Test
    public void lateCloudAnswerCannotReturnAcrossSignOutOrReplacement() {
        var broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        var cloud = emptyCloud();
        var permit = new AlphaPlatformBrokerService.CloudScope(cloud, () -> true, null, activate(cloud, "first"));
        var result = new CloudReply();
        broker.executeCloud("portal", "POST", "/api/v1/subscriptions/portal", null, null, permit, result, body -> {
            cloud.credentials().signOut();
            activate(cloud, "second");
            return reply("private");
        });
        result.assertRejected();
    }

    @Test
    public void brokerTargetBuilderAndEnvelopeValidationRejectTraversalAndInvalidInputs() {
        assertEquals("/api/v1/user", AlphaPlatformBrokerService.buildTarget("/api/v1/user", "{}"));
        assertEquals("/api/v1/maps/routes?q=a+b", AlphaPlatformBrokerService.buildTarget("/api/v1/maps/routes", "{\"q\":\"a b\"}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/maps/../user", "{}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/maps/%252e%252e/user", "{}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/user#frag", "{}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/user", "{\"k\":null}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/user", "{\"k\":{\"nested\":1}}"));

        assertTrue(AlphaAgentBrokerService.isValidRequestEnvelope("call-1", "GET"));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope("", "GET"));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope("   ", "GET"));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope(null, "GET"));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope("call-1", ""));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope("call-1", null));
    }

    @Test
    public void diagnosticsFactsJsonReportsCoreOverlayAndMicPermissionStates() throws Exception {
        ShadowSettings.setCanDrawOverlays(false);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        AlphaPlatformBrokerService broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();

        JSONObject denied = new JSONObject(broker.buildDiagnosticsFactsJson());
        assertFalse(denied.getBoolean("overlayPermissionGranted"));
        assertFalse(denied.getBoolean("recordAudioPermissionGranted"));

        ShadowSettings.setCanDrawOverlays(true);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);

        JSONObject granted = new JSONObject(broker.buildDiagnosticsFactsJson());
        assertTrue(granted.getBoolean("overlayPermissionGranted"));
        assertTrue(granted.getBoolean("recordAudioPermissionGranted"));
    }

    @Test
    public void normalizeCloudRequestBodyTurnsEmptyArrayIntoNullForRouteGateGetAdmission() {
        assertNull(AlphaPlatformBrokerService.normalizeCloudRequestBody(null));
        assertNull(AlphaPlatformBrokerService.normalizeCloudRequestBody(new byte[0]));
        byte[] jsonBytes = "{\"code\":\"ABC\"}".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(jsonBytes, AlphaPlatformBrokerService.normalizeCloudRequestBody(jsonBytes));

        CloudRequestPolicy policy = new CloudRequestPolicy(
            "[{\"prefixes\":[\"/api\"],\"id\":\"[A-Za-z0-9._:@+-]{1,512}\",\"routes\":["
                + "{\"method\":\"GET\",\"path\":\"/api/v1/user\"},"
                + "{\"method\":\"GET\",\"path\":\"/api/v1/billing/limits\"}"
                + "]}]"
        );
        assertTrue(policy.loaded());
        CloudRequestPolicy.Holding signedInKey = new CloudRequestPolicy.Holding(1, false, false, false, false);
        CloudRequestPolicy.Origin origin = CloudRequestPolicy.originOf("https://cloud.alphaphone.dev");

        CloudRequestPolicy.Planned rawEmptyUser = policy.plan(
            signedInKey,
            origin,
            "GET",
            "/api/v1/user",
            Map.of(),
            new byte[0]
        );
        assertTrue(rawEmptyUser.plan() instanceof CloudRequestPolicy.Refuse);
        assertEquals(
            CloudRequestPolicy.Refusal.NOT_LISTED,
            ((CloudRequestPolicy.Refuse) rawEmptyUser.plan()).why()
        );

        CloudRequestPolicy.Planned normalizedUser = policy.plan(
            signedInKey,
            origin,
            "GET",
            "/api/v1/user",
            Map.of(),
            AlphaPlatformBrokerService.normalizeCloudRequestBody(new byte[0])
        );
        assertTrue(normalizedUser.plan() instanceof CloudRequestPolicy.Send);

        CloudRequestPolicy.Planned normalizedLimits = policy.plan(
            signedInKey,
            origin,
            "GET",
            "/api/v1/billing/limits",
            Map.of(),
            AlphaPlatformBrokerService.normalizeCloudRequestBody(new byte[0])
        );
        assertTrue(normalizedLimits.plan() instanceof CloudRequestPolicy.Send);
    }

    @Test
    public void mapsCloudTileAndViewportRoutesAdmitExpectedHeadersAndEncodeCacheControl() throws Exception {
        CloudRequestPolicy policy = new CloudRequestPolicy(
            "[{\"prefixes\":[\"/api\"],\"id\":\"[A-Za-z0-9._:@+-]{1,512}\",\"routes\":["
                + "{\"method\":\"GET\",\"path\":\"/api/v1/maps/capabilities\"},"
                + "{\"method\":\"GET\",\"path\":\"/api/v1/maps/tiles/{z}/{x}/{y}\"},"
                + "{\"method\":\"POST\",\"path\":\"/api/v1/maps/tiles/viewport\"}"
                + "]}]"
        );
        assertTrue(policy.loaded());
        CloudRequestPolicy.Holding signedInKey = new CloudRequestPolicy.Holding(1, false, false, false, false);
        CloudRequestPolicy.Origin origin = CloudRequestPolicy.originOf("https://cloud.alphaphone.dev");

        assertTrue(policy.plan(
            signedInKey,
            origin,
            "GET",
            "/api/v1/maps/capabilities",
            Map.of("content-type", "application/json"),
            null
        ).plan() instanceof CloudRequestPolicy.Send);

        assertTrue(policy.plan(
            signedInKey,
            origin,
            "GET",
            "/api/v1/maps/tiles/12/654/1582",
            Map.of("Idempotency-Key", "tile-k1"),
            null
        ).plan() instanceof CloudRequestPolicy.Send);

        byte[] viewportBody = "{\"zoom\":12,\"north\":37.8,\"south\":37.7,\"east\":-122.3,\"west\":-122.5}"
            .getBytes(StandardCharsets.UTF_8);
        assertTrue(policy.plan(
            signedInKey,
            origin,
            "POST",
            "/api/v1/maps/tiles/viewport",
            Map.of("content-type", "application/json"),
            viewportBody
        ).plan() instanceof CloudRequestPolicy.Send);

        CloudRequestPolicy.Planned viewportWithIdempotency = policy.plan(
            signedInKey,
            origin,
            "POST",
            "/api/v1/maps/tiles/viewport",
            Map.of("content-type", "application/json", "Idempotency-Key", "k1"),
            viewportBody
        );
        assertTrue(viewportWithIdempotency.plan() instanceof CloudRequestPolicy.Refuse);
        assertEquals(
            CloudRequestPolicy.Refusal.HEADER_REFUSED,
            ((CloudRequestPolicy.Refuse) viewportWithIdempotency.plan()).why()
        );

        CloudRequests.Answered answered = new CloudRequests.Answered(
            200,
            "\"etag-1\"",
            "image/png",
            null,
            "private, max-age=120",
            new byte[] { 1, 2, 3 },
            null
        );
        JSONObject headers = new JSONObject(AlphaPlatformBrokerService.encodeCloudHeaders(answered));
        assertEquals("\"etag-1\"", headers.getString("etag"));
        assertEquals("image/png", headers.getString("contentType"));
        assertEquals("private, max-age=120", headers.getString("cacheControl"));
        assertFalse(headers.has("retryAfter"));
    }

    @Test
    @Config(shadows = TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void diagnosticsFactsJsonIncludesPersistedAgentGoogleConsentAndEnrichTurnInjectsAskBeforeActing() throws Exception {
        AlphaPlatformBrokerService broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        JSONObject initialFacts = new JSONObject(broker.buildDiagnosticsFactsJson());
        JSONObject initialConsent = initialFacts.getJSONObject("agentGoogleConsent");
        assertFalse(initialConsent.getBoolean("saved"));
        assertFalse(initialConsent.getBoolean("gmailChanges"));
        assertFalse(initialConsent.getBoolean("calendarEdits"));
        assertFalse(initialConsent.getBoolean("driveChanges"));

        assertTrue(broker.keepGoogleConsent(false, true));
        JSONObject updatedFacts = new JSONObject(broker.buildDiagnosticsFactsJson());
        JSONObject updatedConsent = updatedFacts.getJSONObject("agentGoogleConsent");
        assertTrue(updatedConsent.getBoolean("saved"));
        assertFalse(updatedConsent.getBoolean("gmailChanges"));
        assertTrue(updatedConsent.getBoolean("calendarEdits"));
        assertFalse(updatedConsent.getBoolean("driveChanges"));

        AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_PREFERENCES);
        assertFalse(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_PREFERENCES, "{\"askFirst\":true,\"images\":true,\"shares\":[]}"));
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        byte[] rawTurn = "{\"text\":\"Delete my alarm\",\"metadata\":{\"source\":\"native-assistant\"}}".getBytes(StandardCharsets.UTF_8);
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody enriched = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            app,
            AlphaSuitePolicy.defaults(),
            "POST",
            "/api/conversations/conv-ask/messages",
            rawTurn
        );
        JSONObject enrichedJson = new JSONObject(new String(enriched.body(), StandardCharsets.UTF_8));
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            assertTrue(enrichedJson.getJSONObject("metadata").getBoolean("askBeforeActing"));
        } else {
            assertNull(enriched.clientId());
            assertArrayEquals(rawTurn, enriched.body());
        }

        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_PREFERENCES, "{\"askFirst\":false,\"images\":true,\"shares\":[]}"));
        assertFalse(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody enrichedOff = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            app,
            AlphaSuitePolicy.defaults(),
            "POST",
            "/api/conversations/conv-ask/messages",
            rawTurn
        );
        JSONObject enrichedOffJson = new JSONObject(new String(enrichedOff.body(), StandardCharsets.UTF_8));
        assertFalse(enrichedOffJson.getJSONObject("metadata").has("askBeforeActing"));

        assertTrue(AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_PREFERENCES));
    }
}

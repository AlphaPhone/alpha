package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentChannel;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.ipc.AlphaSuitePolicy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AlphaHeadlessPhoneStatusAndBackRoutingTest {

    private static final class RecordingBackExecutor implements AlphaHeadlessViewOpenHandler.LaunchExecutor {
        final Set<String> installed;
        final List<String> agentOpenPackages = new ArrayList<>();
        final List<String> launchedPackages = new ArrayList<>();
        int homeCalls = 0;
        int backCalls = 0;
        int collapseCalls = 0;
        int browserCollapseCalls = 0;
        boolean allowBack = true;

        RecordingBackExecutor(Set<String> installed) {
            this.installed = installed;
        }

        @Override public boolean isSignedAlphaInstalled(String packageName) {
            return installed.contains(packageName);
        }

        @Override public boolean launchAgentOpen(
            String packageName,
            String rawUri,
            String claimId,
            String payloadJson,
            Consumer<Boolean> onCallbackResult
        ) {
            agentOpenPackages.add(packageName);
            if (onCallbackResult != null) {
                onCallbackResult.accept(Boolean.TRUE);
            }
            return true;
        }

        @Override public boolean launchSettingsRoute(String packageName, String route) {
            return true;
        }

        @Override public boolean launchSystemSettings(String action) {
            return true;
        }

        @Override public boolean launchPackage(String packageName) {
            launchedPackages.add(packageName);
            return true;
        }

        @Override public boolean launchHome() {
            homeCalls++;
            return true;
        }

        @Override public boolean performBack() {
            backCalls++;
            return allowBack;
        }

        @Override public void collapseOverlay() {
            collapseCalls++;
        }

        @Override public void collapseOverlayForBrowserPage() {
            browserCollapseCalls++;
        }
    }

    private static AlphaHeadlessViewOpenHandler.AgentRpc okRpc(String claimId) {
        return (method, path, body) -> {
            if ("/api/views/interact-claim".equals(path)) {
                return CompletableFuture.completedFuture(new AgentChannel.Response(
                    200,
                    ("{\"claimId\":\"" + claimId + "\"}").getBytes(StandardCharsets.UTF_8)
                ));
            }
            return CompletableFuture.completedFuture(new AgentChannel.Response(
                200,
                "{\"ok\":true,\"accepted\":true}".getBytes(StandardCharsets.UTF_8)
            ));
        };
    }

    private static JSONObject makeViewsAction(String requestId, String clientId, String viewId) throws Exception {
        return new JSONObject()
            .put("action", "VIEWS")
            .put("data", new JSONObject().put("values", new JSONObject()
                .put("mode", "show")
                .put("viewId", viewId)
                .put("navigationBinding", new JSONObject()
                    .put("requestId", requestId)
                    .put("clientId", clientId)
                    .put("viewId", viewId)
                    .put("viewType", "gui")
                    .put("installationId", "alpha"))));
    }

    @After
    public void tearDown() {
        AlphaHeadlessViewOpenHandler.clearLastLaunchedView();
        AlphaContextRegistryService.clearForegroundRegistered();
        AlphaAgentBrokerService.clearRecentNativeCaller();
    }

    @Test
    public void browserPageOpenUsesBrowserCollapseHookWhileRegularAppOpenUsesStandardCollapse() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String clientId = "alpha-headless-browser-collapse";
        RecordingBackExecutor executor = new RecordingBackExecutor(Set.of(
            "ai.alphacompute.native.notes",
            "ai.alphacompute.native.browser"
        ));

        JSONArray notesResults = new JSONArray().put(makeViewsAction("req-notes-1", clientId, "notes"));
        AlphaHeadlessViewOpenHandler.PreparedView notesView =
            AlphaHeadlessViewOpenHandler.extractPreparedView(notesResults, clientId);
        assertNotNull(notesView);
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(notesView, policy, executor, okRpc("claim-notes-1")));
        assertEquals(1, executor.collapseCalls);
        assertEquals(0, executor.browserCollapseCalls);

        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen browserOpen =
            new AlphaHeadlessViewOpenHandler.PreparedBrowserOpen(
                "https://example.org/docs",
                true,
                clientId,
                "browser-k1"
            );
        assertTrue(AlphaHeadlessViewOpenHandler.executeBrowserOpen(
            browserOpen,
            policy,
            executor,
            (title, detail, approveLabel, cancelLabel, choose) -> choose.accept(true)
        ));
        assertEquals(1, executor.collapseCalls);
        assertEquals(1, executor.browserCollapseCalls);
    }

    @Test
    public void foregroundObservationViewTracksNativeAppsWithoutAccessibilityAndReplacesStaleHome() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        assertEquals(
            "notes",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                null,
                null,
                policy,
                "com.android.launcher3",
                "notes",
                "ai.alphacompute.native.notes",
                null,
                null,
                null
            )
        );
        assertEquals(
            "calendar",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                null,
                null,
                policy,
                "com.android.launcher3",
                null,
                null,
                null,
                "ai.alphacompute.native.calendar",
                null
            )
        );
        assertEquals(
            "files",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                null,
                null,
                policy,
                "com.android.launcher3",
                null,
                null,
                null,
                null,
                "files"
            )
        );

        JSONObject metadata = new JSONObject()
            .put("observation", new JSONObject()
                .put("view", "home")
                .put("revision", 2)
                .put("sensitive", false));
        assertTrue(AlphaHeadlessViewOpenHandler.attachLocationAndTimeMetadata(
            metadata,
            "America/Los_Angeles",
            "2026-12-10",
            null,
            false,
            "notes"
        ));
        assertEquals("notes", metadata.getJSONObject("observation").getString("view"));
    }

    @Test
    public void backViewRouteExecutesPerformBackAndClearsForegroundTracking() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String clientId = "alpha-headless-back-route";
        RecordingBackExecutor executor = new RecordingBackExecutor(Set.of());
        AlphaHeadlessViewOpenHandler.recordLaunchedView("notes", null);
        assertEquals("notes", AlphaHeadlessViewOpenHandler.currentLastLaunchedView());

        JSONArray backResults = new JSONArray().put(makeViewsAction("req-back-1", clientId, "back"));
        AlphaHeadlessViewOpenHandler.PreparedView backView =
            AlphaHeadlessViewOpenHandler.extractPreparedView(backResults, clientId);
        assertNotNull(backView);
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(backView, policy, executor, okRpc("claim-back-1")));
        assertNull(AlphaHeadlessViewOpenHandler.currentLastLaunchedView());
        assertEquals(1, executor.backCalls);
        assertEquals(0, executor.homeCalls);
        assertEquals(0, executor.collapseCalls);
        assertEquals(1, executor.browserCollapseCalls);
        assertTrue(AlphaContextRegistryService.currentForegroundRegisteredView().isEmpty());
        assertTrue(AlphaAgentBrokerService.currentRecentNativeCallerPackage().isEmpty());
    }

    @Test
    public void installedAppFactsUseTheRunningBuildAndDoNotClaimAnUpdateTime() throws Exception {
        JSONObject status = AlphaHeadlessPhoneStatus.readPhoneStatusJson(org.robolectric.RuntimeEnvironment.getApplication());
        assertNotNull(status);
        JSONObject app = status.getJSONObject("app");
        assertEquals(BuildConfig.VERSION_CODE, app.getInt("build"));
        String name = BuildConfig.VERSION_NAME;
        if (name == null || name.isBlank()) assertFalse(app.has("version"));
        else assertEquals(name.trim(), app.getString("version"));
        assertFalse(app.has("appUpdatedAt"));
        assertFalse(app.has("installedAt"));
    }

    @Test
    public void phoneStatusHelpersAndTurnEnrichmentAttachStatusOnlyWhenNonSensitive() throws Exception {
        JSONObject battery = AlphaHeadlessPhoneStatus.buildBatteryJson(84, true, true, false);
        assertNotNull(battery);
        assertEquals(84, battery.getInt("percent"));
        assertTrue(battery.getBoolean("charging"));
        assertTrue(battery.getBoolean("plugged"));
        assertFalse(battery.getBoolean("powerSave"));
        assertNull(AlphaHeadlessPhoneStatus.buildBatteryJson(-1, null, null, null));

        assertEquals(50, AlphaHeadlessPhoneStatus.volumePercent(5, 10));
        assertEquals(-1, AlphaHeadlessPhoneStatus.volumePercent(5, 0));
        assertEquals("media", AlphaHeadlessPhoneStatus.mapVolumeStream("music"));
        assertEquals("ring", AlphaHeadlessPhoneStatus.mapVolumeStream("ring"));
        assertEquals("alarm", AlphaHeadlessPhoneStatus.mapVolumeStream("alarm"));
        assertNull(AlphaHeadlessPhoneStatus.mapVolumeStream("voice_call"));

        assertEquals("light", AlphaHeadlessPhoneStatus.mapAppearance("Light"));
        assertEquals("light", AlphaHeadlessPhoneStatus.mapAppearance("crisp-light"));
        assertEquals("system", AlphaHeadlessPhoneStatus.mapAppearance("{\"theme\":\"system\"}"));
        assertEquals("system", AlphaHeadlessPhoneStatus.mapAppearance("material-you"));
        assertEquals("dark", AlphaHeadlessPhoneStatus.mapAppearance("alpha-ink"));
        assertEquals("dark", AlphaHeadlessPhoneStatus.mapAppearance("ink-dark"));
        assertEquals("dark", AlphaHeadlessPhoneStatus.mapAppearance("ink_dark"));

        JSONObject phoneStatus = new JSONObject()
            .put("battery", battery)
            .put("volumes", new JSONArray().put(new JSONObject().put("stream", "media").put("percent", 50)))
            .put("appearance", "dark")
            .put("account", new JSONObject().put("signedIn", true))
            .put("app", new JSONObject().put("build", 1509).put("version", "1.5.0"));

        byte[] raw = "{\"text\":\"What is my battery level?\",\"metadata\":{\"source\":\"os-overlay\"}}"
            .getBytes(StandardCharsets.UTF_8);
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody nonSensitive = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            "POST",
            "/api/conversations/conv-status/messages",
            raw,
            "alpha-headless-status-1",
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-10",
            null,
            false,
            "notes",
            false,
            phoneStatus
        );
        JSONObject enrichedJson = new JSONObject(new String(nonSensitive.body(), StandardCharsets.UTF_8));
        JSONObject enrichedStatus = enrichedJson.getJSONObject("metadata").getJSONObject("phoneStatus");
        assertEquals(84, enrichedStatus.getJSONObject("battery").getInt("percent"));
        assertEquals("dark", enrichedStatus.getString("appearance"));
        assertEquals(1509, enrichedStatus.getJSONObject("app").getInt("build"));

        AlphaHeadlessViewOpenHandler.EnrichedTurnBody sensitiveTurn = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            "POST",
            "/api/conversations/conv-status/messages",
            raw,
            "alpha-headless-status-2",
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-10",
            null,
            true,
            "notes",
            false,
            phoneStatus
        );
        JSONObject sensitiveJson = new JSONObject(new String(sensitiveTurn.body(), StandardCharsets.UTF_8));
        assertFalse(sensitiveJson.getJSONObject("metadata").has("phoneStatus"));
    }

    @Test
    public void cameraViewOpenForcesOverlayCollapseWhileRegularAppUsesStandardCollapse() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String clientId = "alpha-headless-camera-collapse";
        RecordingBackExecutor executor = new RecordingBackExecutor(Set.of(
            "ai.alphacompute.native.camera",
            "ai.alphacompute.native.notes"
        ));

        JSONArray cameraResults = new JSONArray().put(makeViewsAction("req-camera-1", clientId, "camera"));
        AlphaHeadlessViewOpenHandler.PreparedView cameraView =
            AlphaHeadlessViewOpenHandler.extractPreparedView(cameraResults, clientId);
        assertNotNull(cameraView);
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(cameraView, policy, executor, okRpc("claim-camera-1")));
        assertEquals(0, executor.collapseCalls);
        assertEquals(1, executor.browserCollapseCalls);

        assertTrue(AlphaHeadlessViewOpenHandler.shouldForceCollapseOverlayForView(
            AlphaHeadlessViewOpenHandler.resolveViewRoute("camera")
        ));
        assertTrue(AlphaHeadlessViewOpenHandler.shouldForceCollapseOverlayForView(
            AlphaHeadlessViewOpenHandler.resolveViewRoute("browser")
        ));
        assertFalse(AlphaHeadlessViewOpenHandler.shouldForceCollapseOverlayForView(
            AlphaHeadlessViewOpenHandler.resolveViewRoute("notes")
        ));

        JSONArray notesResults = new JSONArray().put(makeViewsAction("req-notes-2", clientId, "notes"));
        AlphaHeadlessViewOpenHandler.PreparedView notesView =
            AlphaHeadlessViewOpenHandler.extractPreparedView(notesResults, clientId);
        assertNotNull(notesView);
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(notesView, policy, executor, okRpc("claim-notes-2")));
        assertEquals(1, executor.collapseCalls);
        assertEquals(1, executor.browserCollapseCalls);
    }
}

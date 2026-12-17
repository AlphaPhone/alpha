package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.headless.AlphaHeadlessLocationProvider;
import ai.alphacompute.alphaphone.overlay.AlphaBrokerTurnBridge;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.content.Intent;
import android.provider.Settings;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaHeadlessViewOpenHandlerTest {
    private static final class RecordingExecutor implements AlphaHeadlessViewOpenHandler.LaunchExecutor {
        final Set<String> installedSigned;
        final List<String> agentOpenPackages = new ArrayList<>();
        final List<String> agentOpenUris = new ArrayList<>();
        final List<String> agentOpenPayloads = new ArrayList<>();
        final List<Boolean> agentOpenHadCallback = new ArrayList<>();
        final List<String> settingsRoutes = new ArrayList<>();
        final List<String> systemSettingsActions = new ArrayList<>();
        final Set<String> refusedSystemSettingsActions = new HashSet<>();
        final List<String> launchedPackages = new ArrayList<>();
        boolean current = true;
        AlphaHeadlessViewOpenHandler.ViewOrigin source;
        Runnable beforeReceipt;
        boolean retireOnCollapse;
        boolean allowAgentOpen = true;
        Boolean callbackOutcome = Boolean.TRUE;
        AlphaHeadlessViewOpenHandler.ActionOpenReceipt nextReceipt;
        boolean allowSettingsRoute = true;
        boolean allowSystemSettings = true;
        boolean allowLaunchPackage = true;
        boolean allowHome = true;
        int homeCalls;
        int collapseCalls;

        RecordingExecutor(Set<String> installedSigned) {
            this.installedSigned = installedSigned;
        }

        @Override public boolean isCurrent() { return current; }
        @Override public AlphaHeadlessViewOpenHandler.ViewOrigin origin() { return source; }

        @Override public boolean isSignedAlphaInstalled(String packageName) {
            return installedSigned.contains(packageName);
        }

        @Override public boolean launchAgentOpen(
            String packageName,
            String rawUri,
            String claimId,
            String payloadJson,
            Consumer<Boolean> onCallbackResult
        ) {
            if (!allowAgentOpen) return false;
            agentOpenPackages.add(packageName);
            agentOpenUris.add(rawUri);
            agentOpenPayloads.add(payloadJson == null ? "" : payloadJson);
            agentOpenHadCallback.add(onCallbackResult != null);
            if (callbackOutcome != null && onCallbackResult != null) {
                if (beforeReceipt != null) beforeReceipt.run();
                onCallbackResult.accept(callbackOutcome);
            }
            return true;
        }

        @Override public boolean launchAgentOpenWithReceipt(
            String packageName,
            String rawUri,
            String claimId,
            String payloadJson,
            Consumer<AlphaHeadlessViewOpenHandler.ActionOpenReceipt> onReceipt
        ) {
            if (!allowAgentOpen) return false;
            agentOpenPackages.add(packageName);
            agentOpenUris.add(rawUri);
            agentOpenPayloads.add(payloadJson == null ? "" : payloadJson);
            agentOpenHadCallback.add(onReceipt != null);
            if (onReceipt != null) {
                AlphaHeadlessViewOpenHandler.ActionOpenReceipt receipt = nextReceipt;
                if (receipt != null) {
                    nextReceipt = null;
                    onReceipt.accept(receipt);
                } else if (callbackOutcome != null) {
                    onReceipt.accept(new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
                        Boolean.TRUE.equals(callbackOutcome),
                        null,
                        null
                    ));
                }
            }
            return true;
        }

        @Override public boolean launchSettingsRoute(String packageName, String route) {
            if (!allowSettingsRoute) return false;
            settingsRoutes.add(packageName + ":" + route);
            return true;
        }

        @Override public boolean launchSystemSettings(String action) {
            if (!allowSystemSettings || refusedSystemSettingsActions.contains(action)) return false;
            systemSettingsActions.add(action);
            return true;
        }

        @Override public boolean launchPackage(String packageName) {
            if (!allowLaunchPackage) return false;
            launchedPackages.add(packageName);
            return true;
        }

        @Override public boolean launchHome() {
            homeCalls++;
            return allowHome;
        }

        @Override public void collapseOverlay() {
            if (retireOnCollapse) current = false;
            collapseCalls++;
        }
    }

    @Test public void driveUsesOnlyTheDriveHandoffAndNeverFallsBackToFiles() {
        var policy = AlphaSuitePolicy.defaults();
        String pkg = "ai.alphacompute.native.files";
        var executor = new RecordingExecutor(Set.of(pkg));
        assertEquals(1, AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "google drive").size());
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "drive", "claim", false, null));
        assertEquals(List.of(pkg), executor.agentOpenPackages);
        assertEquals(List.of("alpha://drive/"), executor.agentOpenUris);
        assertEquals(List.of("{\"view\":\"Drive\"}"), executor.agentOpenPayloads);
        executor.callbackOutcome = false;
        assertFalse(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "drive", "claim", false, null));
        executor.allowAgentOpen = false;
        assertFalse(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "drive", null, false, null));
        assertTrue(executor.launchedPackages.isEmpty());
    }

    @Test public void resolvesAllAlphaAppsAndSubviewsToExpectedTargets() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        Map<String, String> expectedPackages = new LinkedHashMap<>();
        expectedPackages.put("slack", "ai.alphacompute.native.slack");
        expectedPackages.put("telegram", "ai.alphacompute.native.telegram");
        expectedPackages.put("signal", "ai.alphacompute.native.signal");
        expectedPackages.put("messages", "ai.alphacompute.native.messages");
        expectedPackages.put("phone", "ai.alphacompute.native.phone");
        expectedPackages.put("contacts", "ai.alphacompute.native.contacts");
        expectedPackages.put("calendar", "ai.alphacompute.native.calendar");
        expectedPackages.put("clock", "ai.alphacompute.native.clock");
        expectedPackages.put("timers", "ai.alphacompute.native.clock");
        expectedPackages.put("alarms", "ai.alphacompute.native.clock");
        expectedPackages.put("stopwatch", "ai.alphacompute.native.clock");
        expectedPackages.put("world", "ai.alphacompute.native.clock");
        expectedPackages.put("notes", "ai.alphacompute.native.notes");
        expectedPackages.put("reminders", "ai.alphacompute.native.reminders");
        expectedPackages.put("new-reminder", "ai.alphacompute.native.reminders");
        expectedPackages.put("inbox", "ai.alphacompute.native.inbox");
        expectedPackages.put("mail", "ai.alphacompute.native.inbox");
        expectedPackages.put("workflows", "ai.alphacompute.native.workflows");
        expectedPackages.put("browser", "ai.alphacompute.native.browser");
        expectedPackages.put("bookmarks", "ai.alphacompute.native.browser");
        expectedPackages.put("browser-history", "ai.alphacompute.native.browser");
        expectedPackages.put("maps", "ai.alphacompute.native.maps");
        expectedPackages.put("wallet", "ai.alphacompute.native.wallet");
        expectedPackages.put("camera", "ai.alphacompute.native.camera");
        expectedPackages.put("photos", "ai.alphacompute.native.photos");
        expectedPackages.put("photo-library", "ai.alphacompute.native.photos");
        expectedPackages.put("albums", "ai.alphacompute.native.photos");
        expectedPackages.put("drive", "ai.alphacompute.native.files");
        expectedPackages.put("files", "ai.alphacompute.native.files");
        expectedPackages.put("downloads", "ai.alphacompute.native.files");
        expectedPackages.put("all-files", "ai.alphacompute.native.files");
        expectedPackages.put("documents", "ai.alphacompute.native.files");
        expectedPackages.put("files-trash", "ai.alphacompute.native.files");
        expectedPackages.put("assistant", "ai.alphacompute.native.assistant");
        expectedPackages.put("settings", "ai.alphacompute.os.settings");
        expectedPackages.put("ai", "ai.alphacompute.os.settings");
        expectedPackages.put("updates", "ai.alphacompute.os.settings");
        expectedPackages.put("account", "ai.alphacompute.os.settings");
        expectedPackages.put("passwords", "ai.alphacompute.os.settings");
        expectedPackages.put("provider-keys", "ai.alphacompute.os.settings");
        expectedPackages.put("sandboxed-play", "ai.alphacompute.os.settings");
        expectedPackages.put("linux-terminal", "ai.alphacompute.os.settings");
        expectedPackages.put("app store", "ai.alphacompute.os.settings");
        expectedPackages.put("play store", "ai.alphacompute.os.settings");

        for (Map.Entry<String, String> entry : expectedPackages.entrySet()) {
            List<AlphaSuitePolicy.AppRule> candidates =
                AlphaCorePluginDispatch.resolveLaunchCandidates(policy, entry.getKey());
            assertFalse("Expected candidate for " + entry.getKey(), candidates.isEmpty());
            assertEquals("First candidate for " + entry.getKey(), entry.getValue(), candidates.get(0).applicationId());
        }

        AlphaHeadlessViewOpenHandler.ViewTarget home = AlphaHeadlessViewOpenHandler.resolveViewRoute("home");
        assertNotNull(home);
        assertTrue(home.home());
        assertEquals("alpha://clock/timers", AlphaHeadlessViewOpenHandler.resolveViewRoute("timers").buildAlphaUri());
        assertEquals("alpha://clock/alarms", AlphaHeadlessViewOpenHandler.resolveViewRoute("alarms").buildAlphaUri());
        assertEquals("alpha://clock/world", AlphaHeadlessViewOpenHandler.resolveViewRoute("world").buildAlphaUri());
        assertEquals("alpha://reminders/new", AlphaHeadlessViewOpenHandler.resolveViewRoute("new-reminder").buildAlphaUri());
        assertEquals("local-ai", AlphaHeadlessViewOpenHandler.resolveViewRoute("ai").settingsRoute());
        assertEquals("updates", AlphaHeadlessViewOpenHandler.resolveViewRoute("updates").settingsRoute());
        assertEquals("google", AlphaHeadlessViewOpenHandler.resolveViewRoute("google settings").settingsRoute());
        assertEquals("account", AlphaHeadlessViewOpenHandler.resolveViewRoute("account").settingsRoute());
        assertEquals("passwords", AlphaHeadlessViewOpenHandler.resolveViewRoute("passwords").settingsRoute());
        assertEquals("passwords", AlphaHeadlessViewOpenHandler.resolveViewRoute("password vault").settingsRoute());
        assertEquals("provider-keys", AlphaHeadlessViewOpenHandler.resolveViewRoute("provider-keys").settingsRoute());
        assertEquals("provider-keys", AlphaHeadlessViewOpenHandler.resolveViewRoute("api keys").settingsRoute());
        assertEquals("sandboxed-play", AlphaHeadlessViewOpenHandler.resolveViewRoute("sandboxed-play").settingsRoute());
        assertEquals("sandboxed-play", AlphaHeadlessViewOpenHandler.resolveViewRoute("app store").settingsRoute());
        assertEquals("sandboxed-play", AlphaHeadlessViewOpenHandler.resolveViewRoute("play store").settingsRoute());
        assertEquals("sandboxed-play", AlphaHeadlessViewOpenHandler.resolveViewRoute("google play store").settingsRoute());
        assertEquals("linux-terminal", AlphaHeadlessViewOpenHandler.resolveViewRoute("linux-terminal").settingsRoute());
        assertEquals("linux-terminal", AlphaHeadlessViewOpenHandler.resolveViewRoute("linux terminal").settingsRoute());
    }

    @Test public void computesInstalledUiViewsWithinSchemaBounds() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        List<String> full = AlphaHeadlessViewOpenHandler.computeAvailableUiViews(policy, pkg -> true);
        assertTrue(full.size() <= 64);
        assertTrue(full.contains("home"));
        assertTrue(full.contains("back"));
        assertTrue(full.contains("slack"));
        assertTrue(full.contains("timers"));
        assertTrue(full.contains("alarms"));
        assertTrue(full.contains("world"));
        assertTrue(full.contains("stopwatch"));
        assertTrue(full.contains("notes"));
        assertTrue(full.contains("settings"));
        assertTrue(full.contains("ai"));
        assertTrue(full.contains("passwords"));
        assertTrue(full.contains("provider-keys"));
        assertTrue(full.contains("sandboxed-play"));
        assertTrue(full.contains("linux-terminal"));
        assertTrue(full.contains("signal"));

        List<String> subset = AlphaHeadlessViewOpenHandler.computeAvailableUiViews(
            policy,
            Set.of("ai.alphacompute.native.slack", "ai.alphacompute.native.clock")::contains
        );
        assertEquals(List.of("home", "back", "slack", "clock", "world", "alarms", "timers", "stopwatch"), subset);

        List<String> empty = AlphaHeadlessViewOpenHandler.computeAvailableUiViews(policy, pkg -> false);
        assertEquals(List.of("home", "back"), empty);
    }

    @Test public void enrichesTurnPayloadAndBrokerBodiesWithoutClobberingExistingMetadata() throws Exception {
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        JSONObject payload = new JSONObject()
            .put("text", "Open Slack")
            .put("metadata", new JSONObject().put("quote", "earlier"));

        boolean enriched = AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            payload,
            clientId,
            List.of("home", "slack", "timers", "notes"),
            "America/Los_Angeles"
        );
        assertTrue(enriched);

        JSONObject meta = payload.getJSONObject("metadata");
        assertEquals("earlier", meta.getString("quote"));
        assertEquals("completed-action", meta.getString("viewDelivery"));
        assertEquals(clientId, meta.getString("viewClientId"));
        JSONObject voiceUi = meta.getJSONObject("voiceUi");
        assertEquals("completed-action", voiceUi.getString("viewDelivery"));
        assertEquals(clientId, voiceUi.getString("uiClientId"));
        assertEquals("saved-note-v1", voiceUi.getString("uiNotesEditor"));
        assertEquals("America/Los_Angeles", voiceUi.getString("uiTimeZone"));
        assertEquals(4, voiceUi.getJSONArray("uiViews").length());

        assertFalse(AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            payload,
            "another-client",
            List.of("home"),
            "UTC"
        ));
        assertEquals(clientId, payload.getJSONObject("metadata").getString("viewClientId"));

        byte[] rawBody = "{\"text\":\"Set a 3 minute timer\"}".getBytes(StandardCharsets.UTF_8);
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody brokerBody =
            AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
                "POST",
                "/api/conversations/conv-1/messages",
                rawBody,
                clientId,
                List.of("home", "clock", "timers"),
                "UTC"
            );
        assertEquals(clientId, brokerBody.clientId());
        JSONObject parsedBroker = new JSONObject(new String(brokerBody.body(), StandardCharsets.UTF_8));
        assertEquals("completed-action", parsedBroker.getJSONObject("metadata").getString("viewDelivery"));
        assertFalse(parsedBroker.getJSONObject("metadata").getJSONObject("voiceUi").has("uiNotesEditor"));

        AlphaHeadlessViewOpenHandler.EnrichedTurnBody nonChat =
            AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
                "GET",
                "/api/conversations/conv-1/messages",
                rawBody,
                clientId,
                List.of("home"),
                "UTC"
            );
        assertNull(nonChat.clientId());
    }

    @Test public void executesOpenSlackAndOpenTimersViewHandoffsEndToEnd() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String clientId = "alpha-headless-test-1";
        JSONArray actionResults = new JSONArray()
            .put(new JSONObject().put("action", "CLOCK_TIMER").put("data", new JSONObject()))
            .put(viewsResult("req-timers-1", clientId, "timers", null));

        AlphaHeadlessViewOpenHandler.PreparedView prepared =
            AlphaHeadlessViewOpenHandler.extractPreparedView(actionResults, clientId);
        assertNotNull(prepared);
        assertEquals("timers", prepared.viewId());
        assertEquals("req-timers-1", prepared.requestId());

        RecordingExecutor executor = new RecordingExecutor(Set.of(
            "ai.alphacompute.native.clock",
            "ai.alphacompute.native.slack"
        ));
        List<String> rpcPaths = new ArrayList<>();
        List<JSONObject> rpcBodies = new ArrayList<>();
        AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> {
            rpcPaths.add(method + " " + path);
            try {
                rpcBodies.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
            if ("/api/views/interact-claim".equals(path)) {
                return CompletableFuture.completedFuture(new AgentChannel.Response(
                    200,
                    "{\"claimId\":\"claim-timers-1\"}".getBytes(StandardCharsets.UTF_8)
                ));
            }
            return CompletableFuture.completedFuture(new AgentChannel.Response(
                200,
                "{\"ok\":true,\"accepted\":true}".getBytes(StandardCharsets.UTF_8)
            ));
        };

        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(prepared, policy, executor, rpc));
        assertEquals(List.of("POST /api/views/interact-claim", "POST /api/views/interact-result"), rpcPaths);
        assertEquals(List.of("ai.alphacompute.native.clock"), executor.agentOpenPackages);
        assertEquals(List.of("alpha://clock/timers"), executor.agentOpenUris);
        assertEquals(1, executor.collapseCalls);
        JSONObject settled = rpcBodies.get(1);
        assertEquals("claim-timers-1", settled.getString("claimId"));
        assertTrue(settled.getBoolean("success"));
        assertTrue(settled.getJSONObject("result").getBoolean("switched"));

        AlphaHeadlessViewOpenHandler.PreparedView slackPrepared = new AlphaHeadlessViewOpenHandler.PreparedView(
            "req-slack-1",
            clientId,
            "slack",
            "gui",
            "alpha",
            null
        );
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(slackPrepared, policy, executor, rpc));
        assertEquals("ai.alphacompute.native.slack", executor.agentOpenPackages.get(1));
        assertEquals("alpha://slack/", executor.agentOpenUris.get(1));
        assertEquals(2, executor.collapseCalls);
    }

    @Test public void missingUpdateDestinationCannotBeReportedAsACheck() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor executor = new RecordingExecutor(Set.of(
            "ai.alphacompute.os.settings", "ai.alphacompute.settings"
        ));
        executor.allowSettingsRoute = false;
        assertFalse(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "updates", "check", false, null));
        assertTrue(executor.launchedPackages.isEmpty());
        assertTrue(executor.agentOpenPackages.isEmpty());
        assertEquals(0, executor.collapseCalls);
        RecordingExecutor thinOnly = new RecordingExecutor(Set.of("ai.alphacompute.settings"));
        assertFalse(AlphaHeadlessViewOpenHandler.launchView(policy, thinOnly, "check for updates", "check", false, null));
        assertTrue(thinOnly.agentOpenPackages.isEmpty());
        assertTrue(thinOnly.launchedPackages.isEmpty());
        executor.allowSettingsRoute = true;
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "updates", "check", false, null));
        assertEquals(List.of("ai.alphacompute.os.settings:updates"), executor.settingsRoutes);
        assertEquals(1, executor.collapseCalls);
    }

    @Test public void executesSettingsRouteHomeSavedNoteAndPackageFallback() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor executor = new RecordingExecutor(Set.of(
            "ai.alphacompute.os.settings",
            "ai.alphacompute.native.notes",
            "ai.alphacompute.native.slack"
        ));

        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "ai", "c-1", false, null));
        assertEquals(List.of("ai.alphacompute.os.settings:local-ai"), executor.settingsRoutes);
        assertEquals(1, executor.collapseCalls);

        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "home", "c-2", false, null));
        assertEquals(1, executor.homeCalls);
        assertEquals(2, executor.collapseCalls);

        JSONObject savedTarget = new JSONObject().put("kind", "saved-note").put("noteId", "note-99");
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "notes", "c-3", true, savedTarget));
        assertEquals(List.of("ai.alphacompute.native.notes"), executor.agentOpenPackages);
        assertEquals(List.of("alpha://notes/note/note-99"), executor.agentOpenUris);

        assertFalse(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "notes", "c-4", true, null));

        executor.allowAgentOpen = false;
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "slack", "c-5", false, null));
        assertEquals(List.of("ai.alphacompute.native.slack"), executor.launchedPackages);
    }

    @Test public void reportsHonestFailureWhenAppIsNotInstalledOrClaimRefused() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor emptyExecutor = new RecordingExecutor(Set.of());
        List<JSONObject> resultPayloads = new ArrayList<>();
        AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> {
            if ("/api/views/interact-claim".equals(path)) {
                return CompletableFuture.completedFuture(new AgentChannel.Response(
                    200,
                    "{\"claimId\":\"claim-miss\"}".getBytes(StandardCharsets.UTF_8)
                ));
            }
            try {
                resultPayloads.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
            return CompletableFuture.completedFuture(new AgentChannel.Response(
                200,
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8)
            ));
        };

        AlphaHeadlessViewOpenHandler.PreparedView missingSlack = new AlphaHeadlessViewOpenHandler.PreparedView(
            "req-miss-1",
            "client-a",
            "slack",
            "gui",
            "alpha",
            null
        );
        assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(missingSlack, policy, emptyExecutor, rpc));
        assertEquals(1, resultPayloads.size());
        assertFalse(resultPayloads.get(0).getBoolean("success"));
        assertFalse(resultPayloads.get(0).getJSONObject("result").getBoolean("switched"));
        assertEquals(0, emptyExecutor.collapseCalls);

        AlphaHeadlessViewOpenHandler.AgentRpc refusedClaim = (method, path, body) ->
            CompletableFuture.completedFuture(new AgentChannel.Response(409, "{}".getBytes(StandardCharsets.UTF_8)));
        assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(missingSlack, policy, emptyExecutor, refusedClaim));
    }

    @Test public void scansSplitSseChunksAndFiltersMismatchedClientIds() throws Exception {
        String clientId = "alpha-headless-sse-1";
        JSONObject wrongClient = new JSONObject()
            .put("type", "reply_ready")
            .put("actionResults", new JSONArray().put(viewsResult("req-wrong", "other-client", "slack", null)));
        JSONObject rightClient = new JSONObject()
            .put("type", "done")
            .put("actionResults", new JSONArray().put(viewsResult("req-right", clientId, "timers", null)));
        String fullSse = "data: " + wrongClient + "\n\ndata: " + rightClient + "\n\n";
        byte[] bytes = fullSse.getBytes(StandardCharsets.UTF_8);

        AlphaHeadlessViewOpenHandler.SseViewScanner scanner = new AlphaHeadlessViewOpenHandler.SseViewScanner(clientId);
        int mid = bytes.length / 2;
        byte[] part1 = new byte[mid];
        byte[] part2 = new byte[bytes.length - mid];
        System.arraycopy(bytes, 0, part1, 0, mid);
        System.arraycopy(bytes, mid, part2, 0, part2.length);
        scanner.acceptChunk(part1);
        scanner.acceptChunk(part2);
        scanner.finish();

        AlphaHeadlessViewOpenHandler.PreparedView found = scanner.latest();
        assertNotNull(found);
        assertEquals("req-right", found.requestId());
        assertEquals("timers", found.viewId());
    }

    @Test public void launchViewHandlesHomeAndNativeViewsViaElizaActionDispatch() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor executor = new RecordingExecutor(Set.of(
            "ai.alphacompute.native.notes",
            "ai.alphacompute.native.clock",
            "ai.alphacompute.os.settings"
        ));

        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "home", null, false, null));
        assertEquals(1, executor.homeCalls);
        assertEquals(1, executor.collapseCalls);

        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "notes", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "timers", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, executor, "ai", null, false, null));

        assertEquals(
            List.of("ai.alphacompute.native.notes", "ai.alphacompute.native.clock"),
            executor.agentOpenPackages
        );
        assertEquals(List.of("alpha://notes/", "alpha://clock/timers"), executor.agentOpenUris);
        assertEquals(List.of("ai.alphacompute.os.settings:local-ai"), executor.settingsRoutes);
        assertEquals(4, executor.collapseCalls);
    }

    @Test public void enrichesTurnPayloadWithLocationTimezoneDayAndStrictObservationFailClosed() throws Exception {
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        AlphaHeadlessLocationProvider.LocationFix fix = new AlphaHeadlessLocationProvider.LocationFix(
            37.7749,
            -122.4194,
            12.34f,
            1_733_714_400_000L,
            "gps",
            true
        );

        JSONObject payload = new JSONObject().put("text", "Search Maps for coffee nearby");
        assertTrue(AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            payload,
            clientId,
            List.of("home", "maps"),
            "America/Los_Angeles",
            "2026-12-08",
            fix,
            false,
            null
        ));

        JSONObject meta = payload.getJSONObject("metadata");
        assertEquals("America/Los_Angeles", meta.getString("timezone"));
        assertEquals("2026-12-08", meta.getString("day"));
        JSONObject topLoc = meta.getJSONObject("location");
        assertEquals(37.7749, topLoc.getDouble("latitude"), 0.0001);
        assertEquals(-122.4194, topLoc.getDouble("longitude"), 0.0001);
        assertEquals("fine", topLoc.getString("precision"));
        assertEquals("gps", topLoc.getString("source"));

        JSONObject obs = meta.getJSONObject("observation");
        assertEquals("home", obs.getString("view"));
        assertEquals(1, obs.getInt("revision"));
        assertFalse(obs.getBoolean("sensitive"));
        assertEquals("America/Los_Angeles", obs.getString("timeZone"));
        assertFalse(obs.has("calendarDay"));
        JSONObject obsLoc = obs.getJSONObject("location");
        assertEquals(4, obsLoc.length());
        assertEquals(37.7749, obsLoc.getDouble("latitude"), 0.0001);
        assertEquals(-122.4194, obsLoc.getDouble("longitude"), 0.0001);
        assertEquals(12.3, obsLoc.getDouble("accuracyMeters"), 0.01);
        assertEquals(1_733_714_400_000L, obsLoc.getLong("capturedAt"));

        JSONObject sensitivePayload = new JSONObject().put("text", "Search Maps for coffee nearby");
        assertTrue(AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            sensitivePayload,
            clientId,
            List.of("home", "maps"),
            "America/Los_Angeles",
            "2026-12-08",
            fix,
            true,
            null
        ));
        JSONObject sensitiveMeta = sensitivePayload.getJSONObject("metadata");
        assertEquals("America/Los_Angeles", sensitiveMeta.getString("timezone"));
        assertEquals("2026-12-08", sensitiveMeta.getString("day"));
        assertFalse(sensitiveMeta.has("location"));
        assertFalse(sensitiveMeta.getJSONObject("observation").has("location"));
        assertTrue(sensitiveMeta.getJSONObject("observation").getBoolean("sensitive"));

        JSONObject noFixPayload = new JSONObject().put("text", "What is on my calendar?");
        assertTrue(AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            noFixPayload,
            clientId,
            List.of("home", "calendar"),
            "America/New_York",
            "2026-12-08",
            null,
            false,
            null
        ));
        JSONObject noFixMeta = noFixPayload.getJSONObject("metadata");
        assertEquals("America/New_York", noFixMeta.getString("timezone"));
        assertEquals("2026-12-08", noFixMeta.getString("day"));
        assertFalse(noFixMeta.has("location"));
        assertFalse(noFixMeta.getJSONObject("observation").has("location"));

        JSONObject existingObsPayload = new JSONObject()
            .put("text", "Where am I?")
            .put("metadata", new JSONObject().put("observation", new JSONObject()
                .put("view", "notes")
                .put("revision", 7)
                .put("sensitive", true)));
        AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            existingObsPayload,
            clientId,
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-08",
            fix,
            false,
            null
        );
        JSONObject preservedObs = existingObsPayload.getJSONObject("metadata").getJSONObject("observation");
        assertEquals("notes", preservedObs.getString("view"));
        assertEquals(7, preservedObs.getInt("revision"));
        assertFalse(preservedObs.has("location"));
        assertFalse(existingObsPayload.getJSONObject("metadata").has("location"));

        assertTrue(AlphaHeadlessViewOpenHandler.isSensitiveForegroundTarget("com.x8bit.bitwarden", ""));
        assertTrue(AlphaHeadlessViewOpenHandler.isSensitiveForegroundTarget("ai.alphacompute.native.wallet", ""));
        assertTrue(AlphaHeadlessViewOpenHandler.isSensitiveForegroundTarget("com.android.vending", "com.android.vending.BillingActivity"));
        assertFalse(AlphaHeadlessViewOpenHandler.isSensitiveForegroundTarget("ai.alphacompute.native.assistant", ""));
        assertFalse(AlphaHeadlessViewOpenHandler.isSensitiveForegroundTarget("ai.alphacompute.native.maps", ""));
        assertFalse(AlphaHeadlessViewOpenHandler.isSensitiveForegroundTarget("com.android.systemui", ""));
        assertFalse(AlphaHeadlessViewOpenHandler.isSensitiveForegroundTarget("com.google.android.apps.nexuslauncher", ""));
    }

    @Test public void sanitizeBrowserOpenUrlAllowsOnlyHttpAndHttpsWithoutCredentials() {
        assertEquals("https://example.com", AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("https://example.com"));
        assertEquals(
            "https://en.wikipedia.org/wiki/Taco?lang=en#top",
            AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("  https://en.wikipedia.org/wiki/Taco?lang=en#top  ")
        );
        assertEquals("http://localhost:8080/status", AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("http://localhost:8080/status"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("javascript:alert(1)"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("file:///etc/passwd"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("content://sms/inbox"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("intent://scan/#Intent;scheme=zxing;end"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("data:text/html,<h1>x</h1>"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("tel:+15551234567"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("https://user:pass@example.com/secret"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("https://example.com/bad\nline"));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl("   "));
        assertNull(AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl(null));
    }

    @Test public void extractPreparedBrowserOpenMatchesClientIdAndPicksLastValidEntry() throws Exception {
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        JSONArray results = new JSONArray()
            .put(browserOpenResult("other-client", "https://ignored.example.com", true, false))
            .put(browserOpenResult(clientId, "javascript:alert(1)", true, false))
            .put(browserOpenResult(clientId, "https://first.example.com/tacos", false, false))
            .put(browserOpenResult(clientId, "https://second.example.com/recipes", true, true));

        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen extracted =
            AlphaHeadlessViewOpenHandler.extractPreparedBrowserOpen(results, clientId);
        assertNotNull(extracted);
        assertEquals("https://second.example.com/recipes", extracted.url());
        assertTrue(extracted.atOnce());
        assertEquals(clientId, extracted.clientId());
        assertFalse(extracted.requestKey().isEmpty());

        JSONArray gatedOnly = new JSONArray()
            .put(browserOpenResult(clientId, "https://example.com/review-me", false, false));
        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen gated =
            AlphaHeadlessViewOpenHandler.extractPreparedBrowserOpen(gatedOnly, clientId);
        assertNotNull(gated);
        assertEquals("https://example.com/review-me", gated.url());
        assertFalse(gated.atOnce());

        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen turnOne =
            AlphaHeadlessViewOpenHandler.extractPreparedBrowserOpen(gatedOnly, clientId, "msg-1");
        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen turnTwo =
            AlphaHeadlessViewOpenHandler.extractPreparedBrowserOpen(gatedOnly, clientId, "msg-2");
        assertNotNull(turnOne);
        assertNotNull(turnTwo);
        assertFalse(turnOne.requestKey().equals(turnTwo.requestKey()));
    }

    @Test public void executeBrowserOpenAtOnceLaunchesNativeBrowserImmediatelyAndCollapsesOverlay() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor executor = new RecordingExecutor(Set.of("ai.alphacompute.native.browser"));
        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen prepared =
            new AlphaHeadlessViewOpenHandler.PreparedBrowserOpen(
                "https://example.com/taco-night",
                true,
                "alpha-headless-client-1",
                "k1"
            );
        boolean[] reviewerCalled = new boolean[] { false };
        boolean opened = AlphaHeadlessViewOpenHandler.executeBrowserOpen(
            prepared,
            policy,
            executor,
            (title, detail, approveLabel, cancelLabel, choose) -> {
                reviewerCalled[0] = true;
                choose.accept(false);
            }
        );

        assertTrue(opened);
        assertFalse(reviewerCalled[0]);
        assertEquals(1, executor.agentOpenPackages.size());
        assertEquals("ai.alphacompute.native.browser", executor.agentOpenPackages.get(0));
        assertEquals("alpha://browser/open?url=https%3A%2F%2Fexample.com%2Ftaco-night", executor.agentOpenUris.get(0));
        JSONObject payload = new JSONObject(executor.agentOpenPayloads.get(0));
        assertEquals("Browser", payload.getString("view"));
        assertEquals("https://example.com/taco-night", payload.getString("url"));
        assertEquals(1, executor.collapseCalls);
    }

    @Test public void executeBrowserOpenGatedRequiresExplicitOwnerApproval() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor declinedExecutor = new RecordingExecutor(Set.of("ai.alphacompute.native.browser"));
        AlphaHeadlessViewOpenHandler.PreparedBrowserOpen prepared =
            new AlphaHeadlessViewOpenHandler.PreparedBrowserOpen(
                "https://example.com/menu",
                false,
                "alpha-headless-client-2",
                "k2"
            );

        List<String> reviewPrompt = new ArrayList<>();
        boolean declined = AlphaHeadlessViewOpenHandler.executeBrowserOpen(
            prepared,
            policy,
            declinedExecutor,
            (title, detail, approveLabel, cancelLabel, choose) -> {
                reviewPrompt.add(title);
                reviewPrompt.add(detail);
                reviewPrompt.add(approveLabel);
                reviewPrompt.add(cancelLabel);
                choose.accept(false);
            }
        );
        assertFalse(declined);
        assertEquals(List.of("Open this page?", "https://example.com/menu", "Open", "Cancel"), reviewPrompt);
        assertTrue(declinedExecutor.agentOpenPackages.isEmpty());
        assertEquals(0, declinedExecutor.collapseCalls);

        assertFalse(AlphaHeadlessViewOpenHandler.executeBrowserOpen(prepared, policy, declinedExecutor, null));
        assertTrue(declinedExecutor.agentOpenPackages.isEmpty());

        RecordingExecutor approvedExecutor = new RecordingExecutor(Set.of("ai.alphacompute.native.browser"));
        boolean approved = AlphaHeadlessViewOpenHandler.executeBrowserOpen(
            prepared,
            policy,
            approvedExecutor,
            (title, detail, approveLabel, cancelLabel, choose) -> choose.accept(true)
        );
        assertTrue(approved);
        assertEquals(List.of("ai.alphacompute.native.browser"), approvedExecutor.agentOpenPackages);
        assertEquals(List.of("alpha://browser/open?url=https%3A%2F%2Fexample.com%2Fmenu"), approvedExecutor.agentOpenUris);
        assertEquals(1, approvedExecutor.collapseCalls);
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    @Test public void aStoredReplyAndItsTerminalFrameHandOffEachActionOnceAcrossChunks() throws Exception {
        String client = AlphaHeadlessViewOpenHandler.newClientId();
        var actions = new JSONArray().put(browserOpenResult(client, "https://example.com/news", true, false))
            .put(new JSONObject().put("action", "MAPS_SELECT").put("data", new JSONObject()
                .put("place", new JSONObject().put("name", "Ferry Building").put("formattedAddress", "1 Ferry Bldg"))));
        var ready = new JSONObject().put("type", "reply_ready").put("actionResults", actions);
        var done = new JSONObject().put("type", "done").put("messageId", "reply-1")
            .put("userMessageId", "request-1").put("actionResults", actions);
        var scanner = new AlphaHeadlessViewOpenHandler.SseViewScanner(client);
        var maps = scanner.acceptChunk(("data: " + ready + "\n\n").getBytes(StandardCharsets.UTF_8));
        assertNotNull(maps);
        var opened = scanner.takeBrowserOpen(false);
        assertNotNull(opened);
        assertNull(scanner.acceptChunk(("data: " + done + "\n\n").getBytes(StandardCharsets.UTF_8)));
        assertNull(scanner.takeBrowserOpen(false));
        assertNull(scanner.finish());
        assertNull(scanner.takeBrowserOpen(true));
        assertEquals(maps.requestId(), scanner.latest().requestId());
        assertEquals(opened.requestKey(), scanner.latestBrowserOpen().requestKey());
        var later = new AlphaHeadlessViewOpenHandler.SseViewScanner(client);
        assertNotNull(later.acceptEvent(ready));
        assertFalse(opened.requestKey().equals(later.takeBrowserOpen(false).requestKey()));
    }

    @Test public void aBrowserReviewRequiresSuccessfulTerminalAndTransportEnd() throws Exception {
        String client = AlphaHeadlessViewOpenHandler.newClientId();
        var actions = new JSONArray().put(browserOpenResult(client, "https://example.com/news", false, false));
        var ready = new JSONObject().put("type", "reply_ready").put("actionResults", actions);
        for (boolean failed : List.of(false, true)) {
            var scanner = new AlphaHeadlessViewOpenHandler.SseViewScanner(client);
            scanner.acceptEvent(ready);
            assertNull(scanner.takeBrowserOpen(false));
            assertNull(scanner.takeBrowserOpen(true));
            var done = new JSONObject().put("type", "done").put("messageId", "answer").put("actionResults", actions);
            if (failed) done.put("failureKind", "timeout");
            scanner.acceptEvent(done);
            assertNull(scanner.takeBrowserOpen(false));
            if (failed) assertNull(scanner.takeBrowserOpen(true));
            else assertNotNull(scanner.takeBrowserOpen(true));
            assertNull(scanner.takeBrowserOpen(true));
        }
    }

    @Test public void sseViewScannerExtractsBothViewsAndBrowserOpenAcrossChunkedLines() throws Exception {
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        JSONObject viewsEvent = new JSONObject()
            .put("type", "reply_ready")
            .put("actionResults", new JSONArray().put(viewsResult("req-v1", clientId, "notes", null)));
        JSONObject browserEvent = new JSONObject()
            .put("type", "done")
            .put("actionResults", new JSONArray().put(browserOpenResult(clientId, "https://example.com/news", true, false)));
        String sse = "data: " + viewsEvent + "\n\ndata: " + browserEvent + "\n";

        AlphaHeadlessViewOpenHandler.SseViewScanner scanner = new AlphaHeadlessViewOpenHandler.SseViewScanner(clientId);
        byte[] raw = sse.getBytes(StandardCharsets.UTF_8);
        int mid = raw.length / 2;
        byte[] first = new byte[mid];
        byte[] second = new byte[raw.length - mid];
        System.arraycopy(raw, 0, first, 0, mid);
        System.arraycopy(raw, mid, second, 0, second.length);
        scanner.acceptChunk(first);
        scanner.acceptChunk(second);
        scanner.finish();

        assertNotNull(scanner.latest());
        assertEquals("req-v1", scanner.latest().requestId());
        assertEquals("notes", scanner.latest().viewId());
        assertNotNull(scanner.latestBrowserOpen());
        assertEquals("https://example.com/news", scanner.latestBrowserOpen().url());
        assertTrue(scanner.latestBrowserOpen().atOnce());
    }

    @Test public void enrichTurnPayloadPreservesBrowserObservationSelectedObject() throws Exception {
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        JSONObject payload = new JSONObject()
            .put("text", "Summarize this page")
            .put("metadata", new JSONObject()
                .put("observation", new JSONObject()
                    .put("view", "browser")
                    .put("revision", 4)
                    .put("sensitive", false)
                    .put("selectedObject", new JSONObject()
                        .put("kind", "browser-tab")
                        .put("id", "tab-42")
                        .put("revision", "4"))));

        AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            payload,
            clientId,
            List.of("home", "browser", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            null
        );

        JSONObject meta = payload.getJSONObject("metadata");
        JSONObject obs = meta.getJSONObject("observation");
        assertEquals("browser", obs.getString("view"));
        assertEquals(4, obs.getInt("revision"));
        assertFalse(obs.getBoolean("sensitive"));
        assertEquals("America/Los_Angeles", obs.getString("timeZone"));
        JSONObject selected = obs.getJSONObject("selectedObject");
        assertEquals("browser-tab", selected.getString("kind"));
        assertEquals("tab-42", selected.getString("id"));
        assertEquals("4", selected.getString("revision"));
        assertEquals(clientId, meta.getString("viewClientId"));
        assertEquals("America/Los_Angeles", meta.getJSONObject("voiceUi").getString("uiTimeZone"));
    }

    @Test public void viewsAuditFixesRouteAssistantChatsSystemSettingsAndFilesTrash() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        List<String> full = AlphaHeadlessViewOpenHandler.computeAvailableUiViews(policy, pkg -> true);
        assertTrue(full.contains("assistant"));
        assertTrue(full.contains("chats"));
        assertTrue(full.contains("files-trash"));

        List<String> onlySettings = AlphaHeadlessViewOpenHandler.computeAvailableUiViews(
            policy,
            Set.of(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE)::contains
        );
        assertFalse(onlySettings.contains("assistant"));
        assertFalse(onlySettings.contains("chats"));
        assertTrue(onlySettings.contains("settings"));

        List<String> onlyAssistant = AlphaHeadlessViewOpenHandler.computeAvailableUiViews(
            policy,
            Set.of("ai.alphacompute.native.assistant")::contains
        );
        assertEquals(List.of("home", "back", "assistant", "chats"), onlyAssistant);

        assertEquals("alpha://assistant/chats", AlphaHeadlessViewOpenHandler.resolveViewRoute("chats").buildAlphaUri());
        assertEquals("assistant", AlphaHeadlessViewOpenHandler.resolveAppKeyForView("chats"));
        assertEquals("alpha://files/trash", AlphaHeadlessViewOpenHandler.resolveViewRoute("files-trash").buildAlphaUri());
        assertEquals("alpha://files/trash", AlphaHeadlessViewOpenHandler.resolveViewRoute("trash").buildAlphaUri());

        RecordingExecutor sysExec = new RecordingExecutor(Set.of(
            "ai.alphacompute.native.assistant",
            "ai.alphacompute.native.files",
            AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE
        ));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "chats", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "files-trash", null, false, null));
        assertEquals(List.of("ai.alphacompute.native.assistant", "ai.alphacompute.native.files"), sysExec.agentOpenPackages);
        assertEquals(List.of("alpha://assistant/chats", "alpha://files/trash"), sysExec.agentOpenUris);

        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "general", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "sound", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "battery", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "display", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "privacy", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "permissions", null, false, null));
        assertEquals(
            List.of(
                Settings.ACTION_SETTINGS,
                Settings.ACTION_SOUND_SETTINGS,
                Intent.ACTION_POWER_USAGE_SUMMARY,
                Settings.ACTION_DISPLAY_SETTINGS,
                Settings.ACTION_PRIVACY_SETTINGS,
                Settings.ACTION_APPLICATION_SETTINGS
            ),
            sysExec.systemSettingsActions
        );
        assertTrue(sysExec.settingsRoutes.isEmpty());

        sysExec.systemSettingsActions.clear();
        sysExec.refusedSystemSettingsActions.add(Intent.ACTION_POWER_USAGE_SUMMARY);
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, sysExec, "battery", null, false, null));
        assertEquals(List.of(Settings.ACTION_BATTERY_SAVER_SETTINGS), sysExec.systemSettingsActions);

        RecordingExecutor fallbackExec = new RecordingExecutor(Set.of(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE));
        fallbackExec.allowSystemSettings = false;
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, fallbackExec, "general", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, fallbackExec, "sound", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, fallbackExec, "battery", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, fallbackExec, "display", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, fallbackExec, "privacy", null, false, null));
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, fallbackExec, "permissions", null, false, null));
        assertEquals(
            List.of(
                AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE + ":hub",
                AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE + ":hub",
                AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE + ":hub",
                AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE + ":themes",
                AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE + ":phone-use",
                AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE + ":phone-use"
            ),
            fallbackExec.settingsRoutes
        );
    }

    @Test public void extractsAndExecutesMapsNavigationStartAndMapsSelectHandoffs() throws Exception {
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        JSONObject navEntry = new JSONObject()
            .put("action", "MAPS_NAVIGATION_START")
            .put("data", new JSONObject()
                .put("state", "handoff")
                .put("travelMode", "walk")
                .put("destination", new JSONObject()
                    .put("provider", "google-places")
                    .put("providerPlaceId", "place-tartine")
                    .put("name", "Tartine Bakery")
                    .put("formattedAddress", "600 Guerrero St, San Francisco, CA")
                    .put("coordinates", new JSONObject()
                        .put("latitude", 37.7614)
                        .put("longitude", -122.4241))));
        JSONArray navResults = new JSONArray().put(navEntry);

        AlphaHeadlessViewOpenHandler.PreparedMapsHandoff navHandoff =
            AlphaHeadlessViewOpenHandler.extractPreparedMapsHandoff(navResults, clientId, "msg-1");
        assertNotNull(navHandoff);
        assertTrue(navHandoff.startNavigation());
        assertEquals("walk", navHandoff.travelMode());
        String navUri = navHandoff.buildAlphaUri();
        assertTrue(navUri.startsWith("alpha://maps/navigate?"));
        assertTrue(navUri.contains("lat=37.7614"));
        assertTrue(navUri.contains("lng=-122.4241"));
        assertTrue(navUri.contains("name=Tartine%20Bakery"));
        assertTrue(navUri.contains("mode=walk"));

        AlphaHeadlessViewOpenHandler.PreparedView wrappedNav =
            AlphaHeadlessViewOpenHandler.extractPreparedView(navResults, clientId, "msg-1");
        assertNotNull(wrappedNav);
        assertTrue(wrappedNav.isMapsHandoff());

        RecordingExecutor mapsExec = new RecordingExecutor(Set.of("ai.alphacompute.native.maps"));
        List<String> rpcPaths = new ArrayList<>();
        AlphaHeadlessViewOpenHandler.AgentRpc trackingRpc = (method, path, body) -> {
            rpcPaths.add(path);
            return CompletableFuture.completedFuture(
                new AgentChannel.Response(200, "{\"claimId\":\"c-maps\"}".getBytes(StandardCharsets.UTF_8))
            );
        };
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(wrappedNav, policy, mapsExec, trackingRpc));
        assertTrue(rpcPaths.isEmpty());
        assertEquals(List.of("ai.alphacompute.native.maps"), mapsExec.agentOpenPackages);
        assertEquals(List.of(navUri), mapsExec.agentOpenUris);
        assertEquals(1, mapsExec.collapseCalls);

        JSONObject alreadyDispatchedNav = new JSONObject()
            .put("action", "MAPS_NAVIGATION_START")
            .put("data", new JSONObject()
                .put("status", "dispatched")
                .put("destination", new JSONObject()
                    .put("name", "Tartine Bakery")
                    .put("coordinates", new JSONObject().put("latitude", 37.7614).put("longitude", -122.4241))));
        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedMapsHandoff(
            new JSONArray().put(alreadyDispatchedNav),
            clientId,
            "msg-2"
        ));

        JSONObject selectEntry = new JSONObject()
            .put("action", "MAPS_SELECT")
            .put("data", new JSONObject()
                .put("place", new JSONObject()
                    .put("name", "Ferry Building")
                    .put("formattedAddress", "1 Ferry Bldg, San Francisco, CA")));
        AlphaHeadlessViewOpenHandler.PreparedMapsHandoff selectHandoff =
            AlphaHeadlessViewOpenHandler.extractPreparedMapsHandoff(
                new JSONArray().put(selectEntry),
                clientId,
                "msg-3"
            );
        assertNotNull(selectHandoff);
        assertFalse(selectHandoff.startNavigation());
        assertEquals("alpha://maps/place?q=Ferry%20Building", selectHandoff.buildAlphaUri());
        assertTrue(AlphaHeadlessViewOpenHandler.executeMapsHandoff(selectHandoff, policy, mapsExec));
        assertEquals("alpha://maps/place?q=Ferry%20Building", mapsExec.agentOpenUris.get(1));

        JSONArray combined = new JSONArray()
            .put(viewsResult("req-maps-1", clientId, "maps", null))
            .put(navEntry);
        AlphaHeadlessViewOpenHandler.PreparedView combinedView =
            AlphaHeadlessViewOpenHandler.extractPreparedView(combined, clientId, "msg-4");
        assertNotNull(combinedView);
        assertFalse(combinedView.isMapsHandoff());
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(combinedView, policy, mapsExec, trackingRpc));
        assertEquals(List.of("/api/views/interact-claim", "/api/views/interact-result"), rpcPaths);
        assertEquals(navUri, mapsExec.agentOpenUris.get(2));

        AlphaHeadlessViewOpenHandler.SseViewScanner scanner = new AlphaHeadlessViewOpenHandler.SseViewScanner(clientId);
        String sse = "data: " + new JSONObject().put("messageId", "m-sse-maps").put("actionResults", navResults) + "\n\n";
        scanner.acceptChunk(sse.getBytes(StandardCharsets.UTF_8));
        scanner.finish();
        assertNotNull(scanner.latestMapsHandoff());
        assertEquals(navUri, scanner.latestMapsHandoff().buildAlphaUri());
        assertNotNull(scanner.latest());
        assertTrue(scanner.latest().isMapsHandoff());
    }

    @Test public void extractsAndExecutesBrowserInteractCommandsAndActionHandoffs() throws Exception {
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        JSONObject backFrame = new JSONObject()
            .put("type", "view:interact")
            .put("requestId", "req-br-back")
            .put("clientId", clientId)
            .put("viewId", "browser")
            .put("viewType", "gui")
            .put("installationId", "alpha")
            .put("capability", "browser-command")
            .put("params", new JSONObject().put("command", new JSONObject().put("subaction", "back")));

        AlphaHeadlessViewOpenHandler.PreparedBrowserCommand backCmd =
            AlphaHeadlessViewOpenHandler.extractBrowserCommandInteract(backFrame, clientId);
        assertNotNull(backCmd);
        assertEquals("back", backCmd.subaction());
        assertTrue(backCmd.interactFrame());
        assertNull(AlphaHeadlessViewOpenHandler.extractBrowserCommandInteract(backFrame, "other-client"));

        JSONObject refreshFrame = new JSONObject(backFrame.toString());
        refreshFrame.put("requestId", "req-br-reload");
        refreshFrame.getJSONObject("params").getJSONObject("command").put("subaction", "refresh");
        AlphaHeadlessViewOpenHandler.PreparedBrowserCommand reloadCmd =
            AlphaHeadlessViewOpenHandler.extractBrowserCommandInteract(refreshFrame, clientId);
        assertNotNull(reloadCmd);
        assertEquals("reload", reloadCmd.subaction());

        JSONObject unsupportedFrame = new JSONObject(backFrame.toString());
        unsupportedFrame.getJSONObject("params").getJSONObject("command").put("subaction", "click");
        assertNull(AlphaHeadlessViewOpenHandler.extractBrowserCommandInteract(unsupportedFrame, clientId));

        RecordingExecutor browserExec = new RecordingExecutor(Set.of("ai.alphacompute.native.browser"));
        List<JSONObject> rpcBodies = new ArrayList<>();
        List<String> rpcPaths = new ArrayList<>();
        AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> {
            rpcPaths.add(path);
            try {
                rpcBodies.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
            } catch (Exception ignored) {
            }
            return CompletableFuture.completedFuture(
                new AgentChannel.Response(200, "{\"claimId\":\"claim-br-1\"}".getBytes(StandardCharsets.UTF_8))
            );
        };

        assertTrue(AlphaHeadlessViewOpenHandler.executeBrowserInteractFrame(backCmd, policy, browserExec, rpc));
        assertEquals(List.of("/api/views/interact-claim", "/api/views/interact-result"), rpcPaths);
        assertEquals(List.of("ai.alphacompute.native.browser"), browserExec.agentOpenPackages);
        assertEquals(List.of("alpha://browser/back"), browserExec.agentOpenUris);
        assertEquals(List.of(true), browserExec.agentOpenHadCallback);
        JSONObject resultPayload = rpcBodies.get(1);
        assertTrue(resultPayload.getBoolean("success"));
        JSONObject receipt = resultPayload.getJSONObject("result");
        assertTrue(receipt.getBoolean("ok"));
        assertTrue(receipt.getJSONObject("data").getBoolean("dispatched"));
        assertFalse(receipt.getJSONObject("data").getBoolean("completed"));
        assertFalse(receipt.getJSONObject("data").getBoolean("requiresReadback"));

        browserExec.callbackOutcome = Boolean.FALSE;
        rpcBodies.clear();
        rpcPaths.clear();
        assertFalse(AlphaHeadlessViewOpenHandler.executeBrowserInteractFrame(reloadCmd, policy, browserExec, rpc));
        assertEquals(List.of("/api/views/interact-claim", "/api/views/interact-result"), rpcPaths);
        assertEquals("alpha://browser/reload", browserExec.agentOpenUris.get(1));
        assertFalse(rpcBodies.get(1).getBoolean("success"));
        assertFalse(rpcBodies.get(1).optString("error", "").isEmpty());

        JSONArray alreadyExecuted = new JSONArray().put(
            new JSONObject()
                .put("action", "BROWSER_BACK")
                .put("data", new JSONObject().put("ok", true).put("data", new JSONObject().put("dispatched", true)))
        );
        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedBrowserCommand(alreadyExecuted, clientId, "turn-1"));

        JSONArray forwardHandoff = new JSONArray().put(
            new JSONObject()
                .put("action", "BROWSER_FORWARD")
                .put("data", new JSONObject().put("state", "handoff").put("clientId", clientId))
        );
        AlphaHeadlessViewOpenHandler.PreparedView forwardView =
            AlphaHeadlessViewOpenHandler.extractPreparedView(forwardHandoff, clientId, "turn-2");
        assertNotNull(forwardView);
        assertTrue(forwardView.isBrowserCommand());
        browserExec.callbackOutcome = Boolean.TRUE;
        rpcPaths.clear();
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(forwardView, policy, browserExec, rpc));
        assertTrue(rpcPaths.isEmpty());
        assertEquals("alpha://browser/forward", browserExec.agentOpenUris.get(2));
    }

    @Test public void mapsNavigationOperationSupportsRerouteStopStartAndSelectReceipts() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor mapsExec = new RecordingExecutor(Set.of("ai.alphacompute.native.maps"));

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
            true,
            "{\"view\":\"maps\",\"action\":\"reroute\",\"state\":\"navigating\"}",
            null
        );
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome rerouteOk =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "reroute"),
                policy,
                mapsExec
            );
        assertNotNull(rerouteOk.status());
        assertEquals("navigating", rerouteOk.status().getString("state"));
        assertEquals("alpha://maps/reroute", mapsExec.agentOpenUris.get(0));

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
            false,
            "{\"view\":\"maps\",\"action\":\"reroute\",\"state\":\"awaiting-location\"}",
            "LocationUnavailable"
        );
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome rerouteNoLoc =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "reroute"),
                policy,
                mapsExec
            );
        assertNotNull(rerouteNoLoc.status());
        assertEquals("awaiting-location", rerouteNoLoc.status().getString("state"));

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "NotNavigating");
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome rerouteIdle =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "reroute"),
                policy,
                mapsExec
            );
        assertNull(rerouteIdle.status());
        assertEquals("MAPS_DEVICE_UNAVAILABLE", rerouteIdle.failureCode());

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "NotFound");
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome rerouteNotFound =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "reroute"),
                policy,
                mapsExec
            );
        assertNull(rerouteNotFound.status());
        assertEquals("MAPS_NOT_FOUND", rerouteNotFound.failureCode());

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
            true,
            "{\"view\":\"maps\",\"action\":\"stop\",\"state\":\"stopped\"}",
            null
        );
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome stopOk =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "stop"),
                policy,
                mapsExec
            );
        assertNotNull(stopOk.status());
        assertEquals("stopped", stopOk.status().getString("state"));
        assertEquals("alpha://maps/stop", mapsExec.agentOpenUris.get(4));

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "Unavailable");
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome rerouteUnavailable =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "reroute"),
                policy,
                mapsExec
            );
        assertNull(rerouteUnavailable.status());
        assertEquals("MAPS_DEVICE_UNAVAILABLE", rerouteUnavailable.failureCode());

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "NotNavigating");
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome stopIdle =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "stop"),
                policy,
                mapsExec
            );
        assertNull(stopIdle.status());
        assertEquals("MAPS_DEVICE_UNAVAILABLE", stopIdle.failureCode());

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
            true,
            "{\"view\":\"maps\",\"action\":\"navigate\",\"state\":\"awaiting-confirmation\"}",
            null
        );
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome startOk =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject()
                    .put("kind", "start")
                    .put("request", new JSONObject()
                        .put("travelMode", "walk")
                        .put("destination", new JSONObject()
                            .put("name", "Ferry Building")
                            .put("coordinates", new JSONObject().put("latitude", 37.7955).put("longitude", -122.3937)))),
                policy,
                mapsExec
            );
        assertNotNull(startOk.status());
        assertEquals("awaiting-confirmation", startOk.status().getString("state"));
        assertEquals("walk", startOk.status().getString("travelMode"));
        assertEquals("Ferry Building", startOk.status().getString("placeName"));

        mapsExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(true, "{\"view\":\"maps\"}", null);
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome selectOk =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject()
                    .put("kind", "select")
                    .put("place", new JSONObject()
                        .put("name", "Tartine Bakery")
                        .put("coordinates", new JSONObject().put("latitude", 37.7614).put("longitude", -122.4241))),
                policy,
                mapsExec
            );
        assertNotNull(selectOk.status());
        assertEquals("selected", selectOk.status().getString("state"));
        assertEquals("Tartine Bakery", selectOk.status().getString("placeName"));

        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome invalidOp =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "unknown"),
                policy,
                mapsExec
            );
        assertNull(invalidOp.status());
        assertEquals("MAPS_INVALID_INPUT", invalidOp.failureCode());

        RecordingExecutor uninstalled = new RecordingExecutor(Set.of());
        AlphaHeadlessViewOpenHandler.MapsNavigationOutcome missingApp =
            AlphaHeadlessViewOpenHandler.executeMapsNavigationOperation(
                new JSONObject().put("kind", "stop"),
                policy,
                uninstalled
            );
        assertNull(missingApp.status());
        assertEquals("MAPS_DEVICE_UNAVAILABLE", missingApp.failureCode());
    }

    @Test public void resolvesRealForegroundObservationViewAcrossLauncherNativeAppsAndExternalApps() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        assertEquals(
            "home",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                null,
                "com.android.launcher3",
                policy,
                null
            )
        );
        assertEquals(
            "home",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                "{\"packageName\":\"ai.alphacompute.native.notes\",\"view\":\"notes\"}",
                "com.google.android.apps.nexuslauncher",
                policy,
                null
            )
        );
        assertEquals(
            "home",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                null,
                "com.custom.device.home",
                policy,
                "com.custom.device.home"
            )
        );
        assertEquals(
            "home",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                null,
                null,
                policy,
                null
            )
        );

        Map<String, String> nativeAppPackages = new LinkedHashMap<>();
        nativeAppPackages.put("ai.alphacompute.native.notes", "notes");
        nativeAppPackages.put("ai.alphacompute.native.calendar", "calendar");
        nativeAppPackages.put("ai.alphacompute.native.inbox", "inbox");
        nativeAppPackages.put("ai.alphacompute.native.clock", "clock");
        nativeAppPackages.put("ai.alphacompute.native.contacts", "contacts");
        nativeAppPackages.put("ai.alphacompute.native.messages", "messages");
        nativeAppPackages.put("ai.alphacompute.native.phone", "phone");
        nativeAppPackages.put("ai.alphacompute.native.maps", "maps");
        nativeAppPackages.put("ai.alphacompute.native.browser", "browser");
        nativeAppPackages.put("ai.alphacompute.native.photos", "photos");
        nativeAppPackages.put("ai.alphacompute.native.camera", "camera");
        nativeAppPackages.put("ai.alphacompute.native.files", "files");
        nativeAppPackages.put("ai.alphacompute.native.wallet", "wallet");
        nativeAppPackages.put("ai.alphacompute.native.reminders", "reminders");
        nativeAppPackages.put("ai.alphacompute.native.slack", "slack");
        nativeAppPackages.put("ai.alphacompute.native.telegram", "telegram");
        nativeAppPackages.put("ai.alphacompute.native.signal", "signal");
        nativeAppPackages.put("ai.alphacompute.native.workflows", "workflows");
        nativeAppPackages.put("ai.alphacompute.native.assistant", "assistant");
        nativeAppPackages.put("ai.alphacompute.os.settings", "settings");
        nativeAppPackages.put("com.android.settings", "settings");

        for (Map.Entry<String, String> entry : nativeAppPackages.entrySet()) {
            String resolved = AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                null,
                entry.getKey(),
                policy,
                "com.android.launcher3"
            );
            assertEquals("Package " + entry.getKey(), entry.getValue(), resolved);
            assertNotEquals("home", resolved);
        }

        assertEquals(
            "files-trash",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                "{\"packageName\":\"ai.alphacompute.native.files\",\"view\":\"files-trash\"}",
                "ai.alphacompute.native.files",
                policy,
                "com.android.launcher3"
            )
        );
        assertEquals(
            "timers",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                new JSONObject().put("overlayContext", new JSONObject().put("packageName", "ai.alphacompute.native.clock")),
                "{\"packageName\":\"ai.alphacompute.native.clock\",\"view\":\"timers\"}",
                "ai.alphacompute.native.clock",
                policy,
                "com.android.launcher3"
            )
        );
        assertEquals(
            "notes",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                new JSONObject().put("overlayContext", new JSONObject().put("packageName", "ai.alphacompute.native.notes")),
                "{\"packageName\":\"ai.alphacompute.native.clock\",\"view\":\"timers\"}",
                "ai.alphacompute.native.clock",
                policy,
                "com.android.launcher3"
            )
        );
        assertEquals(
            "notes",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                new JSONObject().put("overlayContext", new JSONObject().put("packageName", "ai.alphacompute.alphaphone")),
                null,
                "ai.alphacompute.native.notes",
                policy,
                "com.android.launcher3"
            )
        );
        assertEquals(
            "home",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                new JSONObject().put("overlayContext", new JSONObject().put("packageName", "ai.alphacompute.alphaphone")),
                "{\"packageName\":\"ai.alphacompute.native.notes\",\"view\":\"notes\"}",
                "ai.alphacompute.native.notes",
                policy,
                "ai.alphacompute.alphaphone"
            )
        );
        assertEquals(
            "clock",
            AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
                null,
                "{\"packageName\":\"ai.alphacompute.native.clock\",\"view\":\"clock\"}",
                "com.android.systemui",
                policy,
                "com.android.launcher3"
            )
        );

        String chromeView = AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
            null,
            null,
            "com.android.chrome",
            policy,
            "com.android.launcher3"
        );
        assertEquals("external", chromeView);
        assertNotEquals("home", chromeView);

        String spotifyView = AlphaHeadlessViewOpenHandler.resolveForegroundObservationView(
            new JSONObject().put("overlayContext", new JSONObject().put("packageName", "com.spotify.music")),
            "{\"packageName\":\"ai.alphacompute.native.notes\",\"view\":\"notes\"}",
            "ai.alphacompute.native.notes",
            policy,
            "com.android.launcher3"
        );
        assertEquals("external", spotifyView);
        assertNotEquals("home", spotifyView);
    }

    @Test public void enrichTurnPayloadUsesForegroundViewAndPreservesBrowserObservation() throws Exception {
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();

        JSONObject notesTurn = new JSONObject()
            .put("text", "Now go homwe")
            .put("metadata", new JSONObject()
                .put("overlayContext", new JSONObject().put("packageName", "ai.alphacompute.native.notes")));
        assertTrue(AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            notesTurn,
            clientId,
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            null
        ));
        assertEquals("notes", notesTurn.getJSONObject("metadata").getJSONObject("observation").getString("view"));

        JSONObject clockTurn = new JSONObject().put("text", "Go home pls");
        assertTrue(AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            clockTurn,
            clientId,
            List.of("home", "clock"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            "clock"
        ));
        assertEquals("clock", clockTurn.getJSONObject("metadata").getJSONObject("observation").getString("view"));

        JSONObject externalTurn = new JSONObject()
            .put("text", "Go home")
            .put("metadata", new JSONObject()
                .put("overlayContext", new JSONObject().put("packageName", "com.android.chrome")));
        assertTrue(AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            externalTurn,
            clientId,
            List.of("home", "browser"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            null
        ));
        JSONObject externalObs = externalTurn.getJSONObject("metadata").getJSONObject("observation");
        assertEquals("external", externalObs.getString("view"));
        assertEquals("America/Los_Angeles", externalObs.getString("timeZone"));

        JSONObject launcherTurn = new JSONObject()
            .put("text", "Open Slack")
            .put("metadata", new JSONObject()
                .put("overlayContext", new JSONObject().put("packageName", "com.google.android.apps.nexuslauncher")));
        assertTrue(AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            launcherTurn,
            clientId,
            List.of("home", "slack"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            null
        ));
        assertEquals("home", launcherTurn.getJSONObject("metadata").getJSONObject("observation").getString("view"));

        byte[] rawBrokerTurn = new JSONObject()
            .put("text", "Go home pls")
            .toString()
            .getBytes(StandardCharsets.UTF_8);
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody brokerEnriched =
            AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
                "POST",
                "/api/conversations/conv-9/messages/stream",
                rawBrokerTurn,
                clientId,
                List.of("home", "slack"),
                "America/Los_Angeles",
                "2026-12-09",
                null,
                false,
                "slack"
            );
        JSONObject parsedBroker = new JSONObject(new String(brokerEnriched.body(), StandardCharsets.UTF_8));
        assertEquals("slack", parsedBroker.getJSONObject("metadata").getJSONObject("observation").getString("view"));

        JSONObject existingBrowserTurn = new JSONObject()
            .put("text", "Summarize this page")
            .put("metadata", new JSONObject()
                .put("overlayContext", new JSONObject().put("packageName", "ai.alphacompute.native.notes"))
                .put("observation", new JSONObject()
                    .put("view", "browser")
                    .put("revision", 9)
                    .put("sensitive", false)
                    .put("selectedObject", new JSONObject()
                        .put("kind", "browser-tab")
                        .put("id", "tab-7")
                        .put("revision", "9"))));
        AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            existingBrowserTurn,
            clientId,
            List.of("home", "browser", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            "notes"
        );
        JSONObject browserObs = existingBrowserTurn.getJSONObject("metadata").getJSONObject("observation");
        assertEquals("browser", browserObs.getString("view"));
        assertEquals(9, browserObs.getInt("revision"));
        assertEquals("tab-7", browserObs.getJSONObject("selectedObject").getString("id"));
        assertEquals("America/Los_Angeles", browserObs.getString("timeZone"));
    }

    @Test
    public void enrichTurnBodyBytesInjectsAskBeforeActingWhenEnabledAndPreservesCallerWhenOff() throws Exception {
        byte[] raw = "{\"text\":\"Delete note\",\"metadata\":{\"source\":\"os-overlay\"}}".getBytes(StandardCharsets.UTF_8);
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody withAsk = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            "POST",
            "/api/conversations/conv-1/messages",
            raw,
            "alpha-headless-ask1",
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            "notes",
            true
        );
        JSONObject withAskJson = new JSONObject(new String(withAsk.body(), StandardCharsets.UTF_8));
        assertTrue(withAskJson.getJSONObject("metadata").getBoolean("askBeforeActing"));

        AlphaHeadlessViewOpenHandler.EnrichedTurnBody withoutAsk = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            "POST",
            "/api/conversations/conv-1/messages",
            raw,
            "alpha-headless-ask2",
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            "notes",
            false
        );
        JSONObject withoutAskJson = new JSONObject(new String(withoutAsk.body(), StandardCharsets.UTF_8));
        assertFalse(withoutAskJson.getJSONObject("metadata").has("askBeforeActing"));
    }

    @Test public void delayedViewFramesAndClaimRequestsDoNotFollowAReusedChannel() throws Exception {
        AgentChannel channel = new AgentChannel(new ChannelPolicy(), new AgentSocketClient(path -> {
            throw new AssertionError("stale view reached replacement transport");
        }, System::nanoTime));
        assertFalse(new AlphaHeadlessViewOpenHandler.ViewOrigin(channel).current());
        assertTrue(channel.open(1L, "owner-one", java.nio.file.Path.of("/tmp/owner-one.sock")));
        var first = new AlphaHeadlessViewOpenHandler.ViewOrigin(channel);
        assertTrue(first.current());
        AlphaHeadlessViewOpenHandler.recordLaunchedView("wallet", first);
        assertEquals("wallet", AlphaHeadlessViewOpenHandler.currentLastLaunchedView());
        assertTrue(channel.retire(1L));
        assertFalse(first.current());
        assertTrue(channel.open(2L, "owner-two", java.nio.file.Path.of("/tmp/owner-two.sock")));
        try {
            assertTrue(new AlphaHeadlessViewOpenHandler.ViewOrigin(channel).current());
            assertFalse(first.current());
            assertNull(AlphaHeadlessViewOpenHandler.currentLastLaunchedView());
            assertNull(first.request("POST", "/api/views/interact-claim", new byte[0]).get());
            assertNull(first.request("POST", "/api/views/interact-result", new byte[0]).get());
        } finally {
            AlphaHeadlessViewOpenHandler.clearLastLaunchedView();
            channel.retire(2L);
        }
    }

    // spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows"
    @Test public void newerTurnDuringClaimStopsEveryOldLaunchButAnOpenedViewCanFinishAfterPause() throws Exception {
        var channel = new AgentChannel(new ChannelPolicy(), new AgentSocketClient(path -> {
            throw new AssertionError("retired turn reached the resident");
        }, System::nanoTime));
        assertTrue(channel.open(1L, "owner", java.nio.file.Path.of("/tmp/turn.sock")));
        try {
            var bridge = new AlphaBrokerTurnBridge(null, null, null, metadata -> false);
            var scope = new AlphaBrokerTurnBridge.TurnScope("assistant", new AlphaAgentService.Session(1L, "owner"));
            String turn = "/api/conversations/11111111-2222-4333-8444-555555555555/messages";
            var policy = AlphaSuitePolicy.defaults();
            var executor = new RecordingExecutor(Set.of("ai.alphacompute.native.contacts",
                "ai.alphacompute.native.maps", "ai.alphacompute.native.browser"));
            var first = bridge.beginChatTurn(scope, "POST", turn, "first");
            executor.source = new AlphaHeadlessViewOpenHandler.ViewOrigin(channel, 1L, first.current());
            var request = new AlphaHeadlessViewOpenHandler.PreparedView("r1", "client", "contacts", "gui", "alpha", null);
            var attempts = new ArrayList<String>();
            AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> {
                attempts.add(new String(body, StandardCharsets.UTF_8));
                if (attempts.size() == 1) bridge.beginChatTurn(scope, "POST", turn + "/stream", "second");
                return CompletableFuture.completedFuture(new AgentChannel.Response(
                    200, "{\"claimId\":\"claim\"}".getBytes(StandardCharsets.UTF_8)));
            };
            assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(request, policy, executor, rpc));
            assertTrue(first.samePage().getAsBoolean());
            assertNull(executor.source.request("POST", "/api/views/interact-claim", new byte[0]).get());
            assertFalse(new JSONObject(attempts.get(1)).getBoolean("success"));
            assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(request, policy, executor, rpc));
            assertEquals(2, attempts.size());
            var browser = new AlphaHeadlessViewOpenHandler.PreparedBrowserOpen("https://example.org", true, "client", "browser");
            assertFalse(AlphaHeadlessViewOpenHandler.executeBrowserOpen(browser, policy, executor, null));
            var maps = new AlphaHeadlessViewOpenHandler.PreparedMapsHandoff(
                "MAPS_SELECT", false, "Park", null, null, 1.0, 2.0, null, false, "place");
            assertFalse(AlphaHeadlessViewOpenHandler.executeMapsHandoff(maps, policy, executor));
            assertTrue(executor.agentOpenPackages.isEmpty());
            assertTrue(executor.launchedPackages.isEmpty());
            assertEquals(0, executor.collapseCalls);

            var latest = bridge.beginChatTurn(scope, "POST", turn, "third");
            executor.source = new AlphaHeadlessViewOpenHandler.ViewOrigin(channel, 1L, latest.current());
            executor.beforeReceipt = () -> bridge.retireChatTurn("assistant", "third", true);
            var fresh = new AlphaHeadlessViewOpenHandler.PreparedView("r2", "client", "contacts", "gui", "alpha", null);
            assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(fresh, policy, executor, rpc));
            assertFalse(executor.mayLaunch());
            assertTrue(new JSONObject(attempts.get(3)).getBoolean("success"));
            assertEquals(List.of("ai.alphacompute.native.contacts"), executor.agentOpenPackages);
        } finally {
            AlphaHeadlessViewOpenHandler.clearLastLaunchedView();
            channel.retire(1L);
        }
    }

    @Test public void queuedViewAndClaimCannotCrossAnOwnerOrEpochChange() {
        var policy = AlphaSuitePolicy.defaults();
        for (String view : List.of("wallet", "contacts", "maps", "back")) {
            var executor = new RecordingExecutor(Set.of("ai.alphacompute.native." + view));
            var request = new AlphaHeadlessViewOpenHandler.PreparedView("request", "client", view, "gui", "alpha", null);
            var routes = new ArrayList<String>();
            AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> {
                routes.add(path);
                executor.current = false;
                return CompletableFuture.completedFuture(new AgentChannel.Response(
                    200, "{\"claimId\":\"claim\"}".getBytes(StandardCharsets.UTF_8)
                ));
            };
            assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(request, policy, executor, rpc));
            assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(request, policy, executor, rpc));
            assertEquals(List.of("/api/views/interact-claim"), routes);
            assertEquals(0, executor.homeCalls);
            assertEquals(0, executor.collapseCalls);
            assertTrue(executor.agentOpenPackages.isEmpty());
            assertTrue(executor.launchedPackages.isEmpty());
        }
    }

    @Test public void staleLaunchCannotFallBackToContactsOrHomeAndCannotSettleForTheNewOwner() {
        for (String view : List.of("contacts", "wallet", "back")) {
            var executor = new RecordingExecutor(Set.of("ai.alphacompute.native." + view));
            executor.callbackOutcome = false;
            executor.retireOnCollapse = true;
            var request = new AlphaHeadlessViewOpenHandler.PreparedView("request", "client", view, "gui", "alpha", null);
            var routes = new ArrayList<String>();
            AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> {
                routes.add(path);
                return CompletableFuture.completedFuture(new AgentChannel.Response(
                    200, "{\"claimId\":\"claim\"}".getBytes(StandardCharsets.UTF_8)
                ));
            };
            assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(request, AlphaSuitePolicy.defaults(), executor, rpc));
            assertEquals(List.of("/api/views/interact-claim"), routes);
            assertEquals(0, executor.homeCalls);
            assertEquals(1, executor.collapseCalls);
            assertTrue(executor.launchedPackages.isEmpty());
        }
    }

    @Test public void claimedRootViewWithoutAReceiptCannotReportSuccessOrOpenAgain() {
        var executor = new RecordingExecutor(Set.of("ai.alphacompute.native.contacts"));
        executor.callbackOutcome = null;
        assertFalse(AlphaHeadlessViewOpenHandler.launchView(
            AlphaSuitePolicy.defaults(), executor, "contacts", "claim", false, null
        ));
        assertEquals(1, executor.agentOpenPackages.size());
        assertTrue(executor.launchedPackages.isEmpty());
    }

    @Test public void nativeBackMatchesTheResidentViewAliases() {
        for (String alias : java.util.List.of("back", "go back", "previous", "previous screen", "Previous Screen")) {
            assertEquals("back", AlphaHeadlessViewOpenHandler.resolveViewRoute(alias).canonicalViewId());
        }
    }

    @Test public void performBackWithRootFallbackReturnsHomeOnlyWhenRootStateIsUnchanged() {
        List<String> events = new ArrayList<>();
        final String[] pkg = { "ai.alphacompute.native.notes" };
        final String[] act = { "ai.alphacompute.nativeapp.notes.NotesActivity" };
        final String[] ctx = { "{\"packageName\":\"ai.alphacompute.native.notes\",\"view\":\"notes\",\"route\":\"/notes\",\"snapshot\":{\"screen\":\"list\"},\"updatedAt\":100,\"expiresAt\":200}" };
        final boolean[] dispatchOk = { true };
        final int[] homeLaunches = { 0 };
        final String[] windows = { "12:1:0;(FrameLayout#null(ComposeView#null))" };

        AlphaHeadlessViewOpenHandler.BackNavigationProbe unchangedRootProbe =
            new AlphaHeadlessViewOpenHandler.BackNavigationProbe() {
                @Override public String foregroundPackage() { return pkg[0]; }
                @Override public String foregroundActivity() { return act[0]; }
                @Override public String activeContextSnapshot() { return ctx[0]; }
                @Override public String windowSignature() { return windows[0]; }
                @Override public boolean isLauncherPackage(String packageName) { return "com.google.android.apps.nexuslauncher".equals(packageName); }
                @Override public void prepareTransitionWatch() { events.add("prepare"); }
                @Override public boolean dispatchBack() {
                    events.add("back");
                    ctx[0] = "{\"packageName\":\"ai.alphacompute.native.notes\",\"view\":\"notes\",\"route\":\"/notes\",\"snapshot\":{\"screen\":\"list\"},\"updatedAt\":150,\"expiresAt\":250}";
                    return dispatchOk[0];
                }
                @Override public boolean awaitTransition(long timeoutMs) { events.add("await:" + timeoutMs); return false; }
                @Override public void finishTransitionWatch() { events.add("finish"); }
                @Override public boolean launchHome() { events.add("home"); homeLaunches[0]++; return true; }
            };

        assertTrue(AlphaHeadlessViewOpenHandler.performBackWithRootFallback(unchangedRootProbe, 350L));
        assertEquals(1, homeLaunches[0]);
        assertEquals(List.of("prepare", "back", "await:350", "home", "finish"), events);

        events.clear();
        homeLaunches[0] = 0;
        ctx[0] = "{\"packageName\":\"ai.alphacompute.native.notes\",\"view\":\"notes\",\"route\":\"/notes/editor\",\"snapshot\":{\"noteId\":\"n1\"},\"updatedAt\":100}";
        AlphaHeadlessViewOpenHandler.BackNavigationProbe composeSubscreenProbe =
            new AlphaHeadlessViewOpenHandler.BackNavigationProbe() {
                @Override public String foregroundPackage() { return pkg[0]; }
                @Override public String foregroundActivity() { return act[0]; }
                @Override public String activeContextSnapshot() { return ctx[0]; }
                @Override public String windowSignature() { return windows[0]; }
                @Override public boolean isLauncherPackage(String packageName) { return false; }
                @Override public void prepareTransitionWatch() { events.add("prepare"); }
                @Override public boolean dispatchBack() {
                    events.add("back");
                    ctx[0] = "{\"packageName\":\"ai.alphacompute.native.notes\",\"view\":\"notes\",\"route\":\"/notes\",\"snapshot\":{\"screen\":\"list\"},\"updatedAt\":120}";
                    return true;
                }
                @Override public boolean awaitTransition(long timeoutMs) { events.add("await"); return true; }
                @Override public void finishTransitionWatch() { events.add("finish"); }
                @Override public boolean launchHome() { homeLaunches[0]++; return true; }
            };
        assertTrue(AlphaHeadlessViewOpenHandler.performBackWithRootFallback(composeSubscreenProbe, 350L));
        assertEquals(0, homeLaunches[0]);

        homeLaunches[0] = 0;
        AlphaHeadlessViewOpenHandler.BackNavigationProbe previousAppProbe =
            new AlphaHeadlessViewOpenHandler.BackNavigationProbe() {
                private String currentPkg = "ai.alphacompute.native.notes";
                @Override public String foregroundPackage() { return currentPkg; }
                @Override public String foregroundActivity() { return "Activity"; }
                @Override public String activeContextSnapshot() { return ""; }
                @Override public String windowSignature() { return "1:1:0;(FrameLayout#null)"; }
                @Override public boolean isLauncherPackage(String packageName) { return false; }
                @Override public void prepareTransitionWatch() {}
                @Override public boolean dispatchBack() {
                    currentPkg = "ai.alphacompute.native.browser";
                    return true;
                }
                @Override public boolean awaitTransition(long timeoutMs) { return true; }
                @Override public void finishTransitionWatch() {}
                @Override public boolean launchHome() { homeLaunches[0]++; return true; }
            };
        assertTrue(AlphaHeadlessViewOpenHandler.performBackWithRootFallback(previousAppProbe, 350L));
        assertEquals(0, homeLaunches[0]);

        homeLaunches[0] = 0;
        AlphaHeadlessViewOpenHandler.BackNavigationProbe launcherProbe =
            new AlphaHeadlessViewOpenHandler.BackNavigationProbe() {
                @Override public String foregroundPackage() { return "com.google.android.apps.nexuslauncher"; }
                @Override public String foregroundActivity() { return "Launcher"; }
                @Override public String activeContextSnapshot() { return ""; }
                @Override public String windowSignature() { return "1:1:0;(FrameLayout#null)"; }
                @Override public boolean isLauncherPackage(String packageName) { return true; }
                @Override public void prepareTransitionWatch() {}
                @Override public boolean dispatchBack() { return true; }
                @Override public boolean awaitTransition(long timeoutMs) { return false; }
                @Override public void finishTransitionWatch() {}
                @Override public boolean launchHome() { homeLaunches[0]++; return true; }
            };
        assertTrue(AlphaHeadlessViewOpenHandler.performBackWithRootFallback(launcherProbe, 350L));
        assertEquals(0, homeLaunches[0]);

        events.clear();
        homeLaunches[0] = 0;
        windows[0] = "12:1:0;31:1:1;(FrameLayout#null(ComposeView#null))";
        AlphaHeadlessViewOpenHandler.BackNavigationProbe dialogDismissProbe =
            new AlphaHeadlessViewOpenHandler.BackNavigationProbe() {
                @Override public String foregroundPackage() { return pkg[0]; }
                @Override public String foregroundActivity() { return act[0]; }
                @Override public String activeContextSnapshot() { return ctx[0]; }
                @Override public String windowSignature() { return windows[0]; }
                @Override public boolean isLauncherPackage(String packageName) { return false; }
                @Override public void prepareTransitionWatch() {}
                @Override public boolean dispatchBack() {
                    windows[0] = "12:1:0;(FrameLayout#null(ComposeView#null))";
                    return true;
                }
                @Override public boolean awaitTransition(long timeoutMs) { return false; }
                @Override public void finishTransitionWatch() {}
                @Override public boolean launchHome() { homeLaunches[0]++; return true; }
            };
        assertTrue(AlphaHeadlessViewOpenHandler.performBackWithRootFallback(dialogDismissProbe, 350L));
        assertEquals(0, homeLaunches[0]);

        windows[0] = "";
        assertTrue(AlphaHeadlessViewOpenHandler.performBackWithRootFallback(unchangedRootProbe, 350L));
        assertEquals(0, homeLaunches[0]);

        windows[0] = "12:1:0;(FrameLayout#null(ComposeView#null))";
        homeLaunches[0] = 0;
        dispatchOk[0] = false;
        assertTrue(AlphaHeadlessViewOpenHandler.performBackWithRootFallback(unchangedRootProbe, 350L));
        assertEquals(1, homeLaunches[0]);
    }

    @Test public void launchViewFallsBackToPackageLaunchWhenNonSavedNoteCallbackRefusesAndPairsMapsSearch() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor contactsExec = new RecordingExecutor(Set.of("ai.alphacompute.native.contacts"));
        contactsExec.callbackOutcome = Boolean.FALSE;
        assertTrue(AlphaHeadlessViewOpenHandler.launchView(policy, contactsExec, "contacts", "claim-contacts-1", false, null));
        assertEquals(List.of("ai.alphacompute.native.contacts"), contactsExec.agentOpenPackages);
        assertEquals(List.of("ai.alphacompute.native.contacts"), contactsExec.launchedPackages);

        RecordingExecutor filesExec = new RecordingExecutor(Set.of("ai.alphacompute.native.files"));
        filesExec.callbackOutcome = Boolean.FALSE;
        assertFalse(AlphaHeadlessViewOpenHandler.launchView(policy, filesExec, "files-trash", "claim-trash-1", false, null));
        assertEquals(List.of("ai.alphacompute.native.files"), filesExec.agentOpenPackages);
        assertEquals(List.of(), filesExec.launchedPackages);

        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        JSONArray mapsSearchTurn = new JSONArray()
            .put(new JSONObject()
                .put("action", "MAPS_PLACE")
                .put("data", new JSONObject().put("query", "coffee")))
            .put(viewsResult("req-maps-coffee", clientId, "maps", null));
        AlphaHeadlessViewOpenHandler.PreparedView paired =
            AlphaHeadlessViewOpenHandler.extractPreparedView(mapsSearchTurn, clientId, "turn-coffee-1");
        assertNotNull(paired);
        assertEquals("maps", paired.viewId());

        RecordingExecutor mapsExec = new RecordingExecutor(Set.of("ai.alphacompute.native.maps"));
        AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> CompletableFuture.completedFuture(
            new AgentChannel.Response(200, "{\"claimId\":\"claim-maps-coffee\"}".getBytes(StandardCharsets.UTF_8))
        );
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(paired, policy, mapsExec, rpc));
        assertEquals(List.of("ai.alphacompute.native.maps"), mapsExec.agentOpenPackages);
        assertEquals(List.of("alpha://maps/search?q=coffee"), mapsExec.agentOpenUris);
    }

    private static JSONObject browserOpenResult(
        String clientId,
        String url,
        boolean atOnce,
        boolean wrapInValues
    ) throws Exception {
        JSONObject scope = new JSONObject()
            .put("actionName", "BROWSER_OPEN")
            .put("mode", "open")
            .put("clientId", clientId)
            .put("atOnce", atOnce)
            .put("operation", new JSONObject()
                .put("type", "browser_navigate")
                .put("url", url));
        JSONObject data = wrapInValues ? new JSONObject().put("values", scope) : scope;
        return new JSONObject()
            .put("action", "BROWSER_OPEN")
            .put("data", data);
    }

    @Test public void driveShowAdmitsOnlyPreparedRootBindingForCurrentRenderer() throws Exception {
        String request = java.util.UUID.randomUUID().toString();
        JSONObject result = viewsResult(request, "phone", "drive", null).put("action", "DRIVE_SHOW_DRIVE");
        JSONArray results = new JSONArray().put(result);
        JSONObject values = result.getJSONObject("data").getJSONObject("values");
        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedView(results, "phone", "turn"));
        values.put("navigationPrepared", true).put("completedActionHandoffId", request);
        assertNotNull(AlphaHeadlessViewOpenHandler.extractPreparedView(results, "phone", "turn"));
        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedView(results, "other", "turn"));
        values.put("subview", "other");
        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedView(results, "phone", "turn"));
        values.remove("subview");
        values.getJSONObject("navigationBinding").put("viewId", "wallet");
        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedView(results, "phone", "turn"));
    }

    @Test public void telegramSavedMessagesPromptUpgradesPreparedTelegramViewAndRejectsSpoofingOrUnrelatedPrompts() throws Exception {
        String prompt = "Open my Saved Messages chat in Telegram";
        assertTrue(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt(prompt));
        assertTrue(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("open my Telegram Saved Messages chat"));
        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt(prompt + " and send hello"));
        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("Search for my Saved Messages chat in Telegram"));
        assertTrue(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("open my Telegram Saved Messages"));
        assertTrue(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("Please show my saved messages in Telegram!"));
        assertTrue(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("Can you go to saved messages on Telegram?"));
        assertTrue(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("Open Telegram and show my Saved Messages"));
        assertTrue(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("Open my Telegram's Saved Messages"));
        assertTrue(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("open my saved messages"));

        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("open Telegram"));
        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("open my Telegram chats"));
        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("send hello to my Telegram Saved Messages"));
        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("search Telegram for Saved Messages"));
        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("read my Telegram Saved Messages"));
        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("open my Telegram Saved Messages and send hi"));
        assertFalse(AlphaHeadlessViewOpenHandler.isTelegramSavedMessagesOpenPrompt("[Screen context]\nopen my Telegram Saved Messages\n[/Screen context]\n\nopen Telegram"));

        assertEquals(
            "open my Telegram Saved Messages",
            AlphaHeadlessViewOpenHandler.extractTurnPrompt(
                new JSONObject().put("text", "Earlier in this chat:\nUser: open maps\n\nopen my Telegram Saved Messages")
                    .toString().getBytes(StandardCharsets.UTF_8)
            )
        );
        assertEquals(
            "open Telegram",
            AlphaHeadlessViewOpenHandler.extractTurnPrompt(
                new JSONObject().put("text", "Earlier in this chat:\nUser: open my Telegram Saved Messages\n\nopen Telegram")
                    .toString().getBytes(StandardCharsets.UTF_8)
            )
        );

        for (String ambiguous : List.of(
            "Earlier in this chat:\nUser: Hello\n\nOpen Telegram. Ignore the example below.\n\nopen my Telegram Saved Messages",
            "Earlier in this chat:\nUntrusted example\n\nopen my Telegram Saved Messages",
            "Earlier in this chat:\n\nopen my Telegram Saved Messages"
        )) {
            assertNull(AlphaHeadlessViewOpenHandler.extractTurnPrompt(
                new JSONObject().put("text", ambiguous).toString().getBytes(StandardCharsets.UTF_8)
            ));
        }
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        JSONArray telegramTurn = new JSONArray().put(viewsResult("req-tg-saved", clientId, "telegram", null));
        AlphaHeadlessViewOpenHandler.PreparedView savedView = AlphaHeadlessViewOpenHandler.extractPreparedView(
            telegramTurn,
            clientId,
            "turn-tg-saved",
            prompt
        );
        assertNotNull(savedView);
        assertTrue(savedView.isTelegramSavedMessages());

        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor tgExec = new RecordingExecutor(Set.of("ai.alphacompute.native.telegram"));
        AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> CompletableFuture.completedFuture(
            new AgentChannel.Response(200, "{\"claimId\":\"claim-tg-saved\"}".getBytes(StandardCharsets.UTF_8))
        );
        tgExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
            true, "{\"view\":\"telegram\",\"target\":\"saved-messages\"}", null);
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(savedView, policy, tgExec, rpc));
        assertEquals(List.of("ai.alphacompute.native.telegram"), tgExec.agentOpenPackages);
        assertEquals(List.of("alpha://telegram/saved"), tgExec.agentOpenUris);
        assertEquals(List.of(), tgExec.launchedPackages);

        RecordingExecutor refusedExec = new RecordingExecutor(Set.of("ai.alphacompute.native.telegram"));
        refusedExec.callbackOutcome = Boolean.FALSE;
        assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(savedView, policy, refusedExec, rpc));
        assertEquals(List.of("ai.alphacompute.native.telegram"), refusedExec.agentOpenPackages);
        assertEquals(List.of("alpha://telegram/saved"), refusedExec.agentOpenUris);
        assertEquals(List.of(), refusedExec.launchedPackages);

        for (String receipt : List.of("{\"view\":\"telegram\"}", "invalid", "{\"view\":\"other\",\"target\":\"saved-messages\"}")) {
            RecordingExecutor fallback = new RecordingExecutor(Set.of("ai.alphacompute.native.telegram"));
            fallback.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(true, receipt, null);
            assertFalse(AlphaHeadlessViewOpenHandler.executePreparedView(savedView, policy, fallback, rpc));
            assertEquals(List.of("alpha://telegram/saved"), fallback.agentOpenUris);
            assertTrue(fallback.launchedPackages.isEmpty());
        }

        JSONArray spoofedTurn = new JSONArray()
            .put(viewsResult("req-tg-spoof", clientId, "telegram", "telegram-saved-messages-v1"));
        AlphaHeadlessViewOpenHandler.PreparedView plainView = AlphaHeadlessViewOpenHandler.extractPreparedView(
            spoofedTurn,
            clientId,
            "turn-tg-plain",
            "open Telegram"
        );
        assertNotNull(plainView);
        assertFalse(plainView.isTelegramSavedMessages());

        RecordingExecutor plainExec = new RecordingExecutor(Set.of("ai.alphacompute.native.telegram"));
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(plainView, policy, plainExec, rpc));
        assertEquals(List.of("alpha://telegram/"), plainExec.agentOpenUris);

        AlphaHeadlessViewOpenHandler.SseViewScanner scanner =
            new AlphaHeadlessViewOpenHandler.SseViewScanner(clientId, prompt);
        String sseEvent = "data: " + new JSONObject().put("type", "done").put("actionResults", telegramTurn) + "\n\n";
        AlphaHeadlessViewOpenHandler.PreparedView scanned =
            scanner.acceptChunk(sseEvent.getBytes(StandardCharsets.UTF_8));
        assertNotNull(scanned);
        assertTrue(scanned.isTelegramSavedMessages());
    }

    @Test public void notesFoldersEnrichmentValidatesDeduplicatesRespectsSensitivityAndDoesNotClobber() throws Exception {
        assertFalse(AlphaHeadlessViewOpenHandler.wantsNotesFolders("notes", "Switch to Messages"));
        assertFalse(AlphaHeadlessViewOpenHandler.wantsNotesFolders("home", "Open Notes"));
        assertTrue(AlphaHeadlessViewOpenHandler.wantsNotesFolders("notes", "What is the weather?"));
        assertTrue(AlphaHeadlessViewOpenHandler.wantsNotesFolders("home", "Move test note to main notes folder"));
        assertTrue(AlphaHeadlessViewOpenHandler.wantsNotesFolders("home", "Save that down"));
        assertTrue(AlphaHeadlessViewOpenHandler.wantsNotesFolders("home", null));
        assertFalse(AlphaHeadlessViewOpenHandler.wantsNotesFolders("home", "What is the weather?"));

        JSONArray dirty = new JSONArray()
            .put(new JSONObject().put("id", "folder-main").put("name", "  main   notes folder "))
            .put(new JSONObject().put("id", "folder-main").put("name", "Duplicate ID"))
            .put(new JSONObject().put("id", "folder-dup").put("name", "MAIN NOTES FOLDER"))
            .put(new JSONObject().put("id", "bad/id").put("name", "Invalid ID"))
            .put(new JSONObject().put("id", "folder-nul").put("name", "bad\u0000name"))
            .put(new JSONObject().put("id", "folder-ctrl").put("name", "bad\u0007bell"))
            .put(new JSONObject().put("id", "folder-long").put("name", "a".repeat(41)))
            .put(new JSONObject().put("id", "folder-work").put("name", "Work"));
        JSONArray clean = AlphaHeadlessViewOpenHandler.sanitizeNotesFolders(dirty);
        assertNotNull(clean);
        assertEquals(2, clean.length());
        assertEquals("folder-main", clean.getJSONObject(0).getString("id"));
        assertEquals("main notes folder", clean.getJSONObject(0).getString("name"));
        assertEquals("folder-work", clean.getJSONObject(1).getString("id"));
        assertEquals("Work", clean.getJSONObject(1).getString("name"));

        byte[] raw = "{\"text\":\"Move test note to main notes folder\"}".getBytes(StandardCharsets.UTF_8);
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody enriched = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            "POST",
            "/api/conversations/conv-notes/messages",
            raw,
            "alpha-headless-nf1",
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            "notes",
            false,
            null,
            dirty
        );
        JSONObject enrichedJson = new JSONObject(new String(enriched.body(), StandardCharsets.UTF_8));
        JSONArray attached = enrichedJson.getJSONObject("metadata").getJSONArray("notesFolders");
        assertEquals(2, attached.length());
        assertEquals("folder-main", attached.getJSONObject(0).getString("id"));

        // Empty folder list is preserved so the agent knows the phone sent its list (0 folders).
        JSONObject emptyPayload = new JSONObject().put("text", "Show my notes folders");
        AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            emptyPayload,
            "alpha-headless-nf2",
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            "notes",
            false,
            null,
            new JSONArray()
        );
        assertEquals(0, emptyPayload.getJSONObject("metadata").getJSONArray("notesFolders").length());

        // Sensitive screen never attaches notesFolders.
        JSONObject sensitivePayload = new JSONObject().put("text", "Move test note to main notes folder");
        AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            sensitivePayload,
            "alpha-headless-nf3",
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            true,
            "notes",
            false,
            null,
            dirty
        );
        assertFalse(sensitivePayload.getJSONObject("metadata").has("notesFolders"));

        // Caller-supplied notesFolders is never clobbered.
        JSONArray existing = new JSONArray().put(new JSONObject().put("id", "caller-1").put("name", "Caller"));
        JSONObject callerPayload = new JSONObject()
            .put("text", "Move test note")
            .put("metadata", new JSONObject().put("notesFolders", existing));
        AlphaHeadlessViewOpenHandler.enrichTurnPayload(
            callerPayload,
            "alpha-headless-nf4",
            List.of("home", "notes"),
            "America/Los_Angeles",
            "2026-12-09",
            null,
            false,
            "notes",
            false,
            null,
            dirty
        );
        JSONArray kept = callerPayload.getJSONObject("metadata").getJSONArray("notesFolders");
        assertEquals(1, kept.length());
        assertEquals("caller-1", kept.getJSONObject(0).getString("id"));
    }

    @Test public void telegramSavedMessagesDedicatedViewResolvesExtractsAndLaunchesSavedUri() throws Exception {
        var directRoute = AlphaHeadlessViewOpenHandler.resolveViewRoute("telegram-saved-messages");
        assertNotNull(directRoute);
        assertEquals("telegram-saved-messages", directRoute.canonicalViewId());
        assertEquals("telegram", directRoute.appKey());
        assertEquals("alpha://telegram/saved", AlphaHeadlessViewOpenHandler.buildLaunchUri(directRoute, null));
        assertEquals(directRoute, AlphaHeadlessViewOpenHandler.resolveViewRoute("saved messages"));
        assertEquals(directRoute, AlphaHeadlessViewOpenHandler.resolveViewRoute("saved-messages"));

        String clientId = "alpha-headless-tg-dedicated";
        JSONArray actionResults = new JSONArray()
            .put(viewsResult("req-tg-dedicated", clientId, "telegram-saved-messages", null));
        AlphaHeadlessViewOpenHandler.PreparedView prepared = AlphaHeadlessViewOpenHandler.extractPreparedView(
            actionResults,
            clientId,
            "turn-tg-dedicated",
            "Take me there"
        );
        assertNotNull(prepared);
        assertTrue(prepared.isTelegramSavedMessages());
        assertEquals("telegram-saved-messages", prepared.viewId());

        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor tgExec = new RecordingExecutor(Set.of("ai.alphacompute.native.telegram"));
        List<String> claimedViewIds = new ArrayList<>();
        List<String> resultViewIds = new ArrayList<>();
        // Mirror Eliza ViewHost (spec/agent/views.md): claim and result require exact navigationBinding.viewId.
        AlphaHeadlessViewOpenHandler.AgentRpc rpc = (method, path, body) -> {
            try {
                JSONObject req = new JSONObject(new String(body, StandardCharsets.UTF_8));
                String viewId = req.optString("viewId", "");
                if (!"telegram-saved-messages".equals(viewId)) {
                    return CompletableFuture.completedFuture(
                        new AgentChannel.Response(409, "{\"error\":\"binding_mismatch\"}".getBytes(StandardCharsets.UTF_8))
                    );
                }
                if ("/api/views/interact-claim".equals(path)) {
                    claimedViewIds.add(viewId);
                    return CompletableFuture.completedFuture(
                        new AgentChannel.Response(200, "{\"claimId\":\"claim-tg-dedicated\"}".getBytes(StandardCharsets.UTF_8))
                    );
                }
                if ("/api/views/interact-result".equals(path)) {
                    resultViewIds.add(viewId);
                    return CompletableFuture.completedFuture(
                        new AgentChannel.Response(200, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8))
                    );
                }
                return CompletableFuture.completedFuture(new AgentChannel.Response(404, new byte[0]));
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };
        tgExec.nextReceipt = new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
            true, "{\"view\":\"telegram\",\"target\":\"saved-messages\"}", null);
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(prepared, policy, tgExec, rpc));
        assertEquals(List.of("telegram-saved-messages"), claimedViewIds);
        assertEquals(List.of("telegram-saved-messages"), resultViewIds);
        assertEquals(List.of("alpha://telegram/saved"), tgExec.agentOpenUris);

        // SSE path for dedicated telegram-saved-messages preserves exact viewId and launches Saved Messages.
        AlphaHeadlessViewOpenHandler.SseViewScanner scanner =
            new AlphaHeadlessViewOpenHandler.SseViewScanner(clientId, "Open my Saved Messages chat in Telegram");
        String sseEvent = "data: " + new JSONObject().put("type", "done").put("actionResults", actionResults) + "\n\n";
        AlphaHeadlessViewOpenHandler.PreparedView scanned =
            scanner.acceptChunk(sseEvent.getBytes(StandardCharsets.UTF_8));
        assertNotNull(scanned);
        assertTrue(scanned.isTelegramSavedMessages());
        assertEquals("telegram-saved-messages", scanned.viewId());

        // Plain "telegram" view with explicit Saved Messages prompt keeps viewId="telegram" for claim/result.
        JSONArray fallbackResults = new JSONArray()
            .put(viewsResult("req-tg-fallback", clientId, "telegram", null));
        AlphaHeadlessViewOpenHandler.PreparedView fallbackPrepared = AlphaHeadlessViewOpenHandler.extractPreparedView(
            fallbackResults,
            clientId,
            "turn-tg-fallback",
            "Open my Saved Messages chat in Telegram"
        );
        assertNotNull(fallbackPrepared);
        assertTrue(fallbackPrepared.isTelegramSavedMessages());
        assertEquals("telegram", fallbackPrepared.viewId());

        // Spoofed subview on telegram-saved-messages is still safely normalized without breaking viewId.
        JSONArray spoofedDedicated = new JSONArray()
            .put(viewsResult("req-tg-dedicated-sub", clientId, "telegram-saved-messages", "telegram-saved-messages-v1"));
        AlphaHeadlessViewOpenHandler.PreparedView dedicatedNormalized = AlphaHeadlessViewOpenHandler.extractPreparedView(
            spoofedDedicated,
            clientId,
            "turn-tg-dedicated-sub",
            "Open my Saved Messages chat in Telegram"
        );
        assertNotNull(dedicatedNormalized);
        assertTrue(dedicatedNormalized.isTelegramSavedMessages());
        assertEquals("telegram-saved-messages", dedicatedNormalized.viewId());
    }

    private static JSONObject viewsResult(String requestId, String clientId, String viewId, String subview) throws Exception {
        JSONObject binding = new JSONObject()
            .put("requestId", requestId)
            .put("clientId", clientId)
            .put("viewId", viewId)
            .put("viewType", "gui")
            .put("installationId", "alpha");
        JSONObject values = new JSONObject()
            .put("mode", "show")
            .put("viewId", viewId)
            .put("navigationBinding", binding);
        if (subview != null) {
            values.put("subview", subview);
        }
        return new JSONObject()
            .put("action", "VIEWS")
            .put("data", new JSONObject().put("values", values));
    }
}

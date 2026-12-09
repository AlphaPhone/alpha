package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.headless.AlphaHeadlessLocationProvider;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
        final List<String> launchedPackages = new ArrayList<>();
        final List<AlphaHeadlessViewOpenHandler.LauncherAppEntry> launcherApps;
        boolean allowAgentOpen = true;
        Boolean callbackOutcome = Boolean.TRUE;
        boolean allowSettingsRoute = true;
        boolean allowLaunchPackage = true;
        boolean allowHome = true;
        boolean allowBack = true;
        int homeCalls;
        int backCalls;
        int collapseCalls;

        RecordingExecutor(Set<String> installedSigned) {
            this(installedSigned, List.of());
        }

        RecordingExecutor(
            Set<String> installedSigned,
            List<AlphaHeadlessViewOpenHandler.LauncherAppEntry> launcherApps
        ) {
            this.installedSigned = installedSigned;
            this.launcherApps = launcherApps;
        }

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
                onCallbackResult.accept(callbackOutcome);
            }
            return true;
        }

        @Override public boolean launchSettingsRoute(String packageName, String route) {
            if (!allowSettingsRoute) return false;
            settingsRoutes.add(packageName + ":" + route);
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

        @Override public boolean performBack() {
            backCalls++;
            return allowBack;
        }

        @Override public void collapseOverlay() {
            collapseCalls++;
        }

        @Override public List<AlphaHeadlessViewOpenHandler.LauncherAppEntry> queryLauncherApps() {
            return launcherApps;
        }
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
        assertEquals(List.of("home", "slack", "clock", "world", "alarms", "timers", "stopwatch"), subset);

        List<String> empty = AlphaHeadlessViewOpenHandler.computeAvailableUiViews(policy, pkg -> false);
        assertEquals(List.of("home"), empty);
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

    @Test public void handlesDirectBackCloseAppAndThirdPartyLaunchesCleanly() {
        List<AlphaHeadlessViewOpenHandler.LauncherAppEntry> apps = List.of(
            new AlphaHeadlessViewOpenHandler.LauncherAppEntry("com.spotify.music", "Spotify"),
            new AlphaHeadlessViewOpenHandler.LauncherAppEntry("org.mozilla.firefox", "Firefox"),
            new AlphaHeadlessViewOpenHandler.LauncherAppEntry("com.google.android.youtube", "YouTube"),
            new AlphaHeadlessViewOpenHandler.LauncherAppEntry("com.example.music.a", "Alpha Music"),
            new AlphaHeadlessViewOpenHandler.LauncherAppEntry("com.example.music.b", "Beta Music"),
            new AlphaHeadlessViewOpenHandler.LauncherAppEntry("ai.alphacompute.native.slack", "Slack")
        );
        RecordingExecutor executor = new RecordingExecutor(Set.of(), apps);

        assertEquals("Went back.", AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("go back", executor));
        assertEquals(1, executor.backCalls);
        assertEquals(1, executor.collapseCalls);

        executor.allowBack = false;
        String noA11y = AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("please go back", executor);
        assertNotNull(noA11y);
        assertTrue(noA11y.contains("Alpha Accessibility"));

        assertEquals(
            "Closed the app and returned Home.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("close this app", executor)
        );
        assertEquals(1, executor.homeCalls);

        assertEquals(
            "Opening Spotify.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Spotify", executor)
        );
        assertEquals(List.of("com.spotify.music"), executor.launchedPackages);

        assertEquals(
            "Opening YouTube.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("launch YouTube app", executor)
        );
        assertEquals(List.of("com.spotify.music", "com.google.android.youtube"), executor.launchedPackages);

        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Slack", executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Timers", executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Settings", executor));
        assertEquals(
            "Returning Home.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Go home", executor)
        );
        assertEquals(2, executor.homeCalls);
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Firefox and search news", executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Music", executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open NonExistentApp", executor));
    }

    @Test public void fastPathOpensStandaloneAlphaAppsWithoutWaitingOnCallbackAndSkipsCompoundPrompts() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        RecordingExecutor executor = new RecordingExecutor(Set.of(
            "ai.alphacompute.native.slack",
            "ai.alphacompute.native.inbox",
            "ai.alphacompute.native.calendar",
            "ai.alphacompute.native.notes",
            "ai.alphacompute.native.maps",
            "ai.alphacompute.native.clock",
            "ai.alphacompute.os.settings"
        ));
        executor.callbackOutcome = null;

        assertEquals(
            "Opening Slack.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Slack", policy, executor)
        );
        assertEquals(
            "Opening Inbox.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Email", policy, executor)
        );
        assertEquals(
            "Opening Timers.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("please open timers", policy, executor)
        );
        assertEquals(
            "Opening Calendar.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("launch Alpha Calendar app", policy, executor)
        );
        assertEquals(
            "Opening Notes.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("open notes.", policy, executor)
        );
        assertEquals(
            "Opening Maps.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Maps", policy, executor)
        );
        assertEquals(
            "Opening AI Settings.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open AI settings", policy, executor)
        );
        assertEquals(
            "Opening Sandboxed Google Play.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open App Store", policy, executor)
        );
        assertEquals(
            "Opening Sandboxed Google Play.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Play Store", policy, executor)
        );
        assertEquals(
            "Opening Password Vault.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Passwords", policy, executor)
        );
        assertEquals(
            "Opening Provider Keys.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Provider Keys", policy, executor)
        );
        assertEquals(
            "Opening Linux Terminal.",
            AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Linux Terminal", policy, executor)
        );

        assertEquals(
            List.of(
                "ai.alphacompute.native.slack",
                "ai.alphacompute.native.inbox",
                "ai.alphacompute.native.clock",
                "ai.alphacompute.native.calendar",
                "ai.alphacompute.native.notes",
                "ai.alphacompute.native.maps"
            ),
            executor.agentOpenPackages
        );
        assertEquals(
            List.of(
                "alpha://slack/",
                "alpha://inbox/",
                "alpha://clock/timers",
                "alpha://calendar/",
                "alpha://notes/",
                "alpha://maps/"
            ),
            executor.agentOpenUris
        );
        assertEquals(List.of(false, false, false, false, false, false), executor.agentOpenHadCallback);
        assertEquals(
            List.of(
                "ai.alphacompute.os.settings:local-ai",
                "ai.alphacompute.os.settings:sandboxed-play",
                "ai.alphacompute.os.settings:sandboxed-play",
                "ai.alphacompute.os.settings:passwords",
                "ai.alphacompute.os.settings:provider-keys",
                "ai.alphacompute.os.settings:linux-terminal"
            ),
            executor.settingsRoutes
        );
        assertEquals(12, executor.collapseCalls);

        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Email and reply to Bob", policy, executor));

        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Slack and check #general", policy, executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Slack to send a message", policy, executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Maps for coffee nearby", policy, executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open Notes show me shopping", policy, executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Open my shopping list note", policy, executor));
        assertNull(AlphaHeadlessViewOpenHandler.tryHandleDirectDeviceNavigation("Set a 3 minute timer", policy, executor));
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
            false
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
            true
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
            false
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
            false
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
            false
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

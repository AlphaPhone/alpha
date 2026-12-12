package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaHeadlessMapsPlaceForwardingTest {
    private static final class CapturingLauncher implements AlphaHeadlessViewOpenHandler.LaunchExecutor {
        final Set<String> installed = Set.of("ai.alphacompute.native.maps");
        final List<String> packages = new ArrayList<>();
        final List<String> uris = new ArrayList<>();
        final List<String> payloads = new ArrayList<>();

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
            packages.add(packageName);
            uris.add(rawUri);
            payloads.add(payloadJson == null ? "" : payloadJson);
            if (onCallbackResult != null) onCallbackResult.accept(Boolean.TRUE);
            return true;
        }

        @Override public boolean launchSettingsRoute(String packageName, String route) {
            return false;
        }

        @Override public boolean launchPackage(String packageName) {
            return false;
        }

        @Override public boolean launchHome() {
            return false;
        }

        @Override public void collapseOverlay() {}
    }

    private static AlphaHeadlessViewOpenHandler.AgentRpc fakeInteractRpc() {
        return (method, path, body) -> {
            try {
                if ("/api/views/interact-claim".equals(path)) {
                    byte[] resp = new JSONObject().put("claimId", "claim-maps-1").toString().getBytes(StandardCharsets.UTF_8);
                    return CompletableFuture.completedFuture(new AgentChannel.Response(200, resp));
                }
                byte[] ok = new JSONObject().put("ok", true).toString().getBytes(StandardCharsets.UTF_8);
                return CompletableFuture.completedFuture(new AgentChannel.Response(200, ok));
            } catch (Exception err) {
                throw new RuntimeException(err);
            }
        };
    }

    @Test public void viewsMapsPairedWithMapsPlaceForwardsSearchQueryEndToEnd() throws Exception {
        String clientId = "client-maps-1";
        JSONArray actionResults = new JSONArray()
            .put(new JSONObject()
                .put("action", "VIEWS")
                .put("data", new JSONObject()
                    .put("values", new JSONObject()
                        .put("navigationBinding", new JSONObject()
                            .put("requestId", "req-maps-1")
                            .put("clientId", clientId)
                            .put("viewId", "maps")
                            .put("viewType", "gui")
                            .put("installationId", "alpha")))))
            .put(new JSONObject()
                .put("action", "MAPS_PLACE")
                .put("data", new JSONObject()
                    .put("values", new JSONObject()
                        .put("query", "coffee near me"))));

        AlphaHeadlessViewOpenHandler.PreparedView prepared =
            AlphaHeadlessViewOpenHandler.extractPreparedView(actionResults, clientId, "turn-1");

        assertNotNull(prepared);
        assertEquals("maps", prepared.viewId());

        CapturingLauncher launcher = new CapturingLauncher();
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(
            prepared,
            AlphaSuitePolicy.defaults(),
            launcher,
            fakeInteractRpc()
        ));
        assertEquals(List.of("ai.alphacompute.native.maps"), launcher.packages);
        assertEquals(List.of("alpha://maps/search?q=coffee%20near%20me"), launcher.uris);
        JSONObject payload = new JSONObject(launcher.payloads.get(0));
        assertEquals("Maps", payload.getString("view"));
        assertEquals("search", payload.getString("action"));
        assertEquals("coffee near me", payload.getString("query"));
    }

    @Test public void bareMapsPlaceWithoutViewsMapsStaysInSheet() throws Exception {
        String clientId = "client-maps-2";
        JSONArray actionResults = new JSONArray()
            .put(new JSONObject()
                .put("action", "MAPS_PLACE")
                .put("data", new JSONObject()
                    .put("values", new JSONObject()
                        .put("query", "Golden Gate Bridge"))));

        AlphaHeadlessViewOpenHandler.PreparedView prepared =
            AlphaHeadlessViewOpenHandler.extractPreparedView(actionResults, clientId, "turn-2");

        assertNull(prepared);
    }

    @Test public void viewsMapsPairedWithMapsPlaceFallsBackToPlaceNameWhenQueryMissing() throws Exception {
        String clientId = "client-maps-3";
        JSONArray actionResults = new JSONArray()
            .put(new JSONObject()
                .put("action", "VIEWS")
                .put("data", new JSONObject()
                    .put("values", new JSONObject()
                        .put("navigationBinding", new JSONObject()
                            .put("requestId", "req-maps-3")
                            .put("clientId", clientId)
                            .put("viewId", "maps")
                            .put("viewType", "gui")
                            .put("installationId", "alpha")))))
            .put(new JSONObject()
                .put("action", "MAPS_PLACE")
                .put("data", new JSONObject()
                    .put("place", new JSONObject().put("name", "Blue Bottle Coffee"))));

        AlphaHeadlessViewOpenHandler.PreparedView prepared =
            AlphaHeadlessViewOpenHandler.extractPreparedView(actionResults, clientId, "turn-3");

        assertNotNull(prepared);
        CapturingLauncher launcher = new CapturingLauncher();
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(
            prepared,
            AlphaSuitePolicy.defaults(),
            launcher,
            fakeInteractRpc()
        ));
        assertEquals(List.of("alpha://maps/search?q=Blue%20Bottle%20Coffee"), launcher.uris);
    }

    @Test public void viewsMapsPairedWithMapsPlaceLocateCardExtractsCardQuery() throws Exception {
        String clientId = "client-maps-4";
        JSONArray actionResults = new JSONArray()
            .put(new JSONObject()
                .put("action", "VIEWS")
                .put("data", new JSONObject()
                    .put("values", new JSONObject()
                        .put("navigationBinding", new JSONObject()
                            .put("requestId", "req-maps-4")
                            .put("clientId", clientId)
                            .put("viewId", "maps")
                            .put("viewType", "gui")
                            .put("installationId", "alpha")))))
            .put(new JSONObject()
                .put("action", "MAPS_PLACE")
                .put("data", new JSONObject()
                    .put("state", "awaiting-location")
                    .put("card", new JSONObject()
                        .put("kind", "locate")
                        .put("intent", "place-near")
                        .put("query", "coffee"))));

        AlphaHeadlessViewOpenHandler.PreparedView prepared =
            AlphaHeadlessViewOpenHandler.extractPreparedView(actionResults, clientId, "turn-4");

        assertNotNull(prepared);
        assertEquals("maps", prepared.viewId());
        CapturingLauncher launcher = new CapturingLauncher();
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(
            prepared,
            AlphaSuitePolicy.defaults(),
            launcher,
            fakeInteractRpc()
        ));
        assertEquals(List.of("ai.alphacompute.native.maps"), launcher.packages);
        assertEquals(List.of("alpha://maps/search?q=coffee"), launcher.uris);
    }

    @Test public void bareMapsPlaceAwaitingLocationLocateCardOpensMapsDirectlyWithoutHijackingNormalResults() throws Exception {
        String clientId = "client-maps-5";
        JSONArray locateOnly = new JSONArray()
            .put(new JSONObject()
                .put("action", "MAPS_PLACE")
                .put("data", new JSONObject()
                    .put("state", "awaiting-location")
                    .put("card", new JSONObject()
                        .put("kind", "locate")
                        .put("intent", "place-near")
                        .put("query", "coffee"))));

        AlphaHeadlessViewOpenHandler.PreparedView prepared =
            AlphaHeadlessViewOpenHandler.extractPreparedView(locateOnly, clientId, "turn-5");

        assertNotNull(prepared);
        assertTrue(prepared.isMapsHandoff());
        assertEquals("maps", prepared.viewId());

        CapturingLauncher launcher = new CapturingLauncher();
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(
            prepared,
            AlphaSuitePolicy.defaults(),
            launcher,
            null
        ));
        assertEquals(List.of("ai.alphacompute.native.maps"), launcher.packages);
        assertEquals(List.of("alpha://maps/search?q=coffee"), launcher.uris);
        JSONObject payload = new JSONObject(launcher.payloads.get(0));
        assertEquals("Maps", payload.getString("view"));
        assertEquals("search", payload.getString("action"));
        assertEquals("coffee", payload.getString("query"));

        JSONArray normalSuccess = new JSONArray()
            .put(new JSONObject()
                .put("action", "MAPS_PLACE")
                .put("data", new JSONObject()
                    .put("state", "ok")
                    .put("query", "coffee")
                    .put("places", new JSONArray()
                        .put(new JSONObject().put("name", "Sightglass Coffee")))));

        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedView(normalSuccess, clientId, "turn-6"));
    }
}

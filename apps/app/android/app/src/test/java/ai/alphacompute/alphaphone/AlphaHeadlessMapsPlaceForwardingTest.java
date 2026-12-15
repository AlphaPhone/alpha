package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
        assertFalse(payload.has("intent"));
    }

    @Test public void mapsPlaceKeepsTheNamedAnchorSeparateFromSearchResults() throws Exception {
        JSONObject card = new JSONObject().put("kind", "places").put("query", "coffee")
            .put("near", new JSONObject().put("name", "Ferry Building")
                .put("latitude", 37.7955).put("longitude", -122.3937))
            .put("places", new JSONArray().put(new JSONObject().put("name", "Cafe")
                .put("latitude", 37.8).put("longitude", -122.4)));
        JSONArray actions = new JSONArray().put(new JSONObject()
            .put("action", "MAPS_PLACE")
            .put("data", new JSONObject().put("query", "coffee").put("card", card)));
        AlphaHeadlessViewOpenHandler.PreparedMapsHandoff handoff =
            AlphaHeadlessViewOpenHandler.extractPreparedMapsPlaceSearch(actions, "client", "turn");
        assertNotNull(handoff);
        AlphaHeadlessViewOpenHandler.PreparedMapsHandoff restored =
            AlphaHeadlessViewOpenHandler.PreparedMapsHandoff.deserialize(handoff.serialize());
        assertNotNull(restored);
        assertEquals("alpha://maps/search?q=coffee&lat=37.7955&lng=-122.3937", restored.buildAlphaUri());
        JSONObject payload = new JSONObject(restored.toPayloadJson());
        assertEquals("coffee", payload.getString("query"));
        assertEquals(37.7955, payload.getDouble("lat"), 0.0);
        assertEquals(-122.3937, payload.getDouble("lng"), 0.0);
        assertFalse(payload.has("intent"));

        card.put("near", new JSONObject().put("latitude", 91.0).put("longitude", 0.0));
        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedMapsPlaceSearch(actions, "client", "turn"));
        card.put("near", new JSONObject().put("name", "SoMa").put("latitude", "bad"));
        assertNull(AlphaHeadlessViewOpenHandler.extractPreparedMapsPlaceSearch(actions, "client", "turn"));
        card.put("near", new JSONObject().put("name", "SoMa"));
        AlphaHeadlessViewOpenHandler.PreparedMapsHandoff namedNear =
            AlphaHeadlessViewOpenHandler.extractPreparedMapsPlaceSearch(actions, "client", "turn");
        assertNotNull(namedNear);
        assertEquals("alpha://maps/search?q=coffee", namedNear.buildAlphaUri());
        card.remove("near");
        AlphaHeadlessViewOpenHandler.PreparedMapsHandoff nearby =
            AlphaHeadlessViewOpenHandler.extractPreparedMapsPlaceSearch(actions, "client", "turn");
        assertNotNull(nearby);
        assertEquals("alpha://maps/search?q=coffee", nearby.buildAlphaUri());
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
        assertFalse(new JSONObject(launcher.payloads.get(0)).has("intent"));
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
        assertEquals("place-near", new JSONObject(launcher.payloads.get(0)).getString("intent"));

        JSONObject views = actionResults.getJSONObject(0);
        views.getJSONObject("data").getJSONObject("values").put("subview", prepared.subview());
        var plain = AlphaHeadlessViewOpenHandler.extractPreparedView(new JSONArray().put(views), clientId, "turn-4b");
        assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(
            plain, AlphaSuitePolicy.defaults(), launcher, fakeInteractRpc()
        ));
        JSONObject opened = new JSONObject(launcher.payloads.get(1));
        assertFalse(opened.has("query"));
        assertFalse(opened.has("intent"));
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
        assertEquals("place-near", payload.getString("intent"));

        JSONObject card = locateOnly.getJSONObject(0).getJSONObject("data").getJSONObject("card");
        card.put("query", "gallery");
        for (String intent : List.of("place-near", "route-origin")) {
            card.put("intent", intent);
            var next = AlphaHeadlessViewOpenHandler.extractPreparedView(locateOnly, clientId, "turn-" + intent);
            var another = new CapturingLauncher();
            assertTrue(AlphaHeadlessViewOpenHandler.executePreparedView(next, AlphaSuitePolicy.defaults(), another, null));
            assertEquals(List.of("alpha://maps/search?q=gallery"), another.uris);
            assertEquals("place-near".equals(intent), new JSONObject(another.payloads.get(0)).has("intent"));
        }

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

    @Test public void mapsNavigationAndSelectHandoffsForwardProviderAndRoundTripCleanly() throws Exception {
        String clientId = "client-maps-provider";
        JSONObject dest = new JSONObject()
            .put("name", "Stanford University")
            .put("address", "450 Jane Stanford Way")
            .put("providerPlaceId", "ChIJ_xkgOm3kj4AR-1h3v2x2lE0")
            .put("providerId", "eliza-cloud-google")
            .put("latitude", 37.4274745)
            .put("longitude", -122.169719);
        JSONArray navActions = new JSONArray().put(new JSONObject()
            .put("action", "MAPS_NAVIGATION_START")
            .put("data", new JSONObject()
                .put("state", "handoff")
                .put("travelMode", "drive")
                .put("destination", dest)));

        AlphaHeadlessViewOpenHandler.PreparedMapsHandoff handoff =
            AlphaHeadlessViewOpenHandler.extractPreparedMapsHandoff(navActions, clientId, "turn-nav-1");
        assertNotNull(handoff);
        assertEquals("eliza-cloud-google", handoff.provider());
        String uri = handoff.buildAlphaUri();
        assertTrue(uri.contains("providerPlaceId=ChIJ_xkgOm3kj4AR-1h3v2x2lE0"));
        assertTrue(uri.contains("provider=eliza-cloud-google"));
        JSONObject payload = new JSONObject(handoff.toPayloadJson());
        assertEquals("eliza-cloud-google", payload.getString("provider"));
        assertEquals("ChIJ_xkgOm3kj4AR-1h3v2x2lE0", payload.getString("providerPlaceId"));

        AlphaHeadlessViewOpenHandler.PreparedMapsHandoff restored =
            AlphaHeadlessViewOpenHandler.PreparedMapsHandoff.deserialize(handoff.serialize());
        assertNotNull(restored);
        assertEquals("eliza-cloud-google", restored.provider());
        assertEquals(uri, restored.buildAlphaUri());
    }
}

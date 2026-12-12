package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaMapsNavigationRelay;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayMapsNavigationRelayTest {
    private static final String CONV_ID = "22222222-3333-4444-8555-666666666666";
    private static final String CMD_REROUTE_ID = "12345678-1234-4234-8234-123456789001";
    private static final String CMD_STOP_ID = "12345678-1234-4234-8234-123456789002";

    @Test
    public void streamTurnOpensRelayBeforeTurnExecutesLiveRerouteAndStopAndRetiresInFinally() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        long now = System.currentTimeMillis();
        CopyOnWriteArrayList<String> eventOrder = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<String> executedOps = new CopyOnWriteArrayList<>();
        CountDownLatch turnReceived = new CountDownLatch(1);
        CountDownLatch resultsReceived = new CountDownLatch(2);
        CountDownLatch retireReceived = new CountDownLatch(1);
        AtomicInteger pollCount = new AtomicInteger(0);

        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(
            policy.loadRouteTable(
                CallerKind.RENDERER,
                "["
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages/stream\",\"stream\":true},"
                    + "{\"method\":\"POST\",\"path\":\"/api/client-devices/maps-navigation\",\"maxBodyBytes\":8192}"
                    + "]"
            )
        );

        AgentSocketClient socket = new AgentSocketClient(
            path -> new AgentSocketClient.Link() {
                private final ByteArrayOutputStream written = new ByteArrayOutputStream();
                private final CountDownLatch linkClosed = new CountDownLatch(1);

                @Override public OutputStream output() { return written; }

                @Override public InputStream input() throws IOException {
                    try {
                        JSONObject frame = new JSONObject(written.toString(StandardCharsets.UTF_8));
                        String id = frame.getString("id");
                        JSONObject payload = frame.getJSONObject("payload");
                        String routePath = payload.getString("path");
                        if (AlphaMapsNavigationRelay.ROUTE_MAPS_NAVIGATION.equals(routePath)) {
                            JSONObject body = new JSONObject(
                                new String(Base64.getDecoder().decode(payload.getString("bodyBase64")), StandardCharsets.UTF_8)
                            );
                            String phase = body.optString("phase", "");
                            if ("open".equals(phase)) {
                                eventOrder.add("relay:open");
                                return unaryResponse(id, 200, "{\"protocol\":1,\"request\":null}");
                            }
                            if ("poll".equals(phase)) {
                                turnReceived.await(5, TimeUnit.SECONDS);
                                int idx = pollCount.incrementAndGet();
                                if (idx == 1) {
                                    return unaryResponse(
                                        id,
                                        200,
                                        new JSONObject()
                                            .put("protocol", 1)
                                            .put(
                                                "request",
                                                new JSONObject()
                                                    .put("id", CMD_REROUTE_ID)
                                                    .put("expiresAt", now + 30_000L)
                                                    .put("operation", new JSONObject().put("kind", "reroute"))
                                            )
                                            .toString()
                                    );
                                }
                                if (idx == 2) {
                                    return unaryResponse(
                                        id,
                                        200,
                                        new JSONObject()
                                            .put("protocol", 1)
                                            .put(
                                                "request",
                                                new JSONObject()
                                                    .put("id", CMD_STOP_ID)
                                                    .put("expiresAt", now + 30_000L)
                                                    .put("operation", new JSONObject().put("kind", "stop"))
                                            )
                                            .toString()
                                    );
                                }
                                linkClosed.await(5, TimeUnit.SECONDS);
                                return unaryResponse(id, 200, "{\"protocol\":1,\"request\":null}");
                            }
                            if ("result".equals(phase)) {
                                eventOrder.add("relay:result:" + body.optString("id"));
                                resultsReceived.countDown();
                                return unaryResponse(id, 200, "{\"protocol\":1,\"request\":null}");
                            }
                            if ("retire".equals(phase)) {
                                eventOrder.add("relay:retire");
                                retireReceived.countDown();
                                return unaryResponse(id, 200, "{\"protocol\":1,\"request\":null}");
                            }
                            return unaryResponse(id, 409, "{\"error\":\"unexpected\"}");
                        }

                        eventOrder.add("turn:stream");
                        turnReceived.countDown();
                        assertTrue(resultsReceived.await(5, TimeUnit.SECONDS));
                        String chunkData = "data: " + new JSONObject().put("type", "done").put("fullText", "Stopped navigation.") + "\n\n";
                        String frames = new JSONObject().put("id", id).put("stream", "response").put("status", 200) + "\n"
                            + new JSONObject().put("id", id).put("stream", "chunk")
                                .put("dataBase64", Base64.getEncoder().encodeToString(chunkData.getBytes(StandardCharsets.UTF_8))) + "\n"
                            + new JSONObject().put("id", id).put("stream", "end") + "\n";
                        return new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8));
                    } catch (Exception failed) {
                        throw new IOException(failed);
                    }
                }

                @Override public void close() {
                    linkClosed.countDown();
                }
            },
            System::nanoTime
        );
        AgentChannel channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(1, "overlay-relay-token", Path.of("/tmp/overlay-relay.sock")));

        CopyOnWriteArrayList<String> replies = new CopyOnWriteArrayList<>();
        AtomicReference<AlphaMapsNavigationRelay.Session> openedSession = new AtomicReference<>();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, new AlphaOverlayChatClient.Listener() {
            @Override public void onAssistantDelta(String text) {}
            @Override public void onAssistantDone(String text, boolean spoken) { replies.add(text); }
            @Override public void onAssistantError(String message) {}
            @Override public void onVoiceState(boolean listening, String status) {}
            @Override public void onControlState(boolean active, String pkg, String label, int used, int max) {}
        })) {
            client.setMapsNavigationRelayOpenerForTest((ch, convId, headers) -> {
                AlphaMapsNavigationRelay.Session session = AlphaMapsNavigationRelay.open(
                    ch,
                    convId,
                    headers,
                    operation -> {
                        String kind = operation.optString("kind", "");
                        executedOps.add(kind);
                        try {
                            return AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.ok(
                                new JSONObject().put("state", "reroute".equals(kind) ? "navigating" : "stopped")
                            );
                        } catch (JSONException impossible) {
                            throw new IllegalStateException(impossible);
                        }
                    },
                    1_000L,
                    3_000L,
                    1_000L,
                    30_000L,
                    () -> now
                );
                openedSession.set(session);
                return session;
            });

            byte[] request = "{\"text\":\"Reroute and then stop\"}".getBytes(StandardCharsets.UTF_8);
            client.streamTurn(
                channel,
                CONV_ID,
                request,
                null,
                false,
                new AlphaOverlayChatClient.StreamedReply("Reroute and then stop"),
                5_000L,
                () -> false
            );

            assertTrue(retireReceived.await(5, TimeUnit.SECONDS));
            assertFalse(openedSession.get().isActive());
            assertEquals(List.of("reroute", "stop"), executedOps);
            assertEquals(List.of("Stopped navigation."), replies);
            assertEquals("relay:open", eventOrder.get(0));
            assertEquals("turn:stream", eventOrder.get(1));
            assertTrue(eventOrder.indexOf("relay:retire") > eventOrder.indexOf("turn:stream"));
        } finally {
            channel.retire(1);
        }
    }

    @Test
    public void streamTurnRetiresRelayOnTimeout() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        CountDownLatch retireReceived = new CountDownLatch(1);
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(
            policy.loadRouteTable(
                CallerKind.RENDERER,
                "["
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages/stream\",\"stream\":true},"
                    + "{\"method\":\"POST\",\"path\":\"/api/client-devices/maps-navigation\",\"maxBodyBytes\":8192}"
                    + "]"
            )
        );

        AgentSocketClient socket = new AgentSocketClient(
            path -> new AgentSocketClient.Link() {
                private final ByteArrayOutputStream written = new ByteArrayOutputStream();
                private final CountDownLatch linkClosed = new CountDownLatch(1);

                @Override public OutputStream output() { return written; }

                @Override public InputStream input() throws IOException {
                    try {
                        JSONObject frame = new JSONObject(written.toString(StandardCharsets.UTF_8));
                        String id = frame.getString("id");
                        JSONObject payload = frame.getJSONObject("payload");
                        if (AlphaMapsNavigationRelay.ROUTE_MAPS_NAVIGATION.equals(payload.getString("path"))) {
                            JSONObject body = new JSONObject(
                                new String(Base64.getDecoder().decode(payload.getString("bodyBase64")), StandardCharsets.UTF_8)
                            );
                            String phase = body.optString("phase", "");
                            if ("open".equals(phase)) {
                                return unaryResponse(id, 200, "{\"protocol\":1,\"request\":null}");
                            }
                            if ("retire".equals(phase)) {
                                retireReceived.countDown();
                                return unaryResponse(id, 200, "{\"protocol\":1,\"request\":null}");
                            }
                            linkClosed.await(5, TimeUnit.SECONDS);
                            return unaryResponse(id, 200, "{\"protocol\":1,\"request\":null}");
                        }
                        linkClosed.await(5, TimeUnit.SECONDS);
                        return new ByteArrayInputStream(new byte[0]);
                    } catch (Exception failed) {
                        throw new IOException(failed);
                    }
                }

                @Override public void close() {
                    linkClosed.countDown();
                }
            },
            System::nanoTime
        );
        AgentChannel channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(1, "timeout-token", Path.of("/tmp/overlay-timeout.sock")));

        AtomicReference<AlphaMapsNavigationRelay.Session> openedSession = new AtomicReference<>();
        var failures = new CopyOnWriteArrayList<AlphaOverlayChatClient.TurnError>();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, new AlphaOverlayChatClient.Listener() {
            @Override public void onAssistantDelta(String text) {}
            @Override public void onAssistantDone(String text, boolean spoken) {}
            @Override public void onAssistantError(String message) {}
            @Override public void onAssistantError(AlphaOverlayChatClient.TurnError error) { failures.add(error); }
            @Override public void onVoiceState(boolean listening, String status) {}
            @Override public void onControlState(boolean active, String pkg, String label, int used, int max) {}
        })) {
            client.setMapsNavigationRelayOpenerForTest((ch, convId, headers) -> {
                AlphaMapsNavigationRelay.Session session = AlphaMapsNavigationRelay.open(
                    ch,
                    convId,
                    headers,
                    op -> AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.fail("MAPS_DEVICE_UNAVAILABLE", "unused"),
                    1_000L,
                    3_000L,
                    1_000L,
                    30_000L,
                    System::currentTimeMillis
                );
                openedSession.set(session);
                return session;
            });

            client.streamTurn(
                channel,
                CONV_ID,
                "{\"text\":\"Reroute\"}".getBytes(StandardCharsets.UTF_8),
                null,
                false,
                new AlphaOverlayChatClient.StreamedReply("Reroute"),
                250L,
                () -> false
            );

            assertTrue(retireReceived.await(5, TimeUnit.SECONDS));
            assertFalse(openedSession.get().isActive());
            assertEquals(List.of(new AlphaOverlayChatClient.TurnError(
                "Alpha couldn’t confirm the result. Check the conversation before sending again.",
                false, AlphaOverlayChatClient.ErrorAction.NONE)), failures);
        } finally {
            channel.retire(1);
        }
    }

    private static InputStream unaryResponse(String id, int status, String body) throws JSONException {
        JSONObject result = new JSONObject()
            .put("status", status)
            .put("headers", new JSONObject())
            .put("body", body);
        String line = new JSONObject().put("id", id).put("ok", true).put("result", result) + "\n";
        return new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8));
    }
}

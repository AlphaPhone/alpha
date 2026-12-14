package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaMapsNavigationRelay;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.alphacompute.ipc.IAlphaStreamCallback;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaAgentBrokerMapsRelayTest {
    private static final String CONV_ID = "33333333-4444-4555-8666-777777777777";

    @Test
    public void executeRequestAndStreamOpenRelayForTurnPathsAndRetireOnSettleAbortRefusalAndDestroy() throws Exception {
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(
            policy.loadRouteTable(
                CallerKind.RENDERER,
                "["
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages\"},"
                    + "{\"method\":\"POST\",\"path\":\"/api/conversations/" + CONV_ID + "/messages/stream\",\"stream\":true},"
                    + "{\"method\":\"GET\",\"path\":\"/api/status\"}"
                    + "]"
            )
        );

        CountDownLatch blockStream = new CountDownLatch(1);
        CountDownLatch streamStarted = new CountDownLatch(1);
        AtomicBoolean holdStream = new AtomicBoolean(false);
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
                        if (routePath.endsWith("/stream")) {
                            if (holdStream.get()) {
                                streamStarted.countDown();
                                linkClosed.await(5, TimeUnit.SECONDS);
                                blockStream.countDown();
                                return new ByteArrayInputStream(new byte[0]);
                            }
                            String frames = new JSONObject().put("id", id).put("stream", "response").put("status", 200) + "\n"
                                + new JSONObject().put("id", id).put("stream", "complete") + "\n";
                            return new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8));
                        }
                        JSONObject result = new JSONObject()
                            .put("status", 200)
                            .put("headers", new JSONObject())
                            .put("body", "{\"ok\":true}");
                        String line = new JSONObject().put("id", id).put("ok", true).put("result", result) + "\n";
                        return new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8));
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
        assertTrue(channel.open(1, "broker-relay-token", Path.of("/tmp/broker-relay.sock")));

        ServiceController<AlphaAgentBrokerService> controller = Robolectric.buildService(AlphaAgentBrokerService.class);
        AlphaAgentBrokerService service = controller.get();
        service.setChannelSupplierForTest(() -> channel);

        CopyOnWriteArrayList<String> openedConvs = new CopyOnWriteArrayList<>();
        AtomicInteger closeCount = new AtomicInteger(0);
        CopyOnWriteArrayList<AtomicBoolean> sessionStates = new CopyOnWriteArrayList<>();
        service.setMapsRelayOpenerForTest((ch, convId, headers) -> {
            openedConvs.add(convId);
            AtomicBoolean active = new AtomicBoolean(true);
            sessionStates.add(active);
            return new AlphaMapsNavigationRelay.Session() {
                @Override public boolean isActive() { return active.get(); }
                @Override public String offerId() { return "offer-" + openedConvs.size(); }
                @Override public void close() {
                    if (active.compareAndSet(true, false)) {
                        closeCount.incrementAndGet();
                    }
                }
            };
        });

        try {
            CountDownLatch statusDone = new CountDownLatch(1);
            service.executeRequestForTest(
                "ipc-test-1",
                "call-status",
                "GET",
                "/api/status",
                null,
                "{}",
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        statusDone.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        statusDone.countDown();
                    }
                }
            );
            assertTrue(statusDone.await(5, TimeUnit.SECONDS));
            assertEquals(0, openedConvs.size());

            CountDownLatch unaryDone = new CountDownLatch(1);
            service.executeRequestForTest(
                "ipc-test-1",
                "call-unary-turn",
                "POST",
                "/api/conversations/" + CONV_ID + "/messages",
                "{\"text\":\"Reroute\"}".getBytes(StandardCharsets.UTF_8),
                "{}",
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        unaryDone.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        unaryDone.countDown();
                    }
                }
            );
            assertTrue(unaryDone.await(5, TimeUnit.SECONDS));
            assertEquals(1, openedConvs.size());
            assertEquals(CONV_ID, openedConvs.get(0));
            assertEquals(1, closeCount.get());
            assertFalse(sessionStates.get(0).get());

            var streamEvents = new CopyOnWriteArrayList<List<?>>();
            CountDownLatch streamDone = new CountDownLatch(1);
            service.executeStreamForTest(
                "ipc-test-1",
                "call-stream-turn",
                "POST",
                "/api/conversations/" + CONV_ID + "/messages/stream",
                "{\"text\":\"Stop navigation\"}".getBytes(StandardCharsets.UTF_8),
                "{}",
                new IAlphaStreamCallback.Stub() {
                    @Override public void onHead(String callId, long index, int status, String headersJson) {
                        streamEvents.add(List.of(callId, index, status));
                    }
                    @Override public void onChunk(String callId, long index, byte[] data) {
                        streamEvents.add(List.of(callId, index, data.length));
                    }
                    @Override public void onEnd(String callId, String kind, String code) {
                        streamEvents.add(List.of(callId, kind, code));
                        streamDone.countDown();
                    }
                }
            );
            assertTrue(streamDone.await(5, TimeUnit.SECONDS));
            assertEquals(List.of(List.of("call-stream-turn", 1L, 200), List.of("call-stream-turn", "end", "")), streamEvents);
            assertEquals(2, openedConvs.size());
            assertEquals(2, closeCount.get());
            assertFalse(sessionStates.get(1).get());

            holdStream.set(true);
            service.executeStreamForTest(
                "ipc-test-1",
                "call-abort-turn",
                "POST",
                "/api/conversations/" + CONV_ID + "/messages/stream",
                "{\"text\":\"Stop navigation\"}".getBytes(StandardCharsets.UTF_8),
                "{}",
                new IAlphaStreamCallback.Stub() {
                    @Override public void onHead(String callId, long index, int status, String headersJson) {}
                    @Override public void onChunk(String callId, long index, byte[] data) {}
                    @Override public void onEnd(String callId, String kind, String code) {}
                }
            );
            assertTrue(streamStarted.await(5, TimeUnit.SECONDS));
            assertEquals(3, openedConvs.size());
            assertTrue(sessionStates.get(2).get());
            service.abortForTest("ipc-test-1", "call-abort-turn");
            assertTrue(blockStream.await(5, TimeUnit.SECONDS));
            assertEquals(3, closeCount.get());
            assertFalse(sessionStates.get(2).get());

            CountDownLatch refusedDone = new CountDownLatch(1);
            service.executeRequestForTest(
                "ipc-test-1",
                "call-refused-turn",
                "POST",
                "/api/conversations/44444444-5555-4666-8777-888888888888/messages",
                "{\"text\":\"Refused\"}".getBytes(StandardCharsets.UTF_8),
                "{}",
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String callId, int status, byte[] body, ParcelFileDescriptor fd) {
                        refusedDone.countDown();
                    }
                    @Override public void onError(String callId, String code, String message) {
                        refusedDone.countDown();
                    }
                }
            );
            assertTrue(refusedDone.await(5, TimeUnit.SECONDS));
            assertEquals(4, openedConvs.size());
            assertEquals(4, closeCount.get());
            assertFalse(sessionStates.get(3).get());
        } finally {
            service.onDestroy();
            channel.retire(1);
        }
    }
}

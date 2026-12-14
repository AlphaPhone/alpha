package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaMapsNavigationRelayTest {
    private static final String CONV_ID = "11111111-2222-4333-8444-555555555555";
    private static final String CMD_REROUTE_ID = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeee1";
    private static final String CMD_STOP_ID = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeee2";
    private static final String CMD_EXPIRED_ID = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeee3";
    private static final String CMD_FAIL_ID = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeee4";

    @Test
    public void extractTurnConversationIdMatchesUnaryAndStreamUuidsOnly() {
        assertEquals(
            CONV_ID,
            AlphaMapsNavigationRelay.extractTurnConversationId(
                "POST",
                "/api/conversations/" + CONV_ID + "/messages"
            )
        );
        assertEquals(
            CONV_ID,
            AlphaMapsNavigationRelay.extractTurnConversationId(
                "post",
                "/api/conversations/" + CONV_ID + "/messages/stream?foo=bar"
            )
        );
        assertNull(AlphaMapsNavigationRelay.extractTurnConversationId("GET", "/api/conversations/" + CONV_ID + "/messages"));
        assertNull(AlphaMapsNavigationRelay.extractTurnConversationId("POST", "/api/conversations/not-a-uuid/messages"));
        assertNull(AlphaMapsNavigationRelay.extractTurnConversationId("POST", "/api/conversations/" + CONV_ID + "/fork"));
        assertNull(AlphaMapsNavigationRelay.extractTurnConversationId("POST", "/api/status"));
    }

    @Test
    public void openReturnsNoopWhenRouteRefusedOrMalformedOrTimedOut() {
        ChannelPolicy emptyPolicy = new ChannelPolicy();
        assertTrue(emptyPolicy.loadRouteTable(CallerKind.RENDERER, "[{\"method\":\"GET\",\"path\":\"/api/status\"}]"));
        AgentChannel refusedChannel = new AgentChannel(
            emptyPolicy,
            new AgentSocketClient(path -> {
                throw new IOException("unreachable");
            }, System::nanoTime)
        );
        assertTrue(refusedChannel.open(1, "token", Path.of("/tmp/refused.sock")));
        try {
            AlphaMapsNavigationRelay.Session refusedSession = AlphaMapsNavigationRelay.open(
                refusedChannel,
                CONV_ID,
                Map.of(),
                op -> AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.ok(new JSONObject()),
                200L,
                200L,
                200L,
                2_000L,
                System::currentTimeMillis
            );
            assertFalse(refusedSession.isActive());
            refusedSession.close();
        } finally {
            refusedChannel.retire(1);
        }

        CopyOnWriteArrayList<String> phases = new CopyOnWriteArrayList<>();
        CountDownLatch retireSeen = new CountDownLatch(1);
        CountDownLatch releaseHungOpen = new CountDownLatch(1);
        AgentChannel hungChannel = buildRelayChannel((payload, linkClosed) -> {
            JSONObject body = decodeBody(payload);
            String phase = body.optString("phase", "");
            phases.add(phase);
            if ("open".equals(phase)) {
                try {
                    releaseHungOpen.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
            }
            if ("retire".equals(phase)) {
                retireSeen.countDown();
            }
            return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
        });
        try {
            AlphaMapsNavigationRelay.Session timedOut = AlphaMapsNavigationRelay.open(
                hungChannel,
                CONV_ID,
                Map.of(),
                op -> AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.ok(new JSONObject()),
                120L,
                200L,
                200L,
                2_000L,
                System::currentTimeMillis
            );
            assertFalse(timedOut.isActive());
            assertTrue(retireSeen.await(2, TimeUnit.SECONDS));
            assertTrue(phases.contains("open"));
            assertTrue(phases.contains("retire"));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } finally {
            releaseHungOpen.countDown();
            hungChannel.retire(1);
        }
    }

    @Test
    public void relayExecutesRerouteAndStopEndToEndAndRetiresOnCloseWithoutLeakingThread() throws Exception {
        long now = 1_700_000_000_000L;
        CopyOnWriteArrayList<JSONObject> postedBodies = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<JSONObject> postedHeaders = new CopyOnWriteArrayList<>();
        AtomicInteger pollCount = new AtomicInteger(0);
        CountDownLatch twoResultsPosted = new CountDownLatch(2);
        CountDownLatch thirdPollStarted = new CountDownLatch(1);
        CountDownLatch retirePosted = new CountDownLatch(1);

        AgentChannel channel = buildRelayChannel((payload, linkClosed) -> {
            JSONObject body = decodeBody(payload);
            postedBodies.add(body);
            JSONObject headers = payload.optJSONObject("headers");
            if (headers != null) {
                postedHeaders.add(headers);
            }
            String phase = body.optString("phase", "");
            if ("open".equals(phase)) {
                return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
            }
            if ("poll".equals(phase)) {
                int idx = pollCount.incrementAndGet();
                if (idx == 1) {
                    return jsonEnvelope(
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
                    return jsonEnvelope(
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
                thirdPollStarted.countDown();
                try {
                    linkClosed.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
            }
            if ("result".equals(phase)) {
                twoResultsPosted.countDown();
                return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
            }
            if ("retire".equals(phase)) {
                retirePosted.countDown();
                return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
            }
            return jsonEnvelope(409, "{\"error\":\"unexpected\"}");
        });

        CopyOnWriteArrayList<String> executedKinds = new CopyOnWriteArrayList<>();
        try {
            AlphaMapsNavigationRelay.Session session = AlphaMapsNavigationRelay.open(
                channel,
                CONV_ID,
                Map.of("x-eliza-device-id", "pixel-10a-dev", "x-elizaos-client-id", "ignored-client"),
                operation -> {
                    String kind = operation.optString("kind", "");
                    executedKinds.add(kind);
                    try {
                        if ("reroute".equals(kind)) {
                            return AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.ok(
                                new JSONObject().put("state", "navigating")
                            );
                        }
                        if ("stop".equals(kind)) {
                            return AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.ok(
                                new JSONObject().put("state", "stopped")
                            );
                        }
                        return AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.fail("MAPS_INVALID_INPUT", "bad");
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
            assertTrue(session.isActive());
            assertTrue(AlphaMapsNavigationRelay.isValidUuid(session.offerId()));
            assertTrue(twoResultsPosted.await(5, TimeUnit.SECONDS));
            assertTrue(thirdPollStarted.await(5, TimeUnit.SECONDS));
            session.close();
            session.close();

            assertFalse(session.isActive());
            assertTrue(retirePosted.await(5, TimeUnit.SECONDS));
            assertTrue(AlphaMapsNavigationRelay.awaitStoppedForTest(session, 3_000L));

            assertEquals(List.of("reroute", "stop"), executedKinds);
            List<JSONObject> resultPosts = postedBodies.stream()
                .filter(b -> "result".equals(b.optString("phase")))
                .toList();
            assertEquals(2, resultPosts.size());
            assertEquals(CMD_REROUTE_ID, resultPosts.get(0).getString("id"));
            assertEquals("navigating", resultPosts.get(0).getJSONObject("status").getString("state"));
            assertFalse(resultPosts.get(0).has("failed"));
            assertEquals(CMD_STOP_ID, resultPosts.get(1).getString("id"));
            assertEquals("stopped", resultPosts.get(1).getJSONObject("status").getString("state"));
            assertFalse(resultPosts.get(1).has("failed"));

            long retireCount = postedBodies.stream()
                .filter(b -> "retire".equals(b.optString("phase")))
                .count();
            assertEquals(1L, retireCount);
            assertFalse(postedHeaders.isEmpty());
            assertEquals("pixel-10a-dev", postedHeaders.get(0).optString("x-eliza-device-id"));
            assertFalse(postedHeaders.get(0).has("x-elizaos-client-id"));
        } finally {
            channel.retire(1);
        }
    }

    // spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows"
    @Test
    public void retiredChatTurnNeverExecutesThePendingMapsCommandAndStillClosesItsOffer() throws Exception {
        long now = 1_700_000_000_000L;
        var live = new AtomicBoolean(true);
        var phases = new CopyOnWriteArrayList<String>();
        var retired = new CountDownLatch(1);
        var executions = new AtomicInteger();
        var channel = buildRelayChannel((payload, linkClosed) -> {
            String phase = decodeBody(payload).getString("phase");
            phases.add(phase);
            JSONObject reply = new JSONObject().put("protocol", 1).put("request", JSONObject.NULL);
            if ("poll".equals(phase)) {
                live.set(false);
                reply.put("request", new JSONObject().put("id", CMD_STOP_ID).put("expiresAt", now + 30_000L)
                    .put("operation", new JSONObject().put("kind", "stop")));
            }
            if ("retire".equals(phase)) retired.countDown();
            return jsonEnvelope(phases.size() > 3 ? 409 : 200, reply.toString());
        });
        var origin = new AlphaHeadlessViewOpenHandler.ViewOrigin(channel, channel.policy().servingEpoch(), live::get);
        var relay = new AlphaMapsNavigationRelay.Relay(origin, () -> true);
        try (var session = AlphaMapsNavigationRelay.open(relay, CONV_ID, Map.of(), op -> {
            executions.incrementAndGet();
            return AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.ok(new JSONObject());
        }, 2_000L, 2_000L, 2_000L, 30_000L, () -> now)) {
            assertTrue(retired.await(5, TimeUnit.SECONDS));
            assertTrue(AlphaMapsNavigationRelay.awaitStoppedForTest(session, 5_000L));
            assertFalse(session.isActive());
            assertEquals(0, executions.get());
            assertEquals(List.of("open", "poll", "retire"), phases);
        } finally {
            channel.retire(origin.epoch());
        }
    }

    @Test
    public void losingCustodyDuringPollRefusesTheCommandAndFurtherAgentPosts() throws Exception {
        assertRelayRetiredOnChange(true);
    }

    @Test
    public void replacementDuringNavigationCannotReceiveThePreviousResultOrRetirement() throws Exception {
        assertRelayRetiredOnChange(false);
    }

    private static void assertRelayRetiredOnChange(boolean duringPoll) throws Exception {
        long now = 1_700_000_000_000L;
        AtomicBoolean authorized = new AtomicBoolean(true);
        AtomicInteger executed = new AtomicInteger();
        CountDownLatch executing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> phases = new CopyOnWriteArrayList<>();
        AgentChannel channel = buildRelayChannel((payload, linkClosed) -> {
            String phase = decodeBody(payload).getString("phase");
            phases.add(phase);
            JSONObject reply = new JSONObject().put("protocol", 1).put("request", JSONObject.NULL);
            if ("poll".equals(phase)) {
                if (duringPoll) authorized.set(false);
                reply.put("request", new JSONObject()
                    .put("id", CMD_STOP_ID)
                    .put("expiresAt", now + 30_000L)
                    .put("operation", new JSONObject().put("kind", "stop")));
            }
            return jsonEnvelope(phases.size() <= 2 ? 200 : 409, reply.toString());
        });
        var origin = new AlphaHeadlessViewOpenHandler.ViewOrigin(channel);
        var relay = new AlphaMapsNavigationRelay.Relay(origin, () -> {
            assertFalse(Thread.holdsLock(channel.policy()));
            return authorized.get();
        });
        long next = channel.policy().nextSeq();
        try (var session = AlphaMapsNavigationRelay.open(relay, CONV_ID, Map.of("x-eliza-device-id", "test-device"),
            operation -> {
                executed.incrementAndGet();
                executing.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.ok(new JSONObject());
            }, 2_000L, 2_000L, 2_000L, 30_000L, () -> now)) {
            if (!duringPoll) {
                assertTrue(executing.await(5, TimeUnit.SECONDS));
                assertTrue(channel.retire(origin.epoch()));
                assertTrue(channel.open(2, "replacement", Path.of("/tmp/maps-new.sock")));
                assertFalse(session.isActive());
            }
            release.countDown();
            assertTrue(AlphaMapsNavigationRelay.awaitStoppedForTest(session, 5_000L));
            assertFalse(session.isActive());
            assertEquals(duringPoll ? 0 : 1, executed.get());
            assertEquals(List.of("open", "poll"), phases);
            assertEquals(next + 2L, channel.policy().nextSeq());
            var stale = AlphaMapsNavigationRelay.open(relay, CONV_ID, Map.of(), ignored -> null,
                200L, 200L, 200L, 1_000L, () -> now);
            assertFalse(stale.isActive());
            assertEquals(next + 2L, channel.policy().nextSeq());
        } finally {
            release.countDown();
            channel.retire(channel.policy().servingEpoch());
        }
    }

    @Test
    public void relayDeduplicatesCommandIdRejectsExpiredAndSanitizesFailures() throws Exception {
        AtomicLong clockMs = new AtomicLong(1_700_000_000_000L);
        CopyOnWriteArrayList<JSONObject> resultPosts = new CopyOnWriteArrayList<>();
        AtomicInteger pollCount = new AtomicInteger(0);
        CountDownLatch twoResultsPosted = new CountDownLatch(2);

        AgentChannel channel = buildRelayChannel((payload, linkClosed) -> {
            JSONObject body = decodeBody(payload);
            String phase = body.optString("phase", "");
            if ("open".equals(phase)) {
                return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
            }
            if ("poll".equals(phase)) {
                int idx = pollCount.incrementAndGet();
                if (idx == 1 || idx == 2) {
                    return jsonEnvelope(
                        200,
                        new JSONObject()
                            .put("protocol", 1)
                            .put(
                                "request",
                                new JSONObject()
                                    .put("id", CMD_REROUTE_ID)
                                    .put("expiresAt", clockMs.get() + 30_000L)
                                    .put("operation", new JSONObject().put("kind", "reroute"))
                            )
                            .toString()
                    );
                }
                if (idx == 3) {
                    return jsonEnvelope(
                        200,
                        new JSONObject()
                            .put("protocol", 1)
                            .put(
                                "request",
                                new JSONObject()
                                    .put("id", CMD_EXPIRED_ID)
                                    .put("expiresAt", clockMs.get() - 1L)
                                    .put("operation", new JSONObject().put("kind", "stop"))
                            )
                            .toString()
                    );
                }
                if (idx == 4) {
                    return jsonEnvelope(
                        200,
                        new JSONObject()
                            .put("protocol", 1)
                            .put(
                                "request",
                                new JSONObject()
                                    .put("id", CMD_FAIL_ID)
                                    .put("expiresAt", clockMs.get() + 30_000L)
                                    .put("operation", new JSONObject().put("kind", "stop"))
                            )
                            .toString()
                    );
                }
                return jsonEnvelope(409, "{\"error\":\"Navigation offer retired\"}");
            }
            if ("result".equals(phase)) {
                resultPosts.add(body);
                twoResultsPosted.countDown();
                return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
            }
            return jsonEnvelope(200, "{\"protocol\":1,\"request\":null}");
        });

        AtomicInteger execCalls = new AtomicInteger(0);
        try {
            AlphaMapsNavigationRelay.Session session = AlphaMapsNavigationRelay.open(
                channel,
                CONV_ID,
                Map.of(),
                operation -> {
                    int call = execCalls.incrementAndGet();
                    if (call == 1) {
                        try {
                            return AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.ok(
                                new JSONObject().put("state", "navigating")
                            );
                        } catch (JSONException impossible) {
                            throw new IllegalStateException(impossible);
                        }
                    }
                    return AlphaHeadlessViewOpenHandler.MapsNavigationOutcome.fail(
                        "BOGUS_UNKNOWN_CODE",
                        "Line1\u0007\n" + "x".repeat(400)
                    );
                },
                1_000L,
                2_000L,
                1_000L,
                30_000L,
                clockMs::get
            );
            assertTrue(twoResultsPosted.await(5, TimeUnit.SECONDS));
            assertTrue(AlphaMapsNavigationRelay.awaitStoppedForTest(session, 3_000L));
            assertEquals(2, execCalls.get());
            assertEquals(2, resultPosts.size());
            assertEquals(CMD_REROUTE_ID, resultPosts.get(0).getString("id"));
            JSONObject failed = resultPosts.get(1).getJSONObject("failed");
            assertNotNull(failed);
            assertEquals("MAPS_DEVICE_UNAVAILABLE", failed.getString("code"));
            String message = failed.getString("message");
            assertTrue(message.length() <= 300);
            assertFalse(message.contains("\u0007"));
            assertFalse(message.contains("\n"));
        } finally {
            channel.retire(1);
        }
    }

    @FunctionalInterface
    private interface RelayResponder {
        String respond(JSONObject payload, CountDownLatch linkClosed) throws Exception;
    }

    private static AgentChannel buildRelayChannel(RelayResponder responder) {
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(
            policy.loadRouteTable(
                CallerKind.RENDERER,
                "[{\"method\":\"POST\",\"path\":\"/api/client-devices/maps-navigation\",\"maxBodyBytes\":8192}]"
            )
        );
        AgentSocketClient socket = new AgentSocketClient(
            path -> new AgentSocketClient.Link() {
                private final ByteArrayOutputStream written = new ByteArrayOutputStream();
                private final CountDownLatch closed = new CountDownLatch(1);

                @Override public OutputStream output() { return written; }

                @Override public InputStream input() throws IOException {
                    try {
                        JSONObject frame = new JSONObject(written.toString(StandardCharsets.UTF_8));
                        String id = frame.getString("id");
                        JSONObject payload = frame.getJSONObject("payload");
                        String responseJson = responder.respond(payload, closed);
                        JSONObject envelope = new JSONObject(responseJson);
                        envelope.put("id", id);
                        return new ByteArrayInputStream((envelope + "\n").getBytes(StandardCharsets.UTF_8));
                    } catch (Exception failed) {
                        throw new IOException(failed);
                    }
                }

                @Override public void close() {
                    closed.countDown();
                }
            },
            System::nanoTime
        );
        AgentChannel channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(1, "relay-token-" + UUID.randomUUID(), Path.of("/tmp/maps-relay.sock")));
        return channel;
    }

    private static JSONObject decodeBody(JSONObject payload) throws JSONException {
        String b64 = payload.optString("bodyBase64", "");
        byte[] decoded = Base64.getDecoder().decode(b64);
        return new JSONObject(new String(decoded, StandardCharsets.UTF_8));
    }

    private static String jsonEnvelope(int status, String body) throws JSONException {
        JSONObject result = new JSONObject()
            .put("status", status)
            .put("headers", new JSONObject())
            .put("body", body);
        return new JSONObject().put("ok", true).put("result", result).toString();
    }
}

package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.alphacompute.ipc.IAlphaStreamCallback;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import org.json.JSONObject;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaAgentBrokerAutoStartTest {
    @Test public void onlyTheSignedAssistantCanBindOneScopedReadReply() {
        String sub = "assistant-read-11111111-1111-4111-8111-111111111111";
        String app = "ai.alphacompute.native.assistant";
        String ticket = java.util.UUID.randomUUID().toString();
        String call = "msg-" + ticket;
        assertTrue(AlphaAgentBrokerService.admitsReadSubscription(app, sub, call));
        assertFalse(AlphaAgentBrokerService.admitsReadSubscription(app + ".other", sub, call));
        assertFalse(AlphaAgentBrokerService.admitsReadSubscription(app, sub, "chat-" + ticket));
        assertFalse(AlphaAgentBrokerService.admitsReadSubscription(app, sub, "msg-123456ab"));
        assertFalse(AlphaAgentBrokerService.admitsReadSubscription(app, sub, call + "-stale"));
        assertFalse(AlphaAgentBrokerService.admitsReadSubscription(app, sub + "-stale", call));
    }

    private static AgentChannel newClosedChannel() {
        AgentSocketClient socket = new AgentSocketClient(
            path -> {
                throw new IOException("socket unavailable");
            },
            System::nanoTime
        );
        return new AgentChannel(new ChannelPolicy(), socket);
    }

    @Test
    public void optionalOwnerHeadersAreCheckedAsAPairAndNeverForwarded() throws Exception {
        var session = new AlphaAgentService.Session(7L, "a".repeat(64));
        var headers = new JSONObject().put("X-Alpha-Owner-Scope", session.ownerScope());
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(headers.toString(), session));
        headers.put("x-alpha-owner-epoch", "7").put("x-elizaos-client-id", "visible");
        assertEquals(Map.of("x-elizaos-client-id", "visible"), AlphaAgentBrokerService.parseHeaders(headers.toString(), session));
        headers.put("x-alpha-owner-epoch", "8");
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(headers.toString(), session));
        headers.put("x-alpha-owner-epoch", "7").put("X-Alpha-Owner-Scope", "b".repeat(64));
        assertEquals(null, AlphaAgentBrokerService.parseHeaders(headers.toString(), session));
        assertEquals(Map.of(), AlphaAgentBrokerService.parseHeaders("{}", session));
        assertEquals(null, AlphaAgentBrokerService.parseHeaders("{", session));
    }

    private CompletableFuture<String> turn(AlphaAgentBrokerService service, String id) {
        CompletableFuture<String> result = new CompletableFuture<>();
        service.executeRequestForTest("pkg:1", id, "POST",
            "/api/conversations/11111111-2222-4333-8444-555555555555/messages", new byte[0], "{}",
            new IAlphaRequestCallback.Stub() {
                @Override public void onResponse(String call, int status, byte[] body, ParcelFileDescriptor fd) {
                    result.complete("response");
                }
                @Override public void onError(String call, String code, String message) {
                    result.complete(code.isEmpty() ? message : code);
                }
            });
        return result;
    }

    @Test
    public void duplicateAbortAndResidentSwitchDuringTurnPreparationCannotReplaceOrSendTheOriginal() throws Exception {
        var channel = newClosedChannel();
        assertTrue(channel.open(7L, "local", Path.of("/tmp/broker.sock")));
        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        service.setChannelSupplierForTest(() -> channel);
        var opening = new CountDownLatch(2);
        var resume = new CountDownLatch(1);
        service.setMapsRelayOpenerForTest((c, id, headers) -> {
            opening.countDown();
            try {
                assertTrue(resume.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return null;
        });
        try {
            var first = turn(service, "first");
            var second = turn(service, "second");
            assertTrue(opening.await(3, TimeUnit.SECONDS));
            assertEquals("IdInUse", turn(service, "first").get(3, TimeUnit.SECONDS));
            assertTrue(service.abortForTest("pkg:1", "first"));
            assertEquals("ABORTED", first.get(3, TimeUnit.SECONDS));
            assertTrue(channel.retire(7L));
            assertTrue(channel.open(8L, "replacement", Path.of("/tmp/broker.sock")));
            resume.countDown();
            assertEquals("NotReady", second.get(3, TimeUnit.SECONDS));
        } finally {
            resume.countDown();
            service.onDestroy();
            channel.retire(channel.policy().servingEpoch());
        }
    }

    @Test
    public void brokerRejectsARequestFromAnEarlierOwnerBeforeOpeningARelay() throws Exception {
        var channel = newClosedChannel();
        assertTrue(channel.open(7L, "local", Path.of("/tmp/broker.sock")));
        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        service.setChannelSupplierForTest(() -> channel);
        var relays = new AtomicInteger();
        service.setMapsRelayOpenerForTest((c, id, headers) -> {
            relays.incrementAndGet();
            return null;
        });
        var settled = new CountDownLatch(1);
        var errorCode = new AtomicReference<String>();
        var headers = new JSONObject().put("X-Alpha-Owner-Scope", "b".repeat(64)).put("X-Alpha-Owner-Epoch", "7");
        try {
            service.executeRequestForTest("pkg:1", "old", "POST",
                "/api/conversations/11111111-2222-4333-8444-555555555555/messages", new byte[0], headers.toString(),
                new IAlphaRequestCallback.Stub() {
                    @Override public void onResponse(String id, int status, byte[] body, ParcelFileDescriptor fd) {
                        settled.countDown();
                    }
                    @Override public void onError(String id, String code, String message) {
                        errorCode.set(code);
                        settled.countDown();
                    }
                });
            assertTrue(settled.await(3, TimeUnit.SECONDS));
            assertEquals("NotReady", errorCode.get());
            assertEquals(0, relays.get());
        } finally {
            service.onDestroy();
            channel.retire(7L);
        }
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    public void aSingleStreamFrameCannotCrossAnAccountSwitchOrResidentRestartBetweenBinderSlices() throws Exception {
        var original = new AlphaAgentService.Session(7L, "a".repeat(64));
        assertSplitReply(original, original);
        assertSplitReply(original, null);
        assertSplitReply(original, new AlphaAgentService.Session(original.epoch(), "b".repeat(64)));
        assertSplitReply(original, new AlphaAgentService.Session(8L, original.ownerScope()));
    }

    private void assertSplitReply(AlphaAgentService.Session original, AlphaAgentService.Session next) throws Exception {
        String path = "/api/conversations/11111111-2222-4333-8444-555555555555/messages/stream";
        var policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(ChannelPolicy.CallerKind.RENDERER,
            "[{\"method\":\"POST\",\"path\":\"" + path + "\",\"stream\":true}]"));
        int limit = AlphaIpcContract.MAX_STREAM_CHUNK_BYTES;
        String body = Base64.getEncoder().encodeToString(new byte[limit + 1]);
        String frames = "{\"id\":\"reply\",\"stream\":\"response\",\"status\":200}\n"
            + "{\"id\":\"reply\",\"stream\":\"chunk\",\"dataBase64\":\"" + body + "\"}\n"
            + "{\"id\":\"reply\",\"stream\":\"complete\"}\n";
        var socket = new AgentSocketClient(ignored -> new AgentSocketClient.Link() {
            @Override public InputStream input() { return new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8)); }
            @Override public OutputStream output() { return OutputStream.nullOutputStream(); }
            @Override public void close() {}
        }, System::nanoTime);
        var channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(original.epoch(), "local", Path.of("/tmp/broker.sock")));
        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        var live = new AtomicReference<>(original);
        service.setChannelSupplierForTest(() -> channel);
        service.setSessionSupplierForTest(live::get);
        service.setMapsRelayOpenerForTest((c, id, headers) -> null);
        var bytes = new AtomicInteger();
        var end = new CompletableFuture<String>();
        try {
            service.executeStreamForTest("pkg:1", "reply", "POST", path, new byte[0], "{}",
                new IAlphaStreamCallback.Stub() {
                    @Override public void onHead(String id, long index, int status, String headers) {}
                    @Override public void onChunk(String id, long index, byte[] data) {
                        bytes.addAndGet(data.length);
                        live.set(next);
                    }
                    @Override public void onEnd(String id, String kind, String code) { end.complete(kind + code); }
                });
            boolean unchanged = original.equals(next);
            assertEquals(unchanged ? "end" : "failedNotReady", end.get(5, TimeUnit.SECONDS));
            assertEquals(unchanged ? limit + 1 : limit, bytes.get());
            assertTrue(policy.pending().isEmpty());
        } finally {
            service.onDestroy();
            channel.retire(original.epoch());
        }
    }

    @Test
    public void brokerTriggersResidentAgentStartWhenChannelIsNotReady() throws Exception {
        AgentChannel closedChannel = newClosedChannel();
        AlphaAgentBrokerService service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        AtomicInteger startCalls = new AtomicInteger(0);
        service.setChannelSupplierForTest(() -> closedChannel);
        service.setEnsureAgentStartedForTest(startCalls::incrementAndGet);

        CountDownLatch settled = new CountDownLatch(1);
        AtomicReference<String> errorCode = new AtomicReference<>();
        IAlphaRequestCallback cb = new IAlphaRequestCallback.Stub() {
            @Override public void onResponse(String callId, int status, byte[] inlineBody, ParcelFileDescriptor bodyFd) {
                settled.countDown();
            }

            @Override public void onError(String callId, String code, String message) {
                errorCode.set(code);
                settled.countDown();
            }
        };

        service.executeRequestForTest("pkg:1", "call-1", "GET", "/api/conversations", new byte[0], "{}", cb);
        assertTrue(settled.await(3, TimeUnit.SECONDS));
        assertEquals("NotReady", errorCode.get());
        assertEquals(1, startCalls.get());
    }

    @Test
    public void brokerTriggersResidentAgentStartOnStreamWhenChannelIsNotReady() throws Exception {
        AgentChannel closedChannel = newClosedChannel();
        AlphaAgentBrokerService service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        AtomicInteger startCalls = new AtomicInteger(0);
        service.setChannelSupplierForTest(() -> closedChannel);
        service.setEnsureAgentStartedForTest(startCalls::incrementAndGet);

        CountDownLatch settled = new CountDownLatch(1);
        AtomicReference<String> errorCode = new AtomicReference<>();
        IAlphaStreamCallback cb = new IAlphaStreamCallback.Stub() {
            @Override public void onHead(String callId, long index, int status, String headersJson) {}

            @Override public void onChunk(String callId, long index, byte[] chunk) {}

            @Override public void onEnd(String callId, String kind, String failCode) {
                errorCode.set(failCode);
                settled.countDown();
            }
        };

        service.executeStreamForTest("pkg:1", "call-2", "POST", "/api/conversations/c1/messages/stream", new byte[0], "{}", cb);
        assertTrue(settled.await(3, TimeUnit.SECONDS));
        assertEquals("NotReady", errorCode.get());
        assertEquals(1, startCalls.get());
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test
    public void oneSlowWakeDoesNotExhaustRequestWorkersOrPreventAnotherAttempt() throws Exception {
        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        var closed = newClosedChannel();
        service.setChannelSupplierForTest(() -> closed);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        service.setEnsureAgentStartedForTest(() -> {
            attempts.incrementAndGet();
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Start deferred");
        });
        try {
            var first = turn(service, "first");
            assertTrue(started.await(3, TimeUnit.SECONDS));
            for (int poll = 0; poll < 160; poll++) service.statusAndEnsureStarted();
            assertEquals("NotReady", turn(service, "during").get(3, TimeUnit.SECONDS));
            assertEquals(1, attempts.get());
            release.countDown();
            assertEquals("NotReady", first.get(3, TimeUnit.SECONDS));
            assertEquals("NotReady", turn(service, "retry").get(3, TimeUnit.SECONDS));
            assertEquals(2, attempts.get());
        } finally {
            release.countDown();
            service.onDestroy();
        }
    }

    @Test
    public void brokerTriggersResidentAgentStartOnStatusQueryWhenNotReady() throws Exception {
        AgentChannel closedChannel = newClosedChannel();
        AlphaAgentBrokerService service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        CountDownLatch statusStart = new CountDownLatch(1);
        service.setChannelSupplierForTest(() -> closedChannel);
        service.setEnsureAgentStartedForTest(statusStart::countDown);
        try {
            String statusJson = service.statusAndEnsureStarted();
            assertTrue(statusJson.contains("state"));
            assertTrue(statusStart.await(3, TimeUnit.SECONDS));
        } finally {
            service.onDestroy();
        }
    }

    @Test
    public void brokerTriggersResidentAgentStartOnStatusSubscriptionWhenNotReady() throws Exception {
        AgentChannel closedChannel = newClosedChannel();
        AlphaAgentBrokerService service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        service.setChannelSupplierForTest(() -> closedChannel);
        CountDownLatch subStart = new CountDownLatch(1);
        CountDownLatch subEvent = new CountDownLatch(1);
        service.setEnsureAgentStartedForTest(subStart::countDown);
        IAlphaEventCallback eventCb = new IAlphaEventCallback.Stub() {
            @Override public void onEvent(String subId, long seq, String payloadJson) {
                subEvent.countDown();
            }

            @Override public void onEnd(String subId, String kind, String failCode) {}
        };
        try {
            service.subscribeStatusForTest("ai.alphacompute.native.signal:10", "sub-1", eventCb);
            assertTrue(subEvent.await(3, TimeUnit.SECONDS));
            assertTrue(subStart.await(3, TimeUnit.SECONDS));
        } finally {
            service.onDestroy();
        }
    }
}

package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.signal.SignalDeviceSync;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.alphacompute.ipc.IAlphaStreamCallback;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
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
public final class AlphaAgentBrokerSignalSyncTest {
    @Test public void nativeImagesAreScopedToTheSignalListOnly() {
        String app = "ai.alphacompute.native.signal";
        String path = "/api/signal/account/chats";
        assertTrue(AlphaAgentBrokerService.nativeSignalList(app, "GET", path + "?limit=50"));
        assertTrue(!AlphaAgentBrokerService.nativeSignalList(app, "GET", path + "/messages"));
        assertTrue(!AlphaAgentBrokerService.nativeSignalList(app, "POST", path));
        assertTrue(!AlphaAgentBrokerService.nativeSignalList("ai.alphacompute.native.telegram", "GET", path));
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

    private static final String SIGNAL = "ai.alphacompute.native.signal";
    private static final String SYNC = "/api/signal/account/sync";
    private static final String SESSION = "{\"X-Alpha-Owner-Scope\":\"" + "a".repeat(64) + "\",\"X-Alpha-Owner-Epoch\":\"7\"}";

    private static CompletableFuture<String> sync(AlphaAgentBrokerService service, String caller, String id, String method,
                                                   String route, String body, String session) {
        var result = new CompletableFuture<String>();
        service.executeRequestForTest(caller, id, method, route, body.getBytes(StandardCharsets.UTF_8), session,
            new IAlphaRequestCallback.Stub() {
                @Override public void onResponse(String call, int status, byte[] bytes, ParcelFileDescriptor fd) {
                    result.complete(status + " " + new String(bytes, StandardCharsets.UTF_8));
                }
                @Override public void onError(String call, String code, String message) {
                    result.complete(code.isEmpty() ? message : code);
                }
            });
        return result;
    }

    @Test
    public void phoneSyncOnlyAcceptsTheOwnerBoundSignalUnaryRouteWithAnEmptyObject() throws Exception {
        var channel = newClosedChannel();
        assertTrue(channel.open(7L, "local", Path.of("/tmp/broker.sock")));
        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        service.setChannelSupplierForTest(() -> channel);
        var sends = new AtomicInteger();
        var next = new AtomicReference<>(SignalDeviceSync.Result.REQUESTED);
        service.setSignalSyncForTest(owner -> current -> {
            assertEquals(7L, owner.epoch());
            assertEquals("a".repeat(64), owner.ownerScope());
            assertTrue(current.getAsBoolean());
            sends.incrementAndGet();
            return next.get();
        });
        try {
            assertEquals("RouteRefused", sync(service, "ai.alphacompute.native.assistant", "wrong", "POST", SYNC, "{}", SESSION).get(3, TimeUnit.SECONDS));
            assertEquals("RouteRefused", sync(service, SIGNAL, "get", "GET", SYNC, "{}", SESSION).get(3, TimeUnit.SECONDS));
            assertEquals("RouteRefused", sync(service, SIGNAL, "extra", "POST", SYNC + "?other", "{}", SESSION).get(3, TimeUnit.SECONDS));
            assertEquals("RouteRefused", sync(service, SIGNAL, "body", "POST", SYNC, "{\"chat\":123}", SESSION).get(3, TimeUnit.SECONDS));
            var stream = new CompletableFuture<String>();
            service.executeStreamForTest(SIGNAL, "stream", "POST", SYNC, "{}".getBytes(StandardCharsets.UTF_8), SESSION,
                new IAlphaStreamCallback.Stub() {
                    @Override public void onHead(String id, long index, int status, String headers) {}
                    @Override public void onChunk(String id, long index, byte[] chunk) {}
                    @Override public void onEnd(String id, String kind, String cause) { stream.complete(cause); }
                });
            assertEquals("RouteRefused", stream.get(3, TimeUnit.SECONDS));
            for (String invalid : java.util.List.of("{}", "{", SESSION.replace('7', '8'), SESSION.replace("a".repeat(64), "b".repeat(64)))) {
                assertEquals("NotReady", sync(service, SIGNAL, "owner", "POST", SYNC, "{}", invalid).get(3, TimeUnit.SECONDS));
            }
            assertEquals(0, sends.get());
            String reply = sync(service, SIGNAL, "valid", "POST", SYNC, "{}", SESSION).get(3, TimeUnit.SECONDS);
            assertTrue(reply.startsWith("200 "));
            assertTrue(new JSONObject(reply.substring(4)).getBoolean("requested"));
            assertEquals(1, sends.get());
            next.set(SignalDeviceSync.Result.PRIMARY);
            String primary = sync(service, SIGNAL, "primary", "POST", SYNC, "{}", SESSION).get(3, TimeUnit.SECONDS);
            assertTrue(primary.startsWith("200 "));
            assertEquals(false, new JSONObject(primary.substring(4)).getBoolean("requested"));
            for (var result : java.util.List.of(SignalDeviceSync.Result.OFFLINE,
                    SignalDeviceSync.Result.UNCONFIRMED, SignalDeviceSync.Result.BUSY, SignalDeviceSync.Result.NOT_LINKED)) {
                next.set(result);
                String outcome = sync(service, SIGNAL, "failed", "POST", SYNC, "{}", SESSION).get(3, TimeUnit.SECONDS);
                assertTrue(outcome, outcome.contains("\"ok\":false"));
                if (result == SignalDeviceSync.Result.BUSY) {
                    assertTrue(outcome.startsWith("429 "));
                    assertEquals("RATE_LIMITED", new JSONObject(outcome.substring(4)).getString("code"));
                }
                assertTrue(outcome, outcome.startsWith("4") || outcome.startsWith("5"));
            }
        } finally {
            service.onDestroy();
            channel.retire(7L);
        }
    }

    @Test
    public void interruptedSyncCannotReturnAReceiptAfterAbortOrEpochChange() throws Exception {
        var channel = newClosedChannel();
        assertTrue(channel.open(7L, "local", Path.of("/tmp/broker.sock")));
        var service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        service.setChannelSupplierForTest(() -> channel);
        var dispatched = new CountDownLatch(2);
        var resume = new CountDownLatch(1);
        var revoked = new CountDownLatch(2);
        service.setSignalSyncForTest(owner -> current -> {
            dispatched.countDown();
            try {
                if (!resume.await(5, TimeUnit.SECONDS)) return SignalDeviceSync.Result.UNCONFIRMED;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            if (!current.getAsBoolean()) revoked.countDown();
            return SignalDeviceSync.Result.REQUESTED;
        });
        try {
            var cancelled = sync(service, SIGNAL, "first", "POST", SYNC, "{}", SESSION);
            var stale = sync(service, SIGNAL, "second", "POST", SYNC, "{}", SESSION);
            assertTrue(dispatched.await(3, TimeUnit.SECONDS));
            assertTrue(service.abortForTest(SIGNAL, "first"));
            assertEquals("ABORTED", cancelled.get(3, TimeUnit.SECONDS));
            assertTrue(channel.retire(7L));
            assertTrue(channel.open(8L, "replacement", Path.of("/tmp/broker.sock")));
            resume.countDown();
            assertEquals("NotReady", stale.get(3, TimeUnit.SECONDS));
            assertTrue(revoked.await(3, TimeUnit.SECONDS));
        } finally {
            resume.countDown();
            service.onDestroy();
            channel.retire(channel.policy().servingEpoch());
        }
    }
}

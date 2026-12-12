package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.signal.AlphaSignalBridge;
import ai.alphacompute.alphaphone.signal.SignalClientEngine;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaAgentBrokerSignalSyncTest {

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
    public void brokerInterceptsSignalAccountSyncWithRateLimitAndCallerGuard() throws Exception {
        AgentChannel closedChannel = newClosedChannel();
        AlphaAgentBrokerService service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        AtomicInteger startCalls = new AtomicInteger(0);
        service.setChannelSupplierForTest(() -> closedChannel);
        service.setEnsureAgentStartedForTest(startCalls::incrementAndGet);

        AtomicInteger syncCalls = new AtomicInteger(0);
        AlphaSignalBridge bridge = new AlphaSignalBridge(new SignalClientEngine.SignalBackend() {
            @Override public JSONObject status() throws JSONException {
                return new JSONObject().put("ok", true);
            }

            @Override public JSONObject startLinking(String deviceName, int timeoutMs) throws JSONException {
                return new JSONObject().put("ok", true);
            }

            @Override public JSONObject listChats(int limit) throws JSONException {
                return new JSONObject().put("ok", true);
            }

            @Override public JSONObject listMessages(String chatId, int limit, long beforeMs) throws JSONException {
                return new JSONObject().put("ok", true);
            }

            @Override public JSONObject searchMessages(String query, int limit) throws JSONException {
                return new JSONObject().put("ok", true);
            }

            @Override public JSONObject sendMessage(String chatId, String text) throws JSONException {
                return new JSONObject().put("ok", true);
            }

            @Override public JSONObject requestSync() throws SignalClientEngine.BridgeException, JSONException {
                if (syncCalls.getAndIncrement() > 0) {
                    throw new SignalClientEngine.BridgeException(429, "Too Many Requests", "RATE_LIMITED", "Signal sync was already requested recently");
                }
                return new JSONObject().put("ok", true).put("requested", true).put("chatCount", 0);
            }

            @Override public JSONObject disconnect(boolean wipe) throws JSONException {
                return new JSONObject().put("ok", true);
            }

            @Override public void close() {}
        });
        service.setSignalSyncHandlerForTest(bridge::requestSyncDirect);

        AtomicInteger status1 = new AtomicInteger(-1);
        AtomicReference<String> body1 = new AtomicReference<>();
        CountDownLatch latch1 = new CountDownLatch(1);
        service.executeRequestForTest(
            "ipc-ai.alphacompute.native.signal-101",
            "sync-1",
            "POST",
            "/api/signal/account/sync",
            new byte[0],
            "{}",
            new IAlphaRequestCallback.Stub() {
                @Override public void onResponse(String callId, int status, byte[] inlineBody, ParcelFileDescriptor bodyFd) {
                    status1.set(status);
                    body1.set(new String(inlineBody, StandardCharsets.UTF_8));
                    latch1.countDown();
                }

                @Override public void onError(String callId, String code, String message) {
                    latch1.countDown();
                }
            }
        );
        assertTrue(latch1.await(3, TimeUnit.SECONDS));
        assertEquals(200, status1.get());
        assertTrue(new JSONObject(body1.get()).getBoolean("requested"));
        assertEquals(0, startCalls.get());

        AtomicInteger status2 = new AtomicInteger(-1);
        AtomicReference<String> body2 = new AtomicReference<>();
        CountDownLatch latch2 = new CountDownLatch(1);
        service.executeRequestForTest(
            "ipc-ai.alphacompute.native.signal-101",
            "sync-2",
            "POST",
            "/api/signal/account/sync",
            new byte[0],
            "{}",
            new IAlphaRequestCallback.Stub() {
                @Override public void onResponse(String callId, int status, byte[] inlineBody, ParcelFileDescriptor bodyFd) {
                    status2.set(status);
                    body2.set(new String(inlineBody, StandardCharsets.UTF_8));
                    latch2.countDown();
                }

                @Override public void onError(String callId, String code, String message) {
                    latch2.countDown();
                }
            }
        );
        assertTrue(latch2.await(3, TimeUnit.SECONDS));
        assertEquals(429, status2.get());
        assertEquals("RATE_LIMITED", new JSONObject(body2.get()).getString("code"));

        AtomicInteger statusGet = new AtomicInteger(-1);
        CountDownLatch latchGet = new CountDownLatch(1);
        service.executeRequestForTest(
            "ipc-ai.alphacompute.native.signal-101",
            "sync-get",
            "GET",
            "/api/signal/account/sync",
            new byte[0],
            "{}",
            new IAlphaRequestCallback.Stub() {
                @Override public void onResponse(String callId, int status, byte[] inlineBody, ParcelFileDescriptor bodyFd) {
                    statusGet.set(status);
                    latchGet.countDown();
                }

                @Override public void onError(String callId, String code, String message) {
                    latchGet.countDown();
                }
            }
        );
        assertTrue(latchGet.await(3, TimeUnit.SECONDS));
        assertEquals(405, statusGet.get());

        AtomicReference<String> nonSignalError = new AtomicReference<>();
        CountDownLatch latchOther = new CountDownLatch(1);
        service.executeRequestForTest(
            "ipc-ai.alphacompute.native.slack-202",
            "sync-other",
            "POST",
            "/api/signal/account/sync",
            new byte[0],
            "{}",
            new IAlphaRequestCallback.Stub() {
                @Override public void onResponse(String callId, int status, byte[] inlineBody, ParcelFileDescriptor bodyFd) {
                    latchOther.countDown();
                }

                @Override public void onError(String callId, String code, String message) {
                    nonSignalError.set(code);
                    latchOther.countDown();
                }
            }
        );
        assertTrue(latchOther.await(3, TimeUnit.SECONDS));
        assertEquals("RouteRefused", nonSignalError.get());
    }
}

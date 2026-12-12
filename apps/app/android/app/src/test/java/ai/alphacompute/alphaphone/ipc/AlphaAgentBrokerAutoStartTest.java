package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaRequestCallback;
import ai.alphacompute.ipc.IAlphaStreamCallback;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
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
        assertTrue(startCalls.get() >= 1);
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
        assertTrue(startCalls.get() >= 1);
    }

    @Test
    public void brokerTriggersResidentAgentStartOnStatusQueryAndSubscriptionWhenNotReady() throws Exception {
        AgentChannel closedChannel = newClosedChannel();
        AlphaAgentBrokerService service = Robolectric.buildService(AlphaAgentBrokerService.class).get();
        CountDownLatch statusStart = new CountDownLatch(1);
        service.setChannelSupplierForTest(() -> closedChannel);
        service.setEnsureAgentStartedForTest(statusStart::countDown);

        String statusJson = service.getStatusJsonForTest();
        assertTrue(statusJson.contains("state"));
        assertTrue(statusStart.await(3, TimeUnit.SECONDS));

        CountDownLatch subStart = new CountDownLatch(1);
        CountDownLatch subEvent = new CountDownLatch(1);
        service.setEnsureAgentStartedForTest(subStart::countDown);
        IAlphaEventCallback eventCb = new IAlphaEventCallback.Stub() {
            @Override public void onEvent(String subId, long seq, String payloadJson) {
                subEvent.countDown();
            }

            @Override public void onEnd(String subId, String kind, String failCode) {}
        };
        service.subscribeStatusForTest("ai.alphacompute.native.signal:10", "sub-1", eventCb);
        assertTrue(subEvent.await(3, TimeUnit.SECONDS));
        assertTrue(subStart.await(3, TimeUnit.SECONDS));
    }
}

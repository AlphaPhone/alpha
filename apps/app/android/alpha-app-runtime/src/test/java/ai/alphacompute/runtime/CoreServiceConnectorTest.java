package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;
import java.io.FileDescriptor;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public final class CoreServiceConnectorTest {
    private interface FakeService extends IInterface {
        String id();
    }

    private static final class FakeBinder implements IBinder {
        private final String id;
        private final AtomicBoolean alive = new AtomicBoolean(true);
        private final List<DeathRecipient> recipients = new CopyOnWriteArrayList<>();

        FakeBinder(String id) {
            this.id = id;
        }

        void die() {
            alive.set(false);
            for (DeathRecipient recipient : recipients) {
                recipient.binderDied();
            }
        }

        @Override public String getInterfaceDescriptor() { return id; }
        @Override public boolean pingBinder() { return alive.get(); }
        @Override public boolean isBinderAlive() { return alive.get(); }
        @Override public IInterface queryLocalInterface(String descriptor) { return null; }
        @Override public void dump(FileDescriptor fd, String[] args) {}
        @Override public void dumpAsync(FileDescriptor fd, String[] args) {}
        @Override public boolean transact(int code, Parcel data, Parcel reply, int flags) { return false; }

        @Override public void linkToDeath(DeathRecipient recipient, int flags) throws RemoteException {
            if (!alive.get()) throw new RemoteException("dead");
            recipients.add(recipient);
        }

        @Override public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
            return recipients.remove(recipient);
        }
    }

    private static FakeService wrap(IBinder binder) {
        FakeBinder fake = (FakeBinder) binder;
        return new FakeService() {
            @Override public IBinder asBinder() { return fake; }
            @Override public String id() { return fake.id; }
        };
    }

    private static final class FakeTransport implements CoreServiceConnector.Transport {
        final AtomicBoolean coreSignature = new AtomicBoolean(true);
        final AtomicBoolean mainThread = new AtomicBoolean(false);
        final AtomicInteger bindCalls = new AtomicInteger();
        final AtomicInteger unbindCalls = new AtomicInteger();
        final AtomicReference<ServiceConnection> lastConnection = new AtomicReference<>();
        volatile BindHandler onBind;

        @FunctionalInterface
        interface BindHandler {
            boolean handle(ServiceConnection connection, int attempt);
        }

        @Override public boolean hasCoreSignature() { return coreSignature.get(); }
        @Override public boolean isMainThread() { return mainThread.get(); }

        @Override public boolean bindService(ServiceConnection connection) {
            int attempt = bindCalls.incrementAndGet();
            lastConnection.set(connection);
            BindHandler handler = onBind;
            return handler == null || handler.handle(connection, attempt);
        }

        @Override public void unbindService(ServiceConnection connection) {
            unbindCalls.incrementAndGet();
        }
    }

    @Test public void bindingDiedWakesWaitingConnectAndAllowsCleanRebind() throws Exception {
        FakeTransport transport = new FakeTransport();
        CountDownLatch firstBindEntered = new CountDownLatch(1);
        FakeBinder healthy = new FakeBinder("healthy-2");
        transport.onBind = (conn, attempt) -> {
            if (attempt == 1) {
                firstBindEntered.countDown();
                return true;
            }
            conn.onServiceConnected(null, healthy);
            return true;
        };

        CoreServiceConnector<FakeService> connector = new CoreServiceConnector<>(transport, CoreServiceConnectorTest::wrap);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Future<FakeService> first = exec.submit(() -> connector.connect(5_000L));
            assertTrue(firstBindEntered.await(2, TimeUnit.SECONDS));
            transport.lastConnection.get().onBindingDied(null);
            assertNull(first.get(2, TimeUnit.SECONDS));
            assertEquals(1, transport.unbindCalls.get());

            FakeService second = connector.connect(1_000L);
            assertNotNull(second);
            assertEquals("healthy-2", second.id());
            assertEquals(2, transport.bindCalls.get());
        } finally {
            connector.close();
            exec.shutdownNow();
        }
    }

    @Test public void nullBindingUnbindsAndAllowsSubsequentWarmUpAndConnect() {
        FakeTransport transport = new FakeTransport();
        FakeBinder recovered = new FakeBinder("recovered");
        transport.onBind = (conn, attempt) -> {
            if (attempt == 1) {
                conn.onNullBinding(null);
                return true;
            }
            conn.onServiceConnected(null, recovered);
            return true;
        };

        CoreServiceConnector<FakeService> connector = new CoreServiceConnector<>(transport, CoreServiceConnectorTest::wrap);
        try {
            assertNull(connector.connect(500L));
            assertEquals(1, transport.unbindCalls.get());

            connector.warmUp();
            assertEquals(2, transport.bindCalls.get());
            FakeService service = connector.peekConnected();
            assertNotNull(service);
            assertEquals("recovered", service.id());
        } finally {
            connector.close();
        }
    }

    @Test public void connectTimeoutReleasesStalledBindForSubsequentAttempt() {
        FakeTransport transport = new FakeTransport();
        FakeBinder secondBinder = new FakeBinder("after-timeout");
        transport.onBind = (conn, attempt) -> {
            if (attempt == 1) {
                return true;
            }
            conn.onServiceConnected(null, secondBinder);
            return true;
        };

        CoreServiceConnector<FakeService> connector = new CoreServiceConnector<>(transport, CoreServiceConnectorTest::wrap);
        try {
            assertNull(connector.connect(100L));
            assertEquals(1, transport.bindCalls.get());
            assertEquals(1, transport.unbindCalls.get());

            FakeService recovered = connector.connect(500L);
            assertNotNull(recovered);
            assertEquals("after-timeout", recovered.id());
            assertEquals(2, transport.bindCalls.get());
        } finally {
            connector.close();
        }
    }

    // spec/app/shell/index.md, "The phone says what it admits, and an app it no longer admits leaves the trail"
    @Test public void aTimedOutImageReadCanObserveCoreArriveAndLeaveWithoutRepeatingTheCall() {
        FakeTransport transport = new FakeTransport();
        CoreServiceConnector<FakeService> connector = new CoreServiceConnector<>(transport, CoreServiceConnectorTest::wrap);
        List<Runnable> pending = new CopyOnWriteArrayList<>();
        List<String> observed = new CopyOnWriteArrayList<>();
        connector.followAvailability(() -> pending.add(() -> {
            FakeService service = connector.peekConnected();
            observed.add(service == null ? "unavailable" : service.id());
        }));
        connector.warmUp();
        ServiceConnection binding = transport.lastConnection.get();
        try {
            assertNull(connector.connect(100L));
            assertEquals(0, transport.unbindCalls.get());
            assertTrue(pending.isEmpty());

            binding.onServiceConnected(null, new FakeBinder("ready"));
            pending.remove(0).run();
            binding.onServiceDisconnected(null);
            pending.remove(0).run();
            binding.onServiceConnected(null, new FakeBinder("recovered"));
            pending.remove(0).run();
            assertEquals(List.of("ready", "unavailable", "recovered"), observed);
            assertEquals(1, transport.bindCalls.get());
        } finally {
            connector.close();
        }
        binding.onServiceConnected(null, new FakeBinder("late"));
        assertTrue(pending.isEmpty());
        assertNull(connector.peekConnected());
        assertEquals(1, transport.unbindCalls.get());
    }

    @Test public void staleDeathRecipientDoesNotClobberNewerLiveBinder() {
        FakeTransport transport = new FakeTransport();
        FakeBinder first = new FakeBinder("first");
        FakeBinder second = new FakeBinder("second");
        transport.onBind = (conn, attempt) -> {
            conn.onServiceConnected(null, first);
            return true;
        };

        CoreServiceConnector<FakeService> connector = new CoreServiceConnector<>(transport, CoreServiceConnectorTest::wrap);
        try {
            FakeService firstProxy = connector.connect(500L);
            assertNotNull(firstProxy);
            assertEquals("first", firstProxy.id());

            transport.lastConnection.get().onServiceConnected(null, second);
            FakeService secondProxy = connector.peekConnected();
            assertNotNull(secondProxy);
            assertEquals("second", secondProxy.id());

            first.die();
            assertSame(secondProxy, connector.peekConnected());
            assertEquals(0, transport.unbindCalls.get());
        } finally {
            connector.close();
        }
    }

    @Test public void invalidateClearsMatchingProxyOnlyAndPeekNeverBinds() {
        FakeTransport transport = new FakeTransport();
        FakeBinder first = new FakeBinder("first");
        FakeBinder second = new FakeBinder("second");
        transport.onBind = (conn, attempt) -> {
            conn.onServiceConnected(null, attempt == 1 ? first : second);
            return true;
        };

        CoreServiceConnector<FakeService> connector = new CoreServiceConnector<>(transport, CoreServiceConnectorTest::wrap);
        try {
            assertNull(connector.peekConnected());
            assertEquals(0, transport.bindCalls.get());

            FakeService proxy1 = connector.connect(500L);
            assertNotNull(proxy1);
            assertSame(proxy1, connector.peekConnected());

            FakeService unrelated = wrap(new FakeBinder("other"));
            connector.invalidate(unrelated);
            assertSame(proxy1, connector.peekConnected());

            connector.invalidate(proxy1);
            assertNull(connector.peekConnected());
            assertEquals(1, transport.unbindCalls.get());

            FakeService proxy2 = connector.connect(500L);
            assertNotNull(proxy2);
            assertEquals("second", proxy2.id());
            assertEquals(2, transport.bindCalls.get());
        } finally {
            connector.close();
        }
    }

    @Test public void closeDuringInFlightBindUnbindsImmediatelyOnReturn() throws Exception {
        FakeTransport transport = new FakeTransport();
        CountDownLatch insideBind = new CountDownLatch(1);
        CountDownLatch finishBind = new CountDownLatch(1);
        transport.onBind = (conn, attempt) -> {
            insideBind.countDown();
            try {
                finishBind.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return true;
        };

        CoreServiceConnector<FakeService> connector = new CoreServiceConnector<>(transport, CoreServiceConnectorTest::wrap);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Future<FakeService> connectTask = exec.submit(() -> connector.connect(2_000L));
            assertTrue(insideBind.await(2, TimeUnit.SECONDS));
            connector.close();
            assertEquals(0, transport.unbindCalls.get());
            finishBind.countDown();
            assertNull(connectTask.get(2, TimeUnit.SECONDS));
            assertEquals(1, transport.unbindCalls.get());
        } finally {
            exec.shutdownNow();
        }
    }

    @Test public void rejectsConnectionWhenSignatureVerificationFails() {
        FakeTransport transport = new FakeTransport();
        transport.coreSignature.set(false);
        CoreServiceConnector<FakeService> connector = new CoreServiceConnector<>(transport, CoreServiceConnectorTest::wrap);
        try {
            connector.warmUp();
            assertNull(connector.connect(200L));
            assertEquals(0, transport.bindCalls.get());
        } finally {
            connector.close();
        }
    }
}

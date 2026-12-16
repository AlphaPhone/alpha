package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.RemoteException;
import java.io.Closeable;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Signature-verified Binder service connector for binding from Alpha suite apps to {@code AlphaCore}. */
public final class CoreServiceConnector<T extends IInterface> implements Closeable {
    private static final long DEFAULT_CONNECT_TIMEOUT_MS = 5_000L;

    interface Transport {
        boolean hasCoreSignature();
        boolean bindService(ServiceConnection connection);
        void unbindService(ServiceConnection connection);
        boolean isMainThread();
    }

    private static final class AndroidTransport implements Transport {
        private final Context context;
        private final String action;

        AndroidTransport(Context context, String action) {
            this.context = context;
            this.action = action;
        }

        @Override public boolean hasCoreSignature() {
            return AlphaIpcContract.hasSameSignatureAsCore(context);
        }

        @Override public boolean bindService(ServiceConnection connection) {
            Intent intent = new Intent(action).setPackage(AlphaIpcContract.CORE_PACKAGE);
            try {
                return context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            } catch (SecurityException | IllegalArgumentException refused) {
                return false;
            }
        }

        @Override public void unbindService(ServiceConnection connection) {
            try {
                context.unbindService(connection);
            } catch (IllegalArgumentException | IllegalStateException ignored) {
            }
        }

        @Override public boolean isMainThread() {
            return Looper.myLooper() == Looper.getMainLooper();
        }
    }

    private final Transport transport;
    private final Function<IBinder, T> converter;
    private final Object lock = new Object();

    private T service;
    private IBinder rawBinder;
    private IBinder.DeathRecipient activeDeathRecipient;
    private boolean bound;
    private boolean binding;
    private boolean closed;
    private long generation;
    private long inBindCallGen = -1L;
    private CountDownLatch pending;
    private Runnable enqueueAvailabilityChange;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            T proxy = binder == null ? null : converter.apply(binder);
            IBinder.DeathRecipient recipient = binder == null ? null : () -> handleBinderDied(binder);
            boolean needUnbind = false;
            synchronized (lock) {
                if (closed) {
                    clearProxyLocked();
                    binding = false;
                    completePendingLocked();
                    needUnbind = takeUnbindOutsideLockLocked();
                } else {
                    clearProxyLocked();
                    if (binder != null && proxy != null) {
                        try {
                            binder.linkToDeath(recipient, 0);
                            rawBinder = binder;
                            service = proxy;
                            activeDeathRecipient = recipient;
                        } catch (RemoteException dead) {
                            clearProxyLocked();
                        }
                    }
                    binding = false;
                    completePendingLocked();
                    if (service != null && enqueueAvailabilityChange != null) enqueueAvailabilityChange.run();
                }
            }
            if (needUnbind) {
                unbindOutsideLock();
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            synchronized (lock) {
                clearProxyLocked();
            }
        }

        @Override public void onBindingDied(ComponentName name) {
            resetDeadBinding();
        }

        @Override public void onNullBinding(ComponentName name) {
            resetDeadBinding();
        }
    };

    public CoreServiceConnector(Context context, String action, Function<IBinder, T> converter) {
        this(
            new AndroidTransport(
                Objects.requireNonNull(context, "context").getApplicationContext(),
                Objects.requireNonNull(action, "action")
            ),
            converter
        );
    }

    CoreServiceConnector(Transport transport, Function<IBinder, T> converter) {
        this.transport = Objects.requireNonNull(transport, "transport");
        this.converter = Objects.requireNonNull(converter, "converter");
    }

    /** Keep a pending bind alive after a caller times out. Only enqueue a fresh read, never repeat a call. */
    void followAvailability(Runnable enqueueChange) {
        synchronized (lock) {
            if (!closed) enqueueAvailabilityChange = Objects.requireNonNull(enqueueChange);
        }
    }

    /** Returns the currently connected verified proxy without initiating a bind or blocking. */
    public T peekConnected() {
        synchronized (lock) {
            if (closed || service == null || rawBinder == null) return null;
            return rawBinder.isBinderAlive() ? service : null;
        }
    }

    /** Returns an active verified Binder proxy, binding to {@code AlphaCore} if necessary. */
    public T connect() {
        return connect(DEFAULT_CONNECT_TIMEOUT_MS);
    }

    /** Returns an active verified Binder proxy within {@code timeoutMs}, or {@code null} when unavailable. */
    public T connect(long timeoutMs) {
        if (!transport.hasCoreSignature()) {
            return null;
        }
        CountDownLatch latch;
        long attemptGen;
        boolean startBind = false;
        boolean unbindStale = false;
        synchronized (lock) {
            if (closed) return null;
            if (service != null && rawBinder != null && rawBinder.isBinderAlive()) {
                return service;
            }
            clearProxyLocked();
            if (pending == null) {
                unbindStale = takeUnbindOutsideLockLocked();
                attemptGen = ++generation;
                pending = new CountDownLatch(1);
                binding = true;
                startBind = true;
            } else {
                attemptGen = generation;
            }
            latch = pending;
        }
        if (unbindStale) {
            unbindOutsideLock();
        }
        if (startBind && !performBind(attemptGen)) {
            return null;
        }
        if (transport.isMainThread()) {
            return peekConnected();
        }
        try {
            latch.await(Math.max(100L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
        boolean unbindTimedOut = false;
        synchronized (lock) {
            if (!closed && service != null && rawBinder != null && rawBinder.isBinderAlive()) {
                return service;
            }
            if (!closed && enqueueAvailabilityChange == null && generation == attemptGen && service == null && pending == latch) {
                generation++;
                binding = false;
                completePendingLocked();
                unbindTimedOut = takeUnbindOutsideLockLocked();
            }
        }
        if (unbindTimedOut) {
            unbindOutsideLock();
        }
        return null;
    }

    /** Proactively triggers asynchronous binding without blocking the calling thread. */
    public void warmUp() {
        if (!transport.hasCoreSignature()) return;
        long attemptGen;
        synchronized (lock) {
            if (closed || bound || binding || pending != null) return;
            attemptGen = ++generation;
            pending = new CountDownLatch(1);
            binding = true;
        }
        performBind(attemptGen);
    }

    /** Invalidates a dead proxy after a {@link android.os.DeadObjectException} so the next {@link #connect} rebinds cleanly. */
    public void invalidate(T failedProxy) {
        boolean needUnbind;
        synchronized (lock) {
            if (failedProxy != null && service != null && service != failedProxy) {
                return;
            }
            clearProxyLocked();
            generation++;
            binding = false;
            completePendingLocked();
            needUnbind = takeUnbindOutsideLockLocked();
        }
        if (needUnbind) {
            unbindOutsideLock();
        }
    }

    @Override public void close() {
        boolean needUnbind;
        synchronized (lock) {
            closed = true;
            enqueueAvailabilityChange = null;
            clearProxyLocked();
            generation++;
            binding = false;
            completePendingLocked();
            needUnbind = takeUnbindOutsideLockLocked();
        }
        if (needUnbind) {
            unbindOutsideLock();
        }
    }

    private boolean performBind(long attemptGen) {
        synchronized (lock) {
            if (closed || generation != attemptGen) {
                return false;
            }
            inBindCallGen = attemptGen;
        }
        boolean started;
        try {
            started = transport.bindService(connection);
        } catch (RuntimeException refused) {
            started = false;
        }
        boolean unbindImmediately = false;
        synchronized (lock) {
            if (inBindCallGen == attemptGen) {
                inBindCallGen = -1L;
            }
            if (!started) {
                if (generation == attemptGen) {
                    binding = false;
                    bound = false;
                    completePendingLocked();
                }
                return false;
            }
            if (closed || generation != attemptGen) {
                bound = false;
                unbindImmediately = true;
            } else {
                bound = true;
            }
        }
        if (unbindImmediately) {
            unbindOutsideLock();
            return false;
        }
        return true;
    }

    private void handleBinderDied(IBinder deadBinder) {
        boolean needUnbind;
        synchronized (lock) {
            if (rawBinder != deadBinder) {
                return;
            }
            clearProxyLocked();
            generation++;
            binding = false;
            completePendingLocked();
            needUnbind = takeUnbindOutsideLockLocked();
        }
        if (needUnbind) {
            unbindOutsideLock();
        }
    }

    private void resetDeadBinding() {
        boolean needUnbind;
        synchronized (lock) {
            clearProxyLocked();
            generation++;
            binding = false;
            completePendingLocked();
            needUnbind = takeUnbindOutsideLockLocked();
        }
        if (needUnbind) {
            unbindOutsideLock();
        }
    }

    private void clearProxyLocked() {
        boolean connected = service != null;
        if (rawBinder != null && activeDeathRecipient != null) {
            try {
                rawBinder.unlinkToDeath(activeDeathRecipient, 0);
            } catch (RuntimeException ignored) {
            }
        }
        rawBinder = null;
        activeDeathRecipient = null;
        service = null;
        if (connected && enqueueAvailabilityChange != null) enqueueAvailabilityChange.run();
    }

    private void completePendingLocked() {
        if (pending != null) {
            pending.countDown();
            pending = null;
        }
    }

    private boolean takeUnbindOutsideLockLocked() {
        if (!bound || inBindCallGen != -1L) {
            return false;
        }
        bound = false;
        return true;
    }

    private void unbindOutsideLock() {
        transport.unbindService(connection);
    }
}

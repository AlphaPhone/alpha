package ai.alphacompute.ipc;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.CancellationSignal;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Telephony;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static ai.alphacompute.ipc.ScheduledMessagesWire.MESSAGES;
import static ai.alphacompute.ipc.ScheduledMessagesWire.Reason.PROVIDER_UNAVAILABLE;
import static ai.alphacompute.ipc.ScheduledMessagesWire.Reason.SCOPE_ENDED;

public final class AlphaScheduledMessagesReader {
    private static final ComponentName READER = new ComponentName(MESSAGES, ScheduledMessagesWire.SERVICE);
    private static final ScheduledMessagesWire.Unavailable ENDED = new ScheduledMessagesWire.Unavailable(SCOPE_ENDED);
    private static final ScheduledMessagesWire.Unavailable UNAVAILABLE = new ScheduledMessagesWire.Unavailable(PROVIDER_UNAVAILABLE);

    private AlphaScheduledMessagesReader() {}

    public static CompletableFuture<ScheduledMessagesWire.Result> read(Context context,
            ScheduledMessagesWire.Window window, BooleanSupplier current, CancellationSignal cancellation) {
        Context app = context.getApplicationContext();
        if (!AlphaIpcContract.CORE_PACKAGE.equals(app.getPackageName()) ||
            !ScheduledMessagesWire.exactCaller(app, Process.myUid(), AlphaIpcContract.CORE_PACKAGE) ||
            !window.valid()) {
            return CompletableFuture.completedFuture(UNAVAILABLE);
        }
        Request request = new Request(app, window, current, cancellation);
        request.start();
        return request.result;
    }

    private static final class Request implements ServiceConnection {
        private final Context context;
        private final ScheduledMessagesWire.Window window;
        private final BooleanSupplier current;
        private final CancellationSignal cancellation;
        private final int roleUid;
        private final long deadline = SystemClock.elapsedRealtime() + ScheduledMessagesWire.TIMEOUT_MS;
        private final AtomicBoolean bound = new AtomicBoolean();
        private final CompletableFuture<ScheduledMessagesWire.Result> result = new CompletableFuture<>();
        private volatile IAlphaScheduledMessagesReader reader;

        private final IAlphaScheduledMessagesScope scope = new IAlphaScheduledMessagesScope.Stub() {
            @Override public boolean current() {
                if (!roleCaller()) return false;
                long identity = Binder.clearCallingIdentity();
                try { return authorized(); }
                finally { Binder.restoreCallingIdentity(identity); }
            }

            @Override public void answered(String encoded) {
                if (!roleCaller()) return;
                long identity = Binder.clearCallingIdentity();
                try {
                    if (!authorized()) {
                        result.complete(ENDED);
                        return;
                    }
                    var decoded = ScheduledMessagesWire.decode(encoded, window);
                    result.complete(authorized() ? decoded : ENDED);
                } finally {
                    Binder.restoreCallingIdentity(identity);
                }
            }
        };

        Request(Context context, ScheduledMessagesWire.Window window, BooleanSupplier current,
                CancellationSignal cancellation) {
            this.context = context;
            this.window = window;
            this.current = current;
            this.cancellation = cancellation;
            this.roleUid = ScheduledMessagesWire.packageUid(context, MESSAGES);
        }

        void start() {
            if (!hasRole()) {
                result.complete(UNAVAILABLE);
                return;
            }
            if (!authorized()) {
                result.complete(ENDED);
                return;
            }
            cancellation.setOnCancelListener(() -> result.complete(ENDED));
            var timeout = ScheduledMessagesWire.expire(deadline, () -> result.complete(ENDED));
            result.whenCompleteAsync((ignored, failed) -> {
                timeout.cancel(false);
                cancellation.setOnCancelListener(null);
                close();
            });
            if (!authorized()) {
                result.complete(ENDED);
                return;
            }
            try {
                if (context.bindService(new Intent().setComponent(READER), this, Context.BIND_AUTO_CREATE)) {
                    bound.set(true);
                    if (result.isDone()) close();
                } else result.complete(UNAVAILABLE);
            } catch (RuntimeException unavailable) {
                result.complete(UNAVAILABLE);
            }
        }

        private boolean hasRole() {
            try {
                return ScheduledMessagesWire.exactCaller(context, roleUid, MESSAGES) &&
                    MESSAGES.equals(Telephony.Sms.getDefaultSmsPackage(context));
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        private boolean roleCaller() {
            return Binder.getCallingUid() == roleUid &&
                ScheduledMessagesWire.exactCaller(context, roleUid, MESSAGES);
        }

        private boolean authorized() {
            try {
                return !result.isDone() && !cancellation.isCanceled() && ScheduledMessagesWire.current(deadline) &&
                    hasRole() && current.getAsBoolean();
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            CompletableFuture.runAsync(() -> connect(name, service));
        }

        private void connect(ComponentName name, IBinder service) {
            if (result.isDone()) return;
            if (!READER.equals(name) || !hasRole()) {
                result.complete(UNAVAILABLE);
                return;
            }
            reader = IAlphaScheduledMessagesReader.Stub.asInterface(service);
            if (reader == null || !authorized()) {
                result.complete(ENDED);
                return;
            }
            try {
                reader.read(window.startAt(), window.endAt(), deadline, scope);
                if (result.isDone()) cancel();
            } catch (RemoteException | RuntimeException unavailable) {
                result.complete(UNAVAILABLE);
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) { result.complete(UNAVAILABLE); }
        @Override public void onBindingDied(ComponentName name) { result.complete(UNAVAILABLE); }
        @Override public void onNullBinding(ComponentName name) { result.complete(UNAVAILABLE); }

        private void cancel() {
            IAlphaScheduledMessagesReader held = reader;
            if (held != null) {
                try { held.cancel(scope); }
                catch (RemoteException | RuntimeException ignored) {}
            }
        }

        private void close() {
            cancel();
            if (bound.compareAndSet(true, false)) {
                try { context.unbindService(this); }
                catch (IllegalArgumentException ignored) {}
            }
        }
    }
}

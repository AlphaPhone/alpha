package ai.alphacompute.suiteapp;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaScheduledMessagesReader;
import ai.alphacompute.ipc.IAlphaScheduledMessagesScope;
import ai.alphacompute.ipc.ScheduledMessagesWire;
import ai.eliza.plugins.messages.ScheduledMessageReader;
import android.Manifest;
import android.app.Service;
import android.app.role.RoleManager;
import android.content.Intent;
import android.os.Binder;
import android.os.CancellationSignal;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.UserManager;
import androidx.core.content.PermissionChecker;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static ai.alphacompute.ipc.ScheduledMessagesWire.Reason.PERMISSION_DENIED;
import static ai.alphacompute.ipc.ScheduledMessagesWire.Reason.PROVIDER_UNAVAILABLE;
import static ai.alphacompute.ipc.ScheduledMessagesWire.Reason.SCOPE_ENDED;

public final class SuiteScheduledMessagesReaderService extends Service {
    private final ExecutorService reads = Executors.newSingleThreadExecutor();
    private final AtomicReference<Read> active = new AtomicReference<>();

    private final IAlphaScheduledMessagesReader.Stub service = new IAlphaScheduledMessagesReader.Stub() {
        @Override public void read(long startAt, long endAt, long deadline, IAlphaScheduledMessagesScope scope) {
            int coreUid = Binder.getCallingUid();
            if (!coreCaller(coreUid) || scope == null) return;
            var window = new ScheduledMessagesWire.Window(startAt, endAt);
            if (!window.valid() || !ScheduledMessagesWire.current(deadline)) {
                answer(scope, new ScheduledMessagesWire.Unavailable(SCOPE_ENDED));
                return;
            }
            Read read = new Read(coreUid, window, deadline, scope);
            if (!active.compareAndSet(null, read)) {
                answer(scope, new ScheduledMessagesWire.Unavailable(PROVIDER_UNAVAILABLE));
                return;
            }
            try {
                read.binder.linkToDeath(read.death, 0);
                reads.execute(read::perform);
            } catch (RemoteException | RuntimeException unavailable) {
                active.compareAndSet(read, null);
                read.cancellation.cancel();
                read.unlink();
                answer(scope, new ScheduledMessagesWire.Unavailable(SCOPE_ENDED));
            }
        }

        @Override public void cancel(IAlphaScheduledMessagesScope scope) {
            if (!coreCaller(Binder.getCallingUid()) || scope == null) return;
            Read read = active.get();
            if (read != null && read.binder.equals(scope.asBinder())) read.cancellation.cancel();
        }
    };

    @Override public IBinder onBind(Intent intent) {
        return ScheduledMessagesWire.MESSAGES.equals(getPackageName()) &&
            ScheduledMessagesWire.exactCaller(this, Process.myUid(), ScheduledMessagesWire.MESSAGES) ? service : null;
    }

    @Override public void onDestroy() {
        Read read = active.get();
        if (read != null) read.cancellation.cancel();
        reads.shutdown();
        super.onDestroy();
    }

    private boolean coreCaller(int uid) {
        return ScheduledMessagesWire.MESSAGES.equals(getPackageName()) &&
            ScheduledMessagesWire.exactCaller(this, uid, AlphaIpcContract.CORE_PACKAGE);
    }

    private boolean canRead() {
        try {
            RoleManager roles = getSystemService(RoleManager.class);
            UserManager users = getSystemService(UserManager.class);
            return roles != null && roles.isRoleHeld(RoleManager.ROLE_SMS) && users != null && users.isUserUnlocked() &&
                PermissionChecker.checkSelfPermission(this, Manifest.permission.READ_SMS) == PermissionChecker.PERMISSION_GRANTED;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static void answer(IAlphaScheduledMessagesScope scope, ScheduledMessagesWire.Result result) {
        try { scope.answered(ScheduledMessagesWire.encode(result)); }
        catch (RemoteException | RuntimeException ignored) {}
    }

    private final class Read {
        private final int coreUid;
        private final ScheduledMessagesWire.Window window;
        private final long deadline;
        private final IAlphaScheduledMessagesScope scope;
        private final IBinder binder;
        private final CancellationSignal cancellation = new CancellationSignal();
        private final IBinder.DeathRecipient death = cancellation::cancel;

        Read(int coreUid, ScheduledMessagesWire.Window window, long deadline, IAlphaScheduledMessagesScope scope) {
            this.coreUid = coreUid;
            this.window = window;
            this.deadline = deadline;
            this.scope = scope;
            binder = scope.asBinder();
        }

        private boolean current() {
            if (!live()) return false;
            try { return scope.current() && live(); }
            catch (RemoteException | RuntimeException gone) { return false; }
        }

        private boolean live() {
            return !reads.isShutdown() && !cancellation.isCanceled() && ScheduledMessagesWire.current(deadline) &&
                coreCaller(coreUid) && canRead();
        }

        void unlink() {
            try { binder.unlinkToDeath(death, 0); }
            catch (RuntimeException ignored) {}
        }

        void perform() {
            var timeout = ScheduledMessagesWire.expire(deadline, cancellation::cancel);
            String encoded;
            boolean containsTexts;
            try {
                var result = collect();
                containsTexts = result instanceof ScheduledMessagesWire.Read;
                encoded = ScheduledMessagesWire.encode(result);
            } catch (RuntimeException unavailable) {
                containsTexts = false;
                encoded = ScheduledMessagesWire.encode(new ScheduledMessagesWire.Unavailable(PROVIDER_UNAVAILABLE));
            } finally {
                active.compareAndSet(this, null);
                unlink();
            }
            try {
                if (containsTexts && !current()) answer(scope, new ScheduledMessagesWire.Unavailable(SCOPE_ENDED));
                else scope.answered(encoded);
            } catch (RemoteException | RuntimeException gone) {} finally {
                timeout.cancel(false);
            }
        }

        private ScheduledMessagesWire.Result collect() {
            if (!canRead()) return new ScheduledMessagesWire.Unavailable(PERMISSION_DENIED);
            var found = ScheduledMessageReader.read(SuiteScheduledMessagesReaderService.this,
                new ScheduledMessageReader.Window(window.startAt(), window.endAt()), this::current, cancellation);
            if (found instanceof ScheduledMessageReader.Unavailable unavailable) {
                return new ScheduledMessagesWire.Unavailable(ScheduledMessagesWire.Reason.valueOf(unavailable.reason().name()));
            }
            var snapshot = (ScheduledMessageReader.Snapshot) found;
            var texts = new ArrayList<ScheduledMessagesWire.Text>(snapshot.texts().size());
            for (var text : snapshot.texts()) {
                texts.add(new ScheduledMessagesWire.Text(text.id(), text.threadId(), text.kind().name(),
                    text.direction().name(), text.date(), text.body(), text.attachments()));
            }
            return new ScheduledMessagesWire.Read(texts, snapshot.partial());
        }
    }
}

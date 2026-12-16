package ai.alphacompute.suiteapp;

import static ai.alphacompute.ipc.AlphaIpcContract.CORE_PACKAGE;
import static ai.alphacompute.ipc.ScheduledMessagesWire.MESSAGES;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import ai.alphacompute.ipc.AlphaScheduledMessagesReader;
import ai.alphacompute.ipc.IAlphaScheduledMessagesReader;
import ai.alphacompute.ipc.IAlphaScheduledMessagesScope;
import ai.alphacompute.ipc.ScheduledMessagesWire;
import android.Manifest;
import android.app.AppOpsManager;
import android.app.Application;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.Signature;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.CancellationSignal;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Telephony;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowProcess;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 35}, shadows = {SuiteScheduledMessagesReaderTest.SmsRole.class, SuiteScheduledMessagesReaderTest.Caller.class})
public final class SuiteScheduledMessagesReaderTest {
    private static final int CORE_UID = 11323;
    private static final int ROLE_UID = 11324;
    private static final int OTHER_UID = 11325;
    private static final String SAME_SIGNER = "0102";
    private static final ScheduledMessagesWire.Window WINDOW = new ScheduledMessagesWire.Window(1_000, 5_000);
    private static final ScheduledMessagesWire.Text MESSAGE =
        new ScheduledMessagesWire.Text("sms:2", "thread:1", "SMS", "INCOMING", 3_000, "synthetic text", 0);
    private static final ScheduledMessagesWire.Read READ = new ScheduledMessagesWire.Read(List.of(MESSAGE), false);
    private static final ScheduledMessagesWire.Unavailable DENIED =
        new ScheduledMessagesWire.Unavailable(ScheduledMessagesWire.Reason.PERMISSION_DENIED);
    private static final ScheduledMessagesWire.Unavailable ENDED =
        new ScheduledMessagesWire.Unavailable(ScheduledMessagesWire.Reason.SCOPE_ENDED);
    private static final ScheduledMessagesWire.Unavailable UNAVAILABLE =
        new ScheduledMessagesWire.Unavailable(ScheduledMessagesWire.Reason.PROVIDER_UNAVAILABLE);
    private Application app;

    @Before public void packages() {
        app = RuntimeEnvironment.getApplication();
        assertEquals(MESSAGES, app.getPackageName());
        ShadowProcess.setUid(ROLE_UID);
        install(MESSAGES, ROLE_UID, SAME_SIGNER);
        install(CORE_PACKAGE, CORE_UID, SAME_SIGNER);
        install("ai.alphacompute.other", OTHER_UID, SAME_SIGNER);
        SmsRole.owner = MESSAGES;
    }

    // spec/app/messages/index.md, "The agent reads only the recent texts the owner asked about, and changes nothing"
    @Test public void onlyCurrentCoreCanReadAndOnlyFromThePermittedMessagesRole() throws Exception {
        registerTextProviders();
        var controller = Robolectric.buildService(SuiteScheduledMessagesReaderService.class).create();
        try {
            var server = IAlphaScheduledMessagesReader.Stub.asInterface(remote(controller.get().onBind(new Intent())));
            var unauthorized = new Scope();
            Caller.uid.set(OTHER_UID);
            request(server, unauthorized);
            assertNull(unauthorized.replies.poll(100, TimeUnit.MILLISECONDS));
            Caller.uid.set(CORE_UID);
            install(CORE_PACKAGE, CORE_UID, "0304");
            request(server, unauthorized);
            assertNull(unauthorized.replies.poll(100, TimeUnit.MILLISECONDS));
            install(CORE_PACKAGE, CORE_UID, SAME_SIGNER);
            shadowOf(app.getPackageManager()).setPackagesForUid(CORE_UID, CORE_PACKAGE, "ai.alphacompute.other");
            request(server, unauthorized);
            assertNull(unauthorized.replies.poll(100, TimeUnit.MILLISECONDS));
            shadowOf(app.getPackageManager()).setPackagesForUid(CORE_UID, CORE_PACKAGE);

            var denied = new Scope();
            request(server, denied);
            assertEquals(DENIED, denied.result());
            shadowOf(app.getSystemService(RoleManager.class)).addHeldRole(RoleManager.ROLE_SMS);
            shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
            var ops = shadowOf(app.getSystemService(AppOpsManager.class));
            ops.setMode(AppOpsManager.OPSTR_READ_SMS, ROLE_UID, MESSAGES, AppOpsManager.MODE_IGNORED);
            var appOpsDenied = new Scope();
            request(server, appOpsDenied);
            assertEquals(DENIED, appOpsDenied.result());
            assertEquals(0, SyntheticTexts.reads.get());

            ops.setMode(AppOpsManager.OPSTR_READ_SMS, ROLE_UID, MESSAGES, AppOpsManager.MODE_ALLOWED);
            var expired = new Scope();
            server.read(WINDOW.startAt(), WINDOW.endAt(), SystemClock.elapsedRealtime(), expired);
            assertEquals(ENDED, expired.result());
            var oversized = new Scope();
            server.read(WINDOW.startAt(), Long.MAX_VALUE, SystemClock.elapsedRealtime() + 8_000, oversized);
            assertEquals(ENDED, oversized.result());
            var accepted = new Scope();
            request(server, accepted);
            assertEquals(READ, accepted.result());
            assertEquals(2, SyntheticTexts.reads.get());
        } finally { controller.destroy(); }
    }

    // spec/app/messages/index.md, "Access that arrives reads the pane again, and access that goes forgets what it showed"
    @Test public void canceledOrRevokedWorkerWithholdsRowsItAlreadyRead() throws Exception {
        registerTextProviders();
        shadowOf(app.getSystemService(RoleManager.class)).addHeldRole(RoleManager.ROLE_SMS);
        shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS);
        shadowOf(app.getSystemService(AppOpsManager.class)).setMode(AppOpsManager.OPSTR_READ_SMS, ROLE_UID, MESSAGES,
            AppOpsManager.MODE_ALLOWED);
        var controller = Robolectric.buildService(SuiteScheduledMessagesReaderService.class).create();
        try {
            var server = IAlphaScheduledMessagesReader.Stub.asInterface(remote(controller.get().onBind(new Intent())));
            Caller.uid.set(CORE_UID);
            var accepted = new Scope();
            SyntheticTexts.onMms.set(() -> {
                cancelAs(OTHER_UID, server, accepted);
                cancelAs(CORE_UID, server, new Scope());
            });
            request(server, accepted);
            assertEquals(READ, accepted.result());

            var revoked = new Scope();
            SyntheticTexts.onMms.set(() -> revoked.live.set(false));
            request(server, revoked);
            assertEquals(ENDED, revoked.result());

            var canceled = new Scope();
            SyntheticTexts.onMms.set(() -> cancelAs(CORE_UID, server, canceled));
            request(server, canceled);
            assertEquals(ENDED, canceled.result());
        } finally { controller.destroy(); }
    }

    // spec/app/workflows/index.md, "An open workflow belongs to the signed-in owner"
    @Test public void coreWithholdsUntrustedLateOrMalformedReplies() throws Exception {
        ShadowProcess.setUid(CORE_UID);
        var core = new CoreContext(app);
        var ticket = new AtomicBoolean(true);
        var cancellation = new CancellationSignal();
        var pending = AlphaScheduledMessagesReader.read(core, WINDOW, ticket::get, cancellation);
        var reply = core.callback();
        Caller.uid.set(OTHER_UID);
        assertFalse(reply.current());
        reply.answered(ScheduledMessagesWire.encode(READ));
        assertFalse(pending.isDone());
        Caller.uid.set(ROLE_UID);
        assertTrue(reply.current());
        install(MESSAGES, ROLE_UID, "0304");
        assertFalse(reply.current());
        reply.answered(ScheduledMessagesWire.encode(READ));
        assertFalse(pending.isDone());
        install(MESSAGES, ROLE_UID, SAME_SIGNER);
        ticket.set(false);
        assertFalse(reply.current());
        reply.answered(ScheduledMessagesWire.encode(READ));
        assertEquals(ENDED, pending.get(3, TimeUnit.SECONDS));

        ticket.set(true);
        var scoped = AlphaScheduledMessagesReader.read(core, WINDOW, ticket::get, new CancellationSignal());
        core.callback().answered(ScheduledMessagesWire.encode(READ).replace("3000", "5000"));
        assertEquals(UNAVAILABLE, scoped.get(3, TimeUnit.SECONDS));

        var allowed = AlphaScheduledMessagesReader.read(core, WINDOW, ticket::get, new CancellationSignal());
        core.callback().answered(ScheduledMessagesWire.encode(READ));
        assertEquals(READ, allowed.get(3, TimeUnit.SECONDS));

        var clipped = AlphaScheduledMessagesReader.read(core, WINDOW, ticket::get, new CancellationSignal());
        var longer = new ScheduledMessagesWire.Text("sms:3", "thread:1", "SMS", "OUTGOING", 3_000,
            "夜".repeat(500), 0);
        core.callback().answered(ScheduledMessagesWire.encode(new ScheduledMessagesWire.Read(
            java.util.Collections.nCopies(30, longer), false)));
        assertTrue(clipped.get(3, TimeUnit.SECONDS) instanceof ScheduledMessagesWire.Read batch &&
            batch.partial() && batch.texts().size() > 0 && batch.texts().size() < 30);

        var inFlight = new CancellationSignal();
        var canceled = AlphaScheduledMessagesReader.read(core, WINDOW, ticket::get, inFlight);
        var late = core.callback();
        inFlight.cancel();
        late.answered(ScheduledMessagesWire.encode(READ));
        assertEquals(ENDED, canceled.get(3, TimeUnit.SECONDS));
        SmsRole.owner = CORE_PACKAGE;
        assertEquals(UNAVAILABLE, AlphaScheduledMessagesReader.read(core, WINDOW, ticket::get, new CancellationSignal())
            .get(3, TimeUnit.SECONDS));
    }

    private static void request(IAlphaScheduledMessagesReader server, Scope scope) throws RemoteException {
        server.read(WINDOW.startAt(), WINDOW.endAt(), SystemClock.elapsedRealtime() + 8_000, scope);
    }

    private static void cancelAs(int uid, IAlphaScheduledMessagesReader server, Scope scope) {
        Caller.uid.set(uid);
        try { server.cancel(scope); }
        catch (RemoteException error) { throw new AssertionError(error); }
        finally { Caller.uid.remove(); }
    }

    private void install(String name, int uid, String signer) {
        PackageInfo info = new PackageInfo();
        info.packageName = name;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = name;
        info.applicationInfo.uid = uid;
        info.signatures = new Signature[]{new Signature(signer)};
        var packages = shadowOf(app.getPackageManager());
        packages.installPackage(info);
        packages.setPackagesForUid(uid, name);
    }

    private static IBinder remote(IBinder target) {
        assertNotNull(target);
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                return target.transact(code, data, reply, flags);
            }
        };
    }

    private static void registerTextProviders() {
        SyntheticTexts.reads.set(0);
        SyntheticTexts.onMms.set(() -> {});
        for (String scheme : List.of("sms", "mms")) {
            ProviderInfo provider = new ProviderInfo();
            provider.authority = scheme;
            Robolectric.buildContentProvider(SyntheticTexts.class).create(provider);
        }
    }

    private static final class Scope extends IAlphaScheduledMessagesScope.Stub {
        final AtomicBoolean live = new AtomicBoolean(true);
        final BlockingQueue<String> replies = new LinkedBlockingQueue<>();

        @Override public boolean current() { return live.get(); }
        @Override public void answered(String encoded) { replies.add(encoded); }

        ScheduledMessagesWire.Result result() throws InterruptedException {
            String reply = replies.poll(3, TimeUnit.SECONDS);
            assertNotNull(reply);
            return ScheduledMessagesWire.decode(reply, WINDOW);
        }
    }

    private static final class CoreContext extends ContextWrapper {
        private final BlockingQueue<IAlphaScheduledMessagesScope> callbacks = new LinkedBlockingQueue<>();
        private final IAlphaScheduledMessagesReader.Stub role = new IAlphaScheduledMessagesReader.Stub() {
            @Override public void read(long start, long end, long deadline, IAlphaScheduledMessagesScope scope) {
                assertEquals(WINDOW, new ScheduledMessagesWire.Window(start, end));
                assertTrue(ScheduledMessagesWire.current(deadline));
                callbacks.add(IAlphaScheduledMessagesScope.Stub.asInterface(remote(scope.asBinder())));
            }
            @Override public void cancel(IAlphaScheduledMessagesScope scope) {}
        };

        CoreContext(Context context) { super(context); }
        @Override public String getPackageName() { return CORE_PACKAGE; }
        @Override public Context getApplicationContext() { return this; }

        @Override public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
            assertEquals(new ComponentName(MESSAGES, ScheduledMessagesWire.SERVICE), intent.getComponent());
            connection.onServiceConnected(intent.getComponent(), remote(role));
            return true;
        }

        @Override public void unbindService(ServiceConnection connection) {}

        IAlphaScheduledMessagesScope callback() throws InterruptedException {
            var callback = callbacks.poll(3, TimeUnit.SECONDS);
            assertNotNull(callback);
            return callback;
        }
    }

    @Implements(Telephony.Sms.class)
    public static class SmsRole {
        static String owner;
        @Implementation protected static String getDefaultSmsPackage(Context context) { return owner; }
    }

    @Implements(Binder.class)
    public static class Caller extends ShadowBinder {
        static final ThreadLocal<Integer> uid = new ThreadLocal<>();

        @Implementation protected static int getCallingUid() {
            Integer caller = uid.get();
            return caller == null ? Process.myUid() : caller;
        }
    }

    public static final class SyntheticTexts extends ContentProvider {
        static final AtomicInteger reads = new AtomicInteger();
        static final AtomicReference<Runnable> onMms = new AtomicReference<>();

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] columns, String selector, String[] bounds, String order) {
            reads.incrementAndGet();
            assertFalse(Arrays.asList(columns).contains("address"));
            var rows = new MatrixCursor(columns);
            if ("sms".equals(uri.getAuthority())) {
                rows.addRow(new Object[]{2L, 1L, 3_000L, 1, "synthetic text"});
            } else onMms.get().run();
            return rows;
        }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new AssertionError(); }
        @Override public int delete(Uri uri, String select, String[] args) { throw new AssertionError(); }
        @Override public int update(Uri uri, ContentValues values, String select, String[] args) { throw new AssertionError(); }
    }
}

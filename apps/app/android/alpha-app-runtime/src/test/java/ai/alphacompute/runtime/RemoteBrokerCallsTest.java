// spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"; spec/app/account/index.md, "Story: Change what the agent runs on"
package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaAgentBroker;
import ai.alphacompute.ipc.IAlphaCloudCallback;
import ai.alphacompute.ipc.IAlphaContextRegistry;
import ai.alphacompute.ipc.IAlphaPlatformBroker;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IInterface;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/** Suite plugins over a Core whose bind, replies and death the test decides. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public final class RemoteBrokerCallsTest {
    private static final class Call extends PluginCall {
        final BlockingQueue<String> settled = new LinkedBlockingQueue<>();

        Call(JSObject data) {
            super(null, "Remote", "callback", "method", data);
        }

        @Override public void resolve(JSObject reply) { settled.add(reply.toString()); }
        @Override public void reject(String message, String code, Exception error, JSObject data) { settled.add("rejected " + code); }

        String next() throws InterruptedException { return settled.poll(5, TimeUnit.SECONDS); }
    }

    private static final class Core extends Binder implements CoreServiceConnector.Transport {
        final CountDownLatch binding = new CountDownLatch(1);
        final List<DeathRecipient> recipients = new CopyOnWriteArrayList<>();
        volatile ServiceConnection connection;

        void bind() { connection.onServiceConnected(null, this); }
        void die() { recipients.forEach(DeathRecipient::binderDied); }

        @Override public boolean hasCoreSignature() { return true; }
        @Override public boolean isMainThread() { return false; }
        @Override public void unbindService(ServiceConnection retired) {}
        @Override public boolean bindService(ServiceConnection next) {
            connection = next;
            binding.countDown();
            return true;
        }

        @Override public void linkToDeath(DeathRecipient recipient, int flags) { recipients.add(recipient); }
        @Override public boolean unlinkToDeath(DeathRecipient recipient, int flags) { return recipients.remove(recipient); }
    }

    private interface Handler {
        Object handle(String method, Object[] args) throws Exception;
    }

    private static <T extends IInterface> CoreServiceConnector<T> connector(Core core, Class<T> type, Handler handler) {
        T broker = type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
            (proxy, method, args) -> method.getName().equals("asBinder") ? core : handler.handle(method.getName(), args)));
        return new CoreServiceConnector<>(core, binder -> broker);
    }

    @Test public void theAgentsStartAndStopKeepTheirMeaningAndARefusalOrAnAbortIsAnswered() throws Exception {
        var core = new Core();
        var commands = new LinkedBlockingQueue<String>();
        var sent = new CopyOnWriteArrayList<String>();
        var plugin = new RemoteAgentPlugin();
        plugin.connector = connector(core, IAlphaAgentBroker.class, (method, args) -> {
            if (method.equals("lifecycleCommand")) {
                commands.add((String) args[0]);
                if (args[0].equals("restart")) throw new IllegalStateException("App update is pending");
                return "{\"state\":\"starting\"}";
            }
            if (method.startsWith("request")) sent.add((String) args[0]);
            return method.equals("abort") ? false : null;
        });
        var request = new Call(new JSObject().put("id", "early").put("method", "POST").put("path", "/api/messages"));
        plugin.request(request);
        assertTrue(core.binding.await(5, TimeUnit.SECONDS));
        var abort = new Call(new JSObject().put("id", "early"));
        plugin.abort(abort);
        assertEquals("{\"aborted\":true}", abort.next());
        core.bind();
        assertEquals("rejected " + AlphaIpcContract.FAIL_BROKEN, request.next());
        assertEquals(List.of(), sent);

        var resident = new JSObject().put("resident", true);
        for (var step : List.of(
            List.of("startAutomatic", new JSObject(resident.toString()).put("explicit", false)),
            List.of("start", new JSObject(resident.toString()).put("explicit", true)),
            List.of("startTransport", new JSObject()))) {
            var start = new Call((JSObject) step.get(1));
            plugin.start(start);
            assertEquals("{\"state\":\"starting\"}", start.next());
            assertEquals(step.get(0), commands.remove());
        }
        plugin.stop(new Call(new JSObject(resident.toString()).put("temporary", true)));
        assertEquals("stopTemporary", commands.poll(5, TimeUnit.SECONDS));
        plugin.stop(new Call(new JSObject(resident.toString()).put("temporary", false)));
        assertEquals("stop", commands.poll(5, TimeUnit.SECONDS));

        var restart = new Call(new JSObject());
        plugin.restart(restart);
        assertEquals("rejected " + AlphaIpcContract.FAIL_ROUTE_REFUSED, restart.next());
    }

    // spec/app/account/session.md, "Story: Hold the account signed in"
    @Test public void aCloudCallSettlesOnceWhenCancelledOrWhenCoreDies() throws Exception {
        var core = new Core();
        var replies = new LinkedBlockingQueue<IAlphaCloudCallback>();
        var cancelled = new LinkedBlockingQueue<String>();
        var plugin = new RemoteCloudPlugin();
        plugin.connector = connector(core, IAlphaPlatformBroker.class, (method, args) -> {
            if (method.equals("cloudRequest")) replies.add((IAlphaCloudCallback) args[args.length - 1]);
            if (method.equals("cancelCloudRequest")) return cancelled.add((String) args[0]);
            return null;
        });
        var first = cloudCall("first");
        plugin.request(first);
        assertTrue(core.binding.await(5, TimeUnit.SECONDS));
        core.bind();
        var reply = replies.poll(5, TimeUnit.SECONDS);
        var cancel = new Call(new JSObject().put("id", "first"));
        plugin.cancel(cancel);
        assertEquals("{\"cancelled\":true}", cancel.next());
        assertEquals("rejected cancelled", first.next());
        assertEquals("first", cancelled.poll(5, TimeUnit.SECONDS));
        reply.onError("first", "network", "late");
        assertNull(first.settled.poll());
        var again = new Call(new JSObject().put("id", "first"));
        plugin.cancel(again);
        assertEquals("{\"cancelled\":false}", again.next());

        var second = cloudCall("second");
        plugin.request(second);
        reply = replies.poll(5, TimeUnit.SECONDS);
        core.die();
        assertEquals("rejected network", second.next());
        reply.onError("second", "network", "late");
        assertNull(second.settled.poll());
    }

    private static Call cloudCall(String id) {
        return new Call(new JSObject().put("id", id).put("method", "GET").put("target", "/api/v1/user"));
    }

    // spec/app/assistant/index.md, "Story: Tell the agent what I am looking at"
    @Test public void aResumedScreenPublishesItsContextAgainUntilThePageClearsIt() throws Exception {
        var core = new Core();
        var seen = new LinkedBlockingQueue<String>();
        var plugin = new AlphaContextPlugin();
        plugin.connector = connector(core, IAlphaContextRegistry.class, (method, args) -> {
            if (!method.equals("registerClient")) seen.add(method + " " + args[0]);
            return null;
        });
        var publish = new Call(new JSObject().put("view", "notes").put("route", "/notes/1"));
        plugin.publish(publish);
        assertTrue(core.binding.await(5, TimeUnit.SECONDS));
        core.bind();
        assertEquals("{\"published\":true}", publish.next());
        assertEquals("publishContext notes", seen.remove());
        plugin.clearViewContext("notes");
        assertEquals("clearContext notes", seen.poll(5, TimeUnit.SECONDS));
        plugin.restoreViewContext();
        assertEquals("publishContext notes", seen.poll(5, TimeUnit.SECONDS));
        var clear = new Call(new JSObject().put("view", "notes"));
        plugin.clear(clear);
        assertEquals("{\"cleared\":true}", clear.next());
        assertEquals("clearContext notes", seen.remove());
        plugin.restoreViewContext();
        var later = new Call(new JSObject().put("view", "tasks"));
        plugin.publish(later);
        later.next();
        assertEquals("publishContext tasks", seen.remove());
    }

    // spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer"
    @Test public void theGoogleChoicesReachCoreWithTheirDriveSwitchAndCredential() throws Exception {
        var core = new Core();
        var saved = new LinkedBlockingQueue<String>();
        var replies = new LinkedBlockingQueue<>(List.of("{\"ok\":true,\"result\":{}}", "{\"ok\":false,\"error\":\"FAILED\"}"));
        var plugin = new RemoteDevicePlugin();
        ReflectionHelpers.setField(plugin, "workers", Executors.newSingleThreadExecutor());
        ReflectionHelpers.setField(plugin, "connector", connector(core, IAlphaPlatformBroker.class, (method, args) -> {
            if (!method.equals("corePluginCall")) return false;
            saved.add(args[0] + " " + args[1] + " " + args[2]);
            return replies.remove();
        }));
        var choices = new JSObject().put("gmailChanges", true).put("calendarEdits", false)
            .put("driveChanges", true).put("expectedCredentialId", "first");
        var accepted = new Call(choices);
        plugin.setAgentGoogleConsent(accepted);
        assertTrue(core.binding.await(5, TimeUnit.SECONDS));
        core.bind();
        assertEquals("{}", accepted.next());
        assertEquals("AlphaDevice setAgentGoogleConsent " + choices, saved.remove());
        var refused = new Call(choices);
        plugin.setAgentGoogleConsent(refused);
        assertEquals("rejected FAILED", refused.next());
    }
}

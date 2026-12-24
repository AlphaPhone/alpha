package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaContextRegistry;
import ai.alphacompute.ipc.PfdStreams;
import android.os.Binder;
import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.RemoteException;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import org.json.JSONException;
import org.json.JSONObject;

/** Capacitor bridge publishing bounded foreground UI context to {@link IAlphaContextRegistry} and settling signed agent intents. */
@CapacitorPlugin(name = "AlphaContext")
public final class AlphaContextPlugin extends Plugin {
    private final Binder clientToken = new Binder();
    private final ExecutorService workers = PfdStreams.newBoundedDaemonPool(1, 64, "AlphaContextClient");

    private record Shown(String view, String route, String snapshotJson, boolean sensitive, long leaseMs) {}

    CoreServiceConnector<IAlphaContextRegistry> connector;
    private volatile IBinder registeredBinder;
    private volatile Shown shown;

    @Override public void load() {
        connector = new CoreServiceConnector<>(getContext(), AlphaIpcContract.ACTION_CONTEXT_REGISTRY, IAlphaContextRegistry.Stub::asInterface);
        connector.warmUp();
        executeSafely(() -> {
            CoreServiceConnector<IAlphaContextRegistry> current = connector;
            IAlphaContextRegistry registry = current == null ? null : current.connect();
            if (registry != null) ensureClientRegistered(current, registry);
        });
    }

    @Override protected void handleOnDestroy() {
        registeredBinder = null;
        if (connector != null) connector.close();
        PfdStreams.shutdownAndClosePending(workers);
        super.handleOnDestroy();
    }

    private void ensureClientRegistered(CoreServiceConnector<IAlphaContextRegistry> current, IAlphaContextRegistry registry) {
        IBinder remote = registry.asBinder();
        if (remote == null || remote == registeredBinder) return;
        try {
            registry.registerClient(clientToken);
            registeredBinder = remote;
        } catch (RemoteException | SecurityException ignored) {
            if (ignored instanceof DeadObjectException && current != null) {
                registeredBinder = null;
                current.invalidate(registry);
            }
        }
    }

    /** Clears a foreground view context from native lifecycle callbacks such as {@code onPause}. */
    void clearViewContext(String view) {
        CoreServiceConnector<IAlphaContextRegistry> current = connector;
        if (view == null || view.isEmpty() || current == null) return;
        executeSafely(() -> {
            IAlphaContextRegistry registry = current.peekConnected();
            if (registry == null) return;
            try {
                registry.clearContext(view);
            } catch (RemoteException | SecurityException ignored) {
                if (ignored instanceof DeadObjectException) {
                    registeredBinder = null;
                    current.invalidate(registry);
                }
            }
        });
    }

    /** Publishes again what the page still shows after a pause that never hid it, such as a permission dialog. */
    void restoreViewContext() {
        Shown current = shown;
        if (current != null) executeSafely(() -> publish(current));
    }

    private boolean publish(Shown context) {
        CoreServiceConnector<IAlphaContextRegistry> current = connector;
        IAlphaContextRegistry registry = current == null ? null : current.connect();
        if (registry == null) return false;
        try {
            ensureClientRegistered(current, registry);
            registry.publishContext(context.view(), context.route(), context.snapshotJson(), context.sensitive(), context.leaseMs());
            return true;
        } catch (RemoteException | SecurityException failed) {
            if (failed instanceof DeadObjectException) {
                registeredBinder = null;
                current.invalidate(registry);
            }
            return false;
        }
    }

    @PluginMethod public void publish(PluginCall call) {
        String view = call.getString("view", "");
        String route = call.getString("route", "");
        boolean sensitive = Boolean.TRUE.equals(call.getBoolean("sensitive", false));
        long requestedLease = call.getInt("leaseMs", (int) AlphaIpcContract.DEFAULT_CONTEXT_LEASE_MS);
        long leaseMs = Math.max(1_000L, Math.min(AlphaIpcContract.MAX_CONTEXT_LEASE_MS, requestedLease));
        Object snapshotRaw = call.getData().opt("snapshot");
        String snapshotJson = snapshotRaw == null || snapshotRaw == JSONObject.NULL ? "{}" : snapshotRaw.toString();
        if (view.isEmpty()) {
            call.reject("View is required", AlphaIpcContract.FAIL_ROUTE_REFUSED);
            return;
        }
        if (snapshotJson.getBytes(StandardCharsets.UTF_8).length > AlphaIpcContract.MAX_CONTEXT_SNAPSHOT_BYTES) {
            call.reject("Context snapshot exceeds 32 KiB limit", AlphaIpcContract.FAIL_TOO_LARGE);
            return;
        }
        Shown context = new Shown(view, route, snapshotJson, sensitive, leaseMs);
        shown = context;
        if (!executeSafely(() -> call.resolve(new JSObject().put("published", publish(context))))) {
            call.resolve(new JSObject().put("published", false));
        }
    }

    @PluginMethod public void clear(PluginCall call) {
        String view = call.getString("view", "");
        Shown last = shown;
        if (last != null && last.view().equals(view)) shown = null;
        if (!executeSafely(() -> {
            CoreServiceConnector<IAlphaContextRegistry> current = connector;
            IAlphaContextRegistry registry = current == null ? null : current.peekConnected();
            boolean cleared = false;
            if (registry != null && !view.isEmpty()) {
                try {
                    registry.clearContext(view);
                    cleared = true;
                } catch (RemoteException | SecurityException ignored) {
                    if (ignored instanceof DeadObjectException) {
                        registeredBinder = null;
                        current.invalidate(registry);
                    }
                }
            }
            call.resolve(new JSObject().put("cleared", cleared));
        })) {
            call.resolve(new JSObject().put("cleared", false));
        }
    }

    @PluginMethod public void getActive(PluginCall call) {
        if (!executeSafely(() -> {
            CoreServiceConnector<IAlphaContextRegistry> current = connector;
            IAlphaContextRegistry registry = current == null ? null : current.connect();
            if (registry == null) {
                call.resolve(new JSObject().put("active", JSONObject.NULL));
                return;
            }
            try {
                String json = registry.getActiveContextJson();
                if (json == null || json.isBlank()) {
                    call.resolve(new JSObject().put("active", JSONObject.NULL));
                    return;
                }
                call.resolve(new JSObject().put("active", new JSObject(json)));
            } catch (JSONException | RemoteException | SecurityException refused) {
                if (refused instanceof DeadObjectException) {
                    registeredBinder = null;
                    current.invalidate(registry);
                }
                call.resolve(new JSObject().put("active", JSONObject.NULL));
            }
        })) {
            call.resolve(new JSObject().put("active", JSONObject.NULL));
        }
    }

    private boolean executeSafely(Runnable task) {
        try {
            workers.execute(task);
            return true;
        } catch (RejectedExecutionException closed) {
            return false;
        }
    }

    @PluginMethod public void replyAction(PluginCall call) {
        String claimId = call.getString("claimId", "");
        boolean switched = Boolean.TRUE.equals(call.getBoolean("switched", false));
        Object resultRaw = call.getData().opt("result");
        String resultJson = resultRaw == null || resultRaw == JSONObject.NULL ? null : resultRaw.toString();
        String errorCode = call.getString("errorCode");
        if (!(getActivity() instanceof AlphaBaseActivity activity)) {
            call.resolve(new JSObject().put("delivered", false));
            return;
        }
        Runnable reply = () -> call.resolve(new JSObject().put("delivered",
            activity.replyAction(claimId, switched, resultJson, errorCode)));
        if (activity.isCameraCaptureTask()) activity.runOnUiThread(reply);
        else reply.run();
    }
}

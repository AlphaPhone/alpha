package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaPlatformBroker;
import ai.alphacompute.ipc.PfdStreams;
import android.os.DeadObjectException;
import android.os.RemoteException;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import org.json.JSONException;

/** Drop-in Capacitor {@code ElizaSecureStore} proxy forwarding package-scoped slot calls to {@link IAlphaPlatformBroker}. */
@CapacitorPlugin(name = "ElizaSecureStore")
public final class RemoteSecureStorePlugin extends Plugin {
    private final ExecutorService workers = PfdStreams.newBoundedDaemonPool(1, 64, "AlphaRemoteSecureStore");

    private CoreServiceConnector<IAlphaPlatformBroker> connector;

    @Override public void load() {
        connector = new CoreServiceConnector<>(getContext(), AlphaIpcContract.ACTION_PLATFORM_BROKER, IAlphaPlatformBroker.Stub::asInterface);
        connector.warmUp();
    }

    @Override protected void handleOnDestroy() {
        if (connector != null) connector.close();
        PfdStreams.shutdownAndClosePending(workers);
        super.handleOnDestroy();
    }

    @PluginMethod public void get(PluginCall call) {
        invoke(call, "get", call.getString("key", ""), null, null);
    }

    @PluginMethod public void set(PluginCall call) {
        invoke(call, "set", call.getString("key", ""), null, call.getString("value", ""));
    }

    @PluginMethod public void remove(PluginCall call) {
        invoke(call, "remove", call.getString("key", ""), null, null);
    }

    @PluginMethod public void compareAndExchange(PluginCall call) {
        invoke(call, "compareAndExchange", call.getString("key", ""), call.getString("expected"), call.getString("value"));
    }

    @PluginMethod public void status(PluginCall call) {
        try {
            workers.execute(() -> {
                CoreServiceConnector<IAlphaPlatformBroker> current = connector;
                IAlphaPlatformBroker broker = current == null ? null : current.connect();
                if (broker == null) {
                    call.resolve(unavailableStatus());
                    return;
                }
                try {
                    String raw = broker.secureStoreCall("status", "", null, null);
                    call.resolve(raw == null || raw.isBlank() ? unavailableStatus() : new JSObject(raw));
                } catch (JSONException | RemoteException | SecurityException failed) {
                    if (failed instanceof DeadObjectException) current.invalidate(broker);
                    call.resolve(unavailableStatus());
                }
            });
        } catch (RejectedExecutionException closed) {
            call.resolve(unavailableStatus());
        }
    }

    private void invoke(PluginCall call, String op, String key, String expected, String value) {
        try {
            workers.execute(() -> {
                CoreServiceConnector<IAlphaPlatformBroker> current = connector;
                IAlphaPlatformBroker broker = current == null ? null : current.connect();
                if (broker == null) {
                    call.resolve(failure(AlphaIpcContract.SECURE_UNAVAILABLE));
                    return;
                }
                try {
                    String raw = broker.secureStoreCall(op, key, expected, value);
                    call.resolve(raw == null || raw.isBlank() ? failure(AlphaIpcContract.SECURE_UNAVAILABLE) : new JSObject(raw));
                } catch (SecurityException denied) {
                    call.resolve(failure(AlphaIpcContract.SECURE_DENIED));
                } catch (JSONException | RemoteException failed) {
                    if (failed instanceof DeadObjectException) current.invalidate(broker);
                    call.resolve(failure(AlphaIpcContract.SECURE_UNAVAILABLE));
                }
            });
        } catch (RejectedExecutionException closed) {
            call.resolve(failure(AlphaIpcContract.SECURE_UNAVAILABLE));
        }
    }

    private static JSObject failure(String error) {
        return new JSObject().put("ok", false).put("error", error);
    }

    private static JSObject unavailableStatus() {
        return new JSObject()
            .put("ok", false)
            .put("available", false)
            .put("error", AlphaIpcContract.SECURE_UNAVAILABLE)
            .put("backend", "unavailable")
            .put("accessibility", "unavailable")
            .put("synchronized", false)
            .put("accessGroup", "app_only");
    }
}

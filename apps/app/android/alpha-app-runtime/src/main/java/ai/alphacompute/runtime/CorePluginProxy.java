package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaPlatformBroker;
import ai.alphacompute.ipc.PfdStreams;
import android.os.DeadObjectException;
import android.os.RemoteException;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import org.json.JSONException;
import org.json.JSONObject;

/** Base Capacitor plugin proxy delegating calls over {@link IAlphaPlatformBroker#corePluginCall}. */
public abstract class CorePluginProxy extends Plugin {
    private static final int MAX_WORKERS = 4;
    private static final int MAX_QUEUED_CALLS = 64;

    private ExecutorService workers;
    private CoreServiceConnector<IAlphaPlatformBroker> connector;

    /** Registered Capacitor plugin name hosted inside AlphaCore. */
    protected abstract String corePluginName();

    @Override public void load() {
        super.load();
        workers = PfdStreams.newBoundedDaemonPool(MAX_WORKERS, MAX_QUEUED_CALLS, "AlphaCoreProxy-" + corePluginName());
        connector = new CoreServiceConnector<>(getContext(), AlphaIpcContract.ACTION_PLATFORM_BROKER, IAlphaPlatformBroker.Stub::asInterface);
        connector.warmUp();
    }

    @Override protected void handleOnDestroy() {
        if (connector != null) connector.close();
        PfdStreams.shutdownAndClosePending(workers);
        super.handleOnDestroy();
    }

    final void followBrokerAvailability(Runnable enqueueChange) {
        connector.followAvailability(enqueueChange);
    }

    /** Returns an active verified platform broker proxy, or {@code null} when unavailable. */
    protected final IAlphaPlatformBroker connectBroker() {
        CoreServiceConnector<IAlphaPlatformBroker> current = connector;
        return current == null ? null : current.connect();
    }

    /** Returns an active verified platform broker proxy within {@code timeoutMs}, or {@code null}. */
    protected final IAlphaPlatformBroker connectBroker(long timeoutMs) {
        CoreServiceConnector<IAlphaPlatformBroker> current = connector;
        return current == null ? null : current.connect(timeoutMs);
    }

    /** Returns an already-connected verified platform broker proxy without initiating a bind or blocking. */
    protected final IAlphaPlatformBroker peekBroker() {
        CoreServiceConnector<IAlphaPlatformBroker> current = connector;
        return current == null ? null : current.peekConnected();
    }

    /** Drops a dead platform broker proxy so the next call rebinds cleanly. */
    protected final void invalidateBroker(IAlphaPlatformBroker failedProxy) {
        CoreServiceConnector<IAlphaPlatformBroker> current = connector;
        if (current != null) current.invalidate(failedProxy);
    }

    /** Runs a background task on this proxy's worker pool, rejecting {@code call} if shut down. */
    protected final void runOnWorker(PluginCall call, Runnable work) {
        ExecutorService pool = workers;
        if (pool == null) {
            call.reject("AlphaCoreUnavailable", "AlphaCoreUnavailable");
            return;
        }
        try {
            pool.execute(work);
        } catch (RejectedExecutionException closed) {
            call.reject("AlphaCoreUnavailable", "AlphaCoreUnavailable");
        }
    }

    /** Submits a background task without an associated {@link PluginCall}, ignoring shutdown rejection. */
    protected final void runBackground(Runnable work) {
        ExecutorService pool = workers;
        if (pool == null) return;
        try {
            pool.execute(work);
        } catch (RejectedExecutionException ignored) {
        }
    }

    /** Forwards a Capacitor plugin call to {@code AlphaCore} via {@link IAlphaPlatformBroker#corePluginCall}. */
    protected final void forwardToCore(PluginCall call, String method) {
        String argsJson = call.getData() == null ? "{}" : call.getData().toString();
        runOnWorker(call, () -> {
            IAlphaPlatformBroker broker = connectBroker();
            if (broker == null) {
                call.reject("AlphaCoreUnavailable", "AlphaCoreUnavailable");
                return;
            }
            try {
                String raw = broker.corePluginCall(corePluginName(), method, argsJson);
                resolveCoreReply(call, raw);
            } catch (RemoteException | SecurityException refused) {
                if (refused instanceof DeadObjectException) {
                    invalidateBroker(broker);
                }
                String code = refused instanceof SecurityException ? "Rejected" : "AlphaCoreUnavailable";
                call.reject(code, code);
            }
        });
    }

    /** Parses a JSON reply from {@code corePluginCall}, supporting enveloped and flat result objects. */
    protected static void resolveCoreReply(PluginCall call, String raw) {
        if (raw == null || raw.isBlank()) {
            call.reject("Rejected", "Rejected");
            return;
        }
        try {
            JSObject parsed = new JSObject(raw);
            if (parsed.has("error") && !parsed.optBoolean("ok", true)) {
                String code = parsed.optString("error", "Rejected");
                String message = parsed.optString("message", code);
                call.reject(message, code);
                return;
            }
            if (isEnvelopeReply(parsed)) {
                Object inner = parsed.opt("result");
                if (inner instanceof JSONObject object) {
                    call.resolve(JSObject.fromJSONObject(object));
                    return;
                }
                if (inner == null || inner == JSONObject.NULL) {
                    call.resolve();
                    return;
                }
            }
            call.resolve(parsed);
        } catch (JSONException malformed) {
            call.reject("MalformedCoreReply", "MalformedCoreReply");
        }
    }

    private static boolean isEnvelopeReply(JSObject parsed) {
        if (!parsed.optBoolean("ok", false) || !parsed.has("result")) return false;
        int metaKeys = 2;
        if (parsed.has("events")) metaKeys++;
        if (parsed.has("playbackStopped")) metaKeys++;
        return parsed.length() <= metaKeys;
    }
}

package ai.alphacompute.playbridge;

import android.content.Context;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Capacitor plugin exposing Sandboxed Google Play status, fail-closed GSF -> GMS -> Play Store
 * installation, and user-app removal to the Alpha app.
 */
@CapacitorPlugin(name = "AlphaPlayBridge")
public final class AlphaPlayBridgePlugin extends Plugin {
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaPlayBridgePlugin");
        thread.setDaemon(true);
        return thread;
    });

    @Override protected void handleOnDestroy() {
        executor.shutdownNow();
        super.handleOnDestroy();
    }

    /** Returns live GmsCompat readiness, package install status, and zero-priv-app audit. */
    @PluginMethod public void status(PluginCall call) {
        dispatch(call, "status", call.getData());
    }

    /** Verifies a Sandboxed Google Play release manifest and sandbox preconditions. */
    @PluginMethod public void verifyRelease(PluginCall call) {
        dispatch(call, "verifyRelease", call.getData());
    }

    /** Installs one verified Google package in strict GSF -> GMS -> Play Store order. */
    @PluginMethod public void installPackage(PluginCall call) {
        dispatch(call, "installPackage", call.getData());
    }

    /** Triggers 1-tap verified GSF -> GMS -> Play Store installation with progress notifications. */
    @PluginMethod public void installSuite(PluginCall call) {
        executor.execute(() -> {
            try {
                Context context = getContext();
                if (context == null) {
                    call.reject("Android context unavailable", "CONTEXT_UNAVAILABLE");
                    return;
                }
                JSONObject params = call.getData() == null ? new JSONObject() : call.getData();
                JSONObject manifest = params.has("manifest") ? params.optJSONObject("manifest") : params;
                AlphaPlayBridge bridge = new AlphaPlayBridge(context);
                JSONObject result = bridge.installSuite(manifest, this::emitProgress);
                call.resolve(JSObject.fromJSONObject(result));
            } catch (JSONException error) {
                call.reject(error.getMessage() == null ? "Play install failed" : error.getMessage(), "PLAY_BRIDGE_ERROR");
            }
        });
    }

    /** Removes sandboxed Google Play user apps in reverse dependency order. */
    @PluginMethod public void uninstallSuite(PluginCall call) {
        dispatch(call, "uninstallSuite", call.getData());
    }

    /** Headless dispatch entry point for Alpha broker callers without an active WebView. */
    public static JSONObject invoke(Context context, String method, JSONObject params) throws JSONException {
        JSONObject input = params == null ? new JSONObject() : params;
        AlphaPlayBridge bridge = new AlphaPlayBridge(context);
        return switch (method) {
            case "status" -> bridge.statusJson();
            case "verifyRelease" -> bridge.verifyRelease(input.has("manifest") ? input.optJSONObject("manifest") : input);
            case "installPackage" -> bridge.installPackage(
                input.optString("packageName", ""),
                input.optJSONObject("manifest")
            );
            case "installSuite" -> bridge.installSuite(
                input.has("manifest") ? input.optJSONObject("manifest") : input,
                null
            );
            case "uninstallSuite" -> bridge.uninstallSuite();
            default -> new JSONObject()
                .put("ok", false)
                .put("failureCode", "UNKNOWN_METHOD")
                .put("failureMessage", "Unsupported AlphaPlayBridge method: " + method);
        };
    }

    private void dispatch(PluginCall call, String method, JSONObject params) {
        executor.execute(() -> {
            try {
                Context context = getContext();
                if (context == null) {
                    call.reject("Android context unavailable", "CONTEXT_UNAVAILABLE");
                    return;
                }
                JSONObject result = invoke(context, method, params);
                call.resolve(JSObject.fromJSONObject(result));
            } catch (JSONException error) {
                call.reject(error.getMessage() == null ? "Play bridge failed" : error.getMessage(), "PLAY_BRIDGE_ERROR");
            }
        });
    }

    private void emitProgress(String phase, String packageName, String failureCode) {
        JSObject payload = new JSObject();
        payload.put("phase", phase);
        payload.put("packageName", packageName);
        payload.put("failureCode", failureCode);
        notifyListeners("installProgress", payload);
    }
}

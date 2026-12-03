package ai.alphacompute.themebridge;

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
 * Capacitor plugin exposing curated full-OS theme pack switching and toggleable navigation
 * policy overlays to the Alpha Settings UI.
 */
@CapacitorPlugin(name = "AlphaThemeBridge")
public final class AlphaThemeBridgePlugin extends Plugin {
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaThemeBridgePlugin");
        thread.setDaemon(true);
        return thread;
    });

    @Override protected void handleOnDestroy() {
        executor.shutdownNow();
        super.handleOnDestroy();
    }

    /** Returns the curated six-pack theme catalog and navigation mode registry. */
    @PluginMethod public void listThemes(PluginCall call) {
        dispatch(call, "listThemes", call.getData());
    }

    /** Returns active theme pack, navigation mode, and OS overlay availability. */
    @PluginMethod public void getStatus(PluginCall call) {
        dispatch(call, "getStatus", call.getData());
    }

    /** Applies one curated full-OS theme pack atomically across all four RRO targets. */
    @PluginMethod public void applyTheme(PluginCall call) {
        dispatch(call, "applyTheme", call.getData());
    }

    /** Switches between stock Android Recents gestures and focused Home + Back. */
    @PluginMethod public void setNavigationMode(PluginCall call) {
        dispatch(call, "setNavigationMode", call.getData());
    }

    /** Resets theme pack and navigation mode to defaults (Ink Dark + Stock Android gestures). */
    @PluginMethod public void resetTheme(PluginCall call) {
        dispatch(call, "resetTheme", call.getData());
    }

    /** Headless dispatch entry point for broker callers without an active WebView. */
    public static JSONObject invoke(Context context, String method, JSONObject params) throws JSONException {
        JSONObject input = params == null ? new JSONObject() : params;
        AlphaThemeBridge bridge = new AlphaThemeBridge(context);
        return switch (method) {
            case "listThemes" -> bridge.listThemesJson();
            case "getStatus" -> bridge.statusJson();
            case "applyTheme" -> bridge.applyTheme(input.optString("packId", ""));
            case "setNavigationMode" -> bridge.setNavigationMode(input.optString("modeId", ""));
            case "resetTheme" -> bridge.resetDefaults();
            default -> new JSONObject()
                .put("ok", false)
                .put("failureCode", "UNKNOWN_METHOD")
                .put("failureMessage", "Unsupported AlphaThemeBridge method: " + method);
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
                call.reject(error.getMessage() == null ? "Theme bridge failed" : error.getMessage(), "THEME_BRIDGE_ERROR");
            }
        });
    }
}

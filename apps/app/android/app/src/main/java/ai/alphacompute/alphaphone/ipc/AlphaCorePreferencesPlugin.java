package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.Map;
import org.json.JSONObject;

/**
 * In-process {@code AlphaPreferences} Capacitor plugin for AlphaCore's monolith {@code MainActivity},
 * giving monolith builds the exact same shared preference persistence and live change notifications
 * as Alpha NEXT thin apps and the overlay surface.
 */
@CapacitorPlugin(name = "AlphaPreferences")
public final class AlphaCorePreferencesPlugin extends Plugin {
    private ContentObserver observer;

    @Override public void load() {
        Context context = getContext();
        if (context == null) return;
        observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                Context current = getContext();
                if (current == null) return;
                String key = uri == null ? null : uri.getLastPathSegment();
                if (key == null || !AlphaIpcContract.isReadablePreferenceKey(key)) {
                    notifyListeners("changed", new JSObject().put("key", JSONObject.NULL));
                    return;
                }
                String value = AlphaPreferencesProvider.readForCore(current, key);
                notifyListeners("changed", new JSObject()
                    .put("key", key)
                    .put("value", value == null ? JSONObject.NULL : value));
            }
        };
        try {
            context.getContentResolver().registerContentObserver(
                Uri.parse(AlphaIpcContract.PREFERENCES_URI_STRING),
                true,
                observer
            );
        } catch (RuntimeException ignored) {
            observer = null;
        }
    }

    @Override protected void handleOnDestroy() {
        if (observer != null) {
            Context context = getContext();
            if (context != null) {
                try {
                    context.getContentResolver().unregisterContentObserver(observer);
                } catch (RuntimeException ignored) {
                }
            }
            observer = null;
        }
        super.handleOnDestroy();
    }

    /** Reads one shared preference key directly from {@link AlphaPreferencesProvider}. */
    @PluginMethod public void get(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Preferences context unavailable", AlphaIpcContract.FAIL_NOT_READY);
            return;
        }
        String key = call.getString("key");
        if (!AlphaIpcContract.isReadablePreferenceKey(key)) {
            call.reject("Preference key not shared", AlphaIpcContract.FAIL_ROUTE_REFUSED);
            return;
        }
        String launcherValue = call.getString("launcherValue");
        JSObject reply = new JSObject();
        if (launcherValue != null) {
            reply.put("launcherValueSettled", AlphaPreferencesProvider.importLauncherPreference(context, key, launcherValue));
        }
        String value = AlphaPreferencesProvider.readForCore(context, key);
        call.resolve(reply
            .put("found", value != null)
            .put("value", value == null ? JSONObject.NULL : value));
    }

    /** Writes one shared preference key through {@link AlphaPreferencesProvider} and broadcasts changes. */
    @PluginMethod public void set(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Preferences context unavailable", AlphaIpcContract.FAIL_NOT_READY);
            return;
        }
        String key = call.getString("key");
        String value = call.getString("value");
        if (!AlphaIpcContract.isSharedPreferenceKey(key) || value == null) {
            call.reject("Preference key not writable", AlphaIpcContract.FAIL_ROUTE_REFUSED);
            return;
        }
        boolean ok = AlphaPreferencesProvider.writeForCore(context, key, value);
        call.resolve(new JSObject().put("ok", ok));
    }

    /** Removes one shared preference key through {@link AlphaPreferencesProvider} and broadcasts changes. */
    @PluginMethod public void remove(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Preferences context unavailable", AlphaIpcContract.FAIL_NOT_READY);
            return;
        }
        String key = call.getString("key");
        if (!AlphaIpcContract.isSharedPreferenceKey(key)) {
            call.reject("Preference key not writable", AlphaIpcContract.FAIL_ROUTE_REFUSED);
            return;
        }
        boolean ok = AlphaPreferencesProvider.removeForCore(context, key);
        call.resolve(new JSObject().put("ok", ok));
    }

    /** Returns a snapshot of all readable shared preference keys. */
    @PluginMethod public void snapshot(PluginCall call) {
        Context context = getContext();
        if (context == null) {
            call.reject("Preferences context unavailable", AlphaIpcContract.FAIL_NOT_READY);
            return;
        }
        JSObject values = new JSObject();
        for (Map.Entry<String, String> entry : AlphaPreferencesProvider.snapshotForCore(context).entrySet()) {
            values.put(entry.getKey(), entry.getValue());
        }
        call.resolve(new JSObject().put("values", values));
    }
}

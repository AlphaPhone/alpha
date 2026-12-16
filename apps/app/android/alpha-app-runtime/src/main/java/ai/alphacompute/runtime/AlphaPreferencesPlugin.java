package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.PfdStreams;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** Capacitor bridge to {@code AlphaPreferencesProvider} for cross-app appearance, preferences, text scale, and install id. */
@CapacitorPlugin(name = "AlphaPreferences")
public final class AlphaPreferencesPlugin extends Plugin {
    private static final int MAX_WORKERS = 2;
    private static final int MAX_QUEUED_CALLS = 64;
    private static final Object MISSING = new Object();

    private final ConcurrentHashMap<String, Object> cache = new ConcurrentHashMap<>();
    private final AtomicLong cacheEpoch = new AtomicLong();
    private volatile ExecutorService workers;
    private volatile boolean destroyed;
    private volatile ContentObserver observer;

    @Override public void load() {
        destroyed = false;
        cacheEpoch.incrementAndGet();
        cache.clear();
        workers = PfdStreams.newBoundedDaemonPool(MAX_WORKERS, MAX_QUEUED_CALLS, "AlphaPreferences");
        if (!AlphaIpcContract.hasSameSignatureAsCore(getContext())) return;
        observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                if (destroyed || observer == null) return;
                String key = uri == null ? null : uri.getLastPathSegment();
                if (key == null || !AlphaIpcContract.isReadablePreferenceKey(key)) {
                    cacheEpoch.incrementAndGet();
                    cache.clear();
                    notifyListeners("changed", new JSObject().put("key", JSONObject.NULL));
                    return;
                }
                long epoch = cacheEpoch.incrementAndGet();
                cache.remove(key);
                runBackground(() -> {
                    if (destroyed) return;
                    Bundle reply = callProvider(AlphaIpcContract.PREF_METHOD_GET, key, null);
                    if (destroyed) return;
                    String value = reply == null ? null : valueOf(reply);
                    if (reply != null && observer != null && cacheEpoch.get() == epoch) {
                        cache.put(key, value == null ? MISSING : value);
                    }
                    notifyListeners("changed", new JSObject()
                        .put("key", key)
                        .put("value", value == null ? JSONObject.NULL : value));
                });
            }
        };
        try {
            getContext().getContentResolver().registerContentObserver(
                Uri.parse(AlphaIpcContract.PREFERENCES_URI_STRING),
                true,
                observer
            );
        } catch (RuntimeException ignored) {
            observer = null;
        }
    }

    @Override protected void handleOnDestroy() {
        destroyed = true;
        cacheEpoch.incrementAndGet();
        ContentObserver registered = observer;
        observer = null;
        if (registered != null) {
            try {
                getContext().getContentResolver().unregisterContentObserver(registered);
            } catch (RuntimeException ignored) {
            }
        }
        cache.clear();
        ExecutorService pool = workers;
        workers = null;
        PfdStreams.shutdownAndClosePending(pool);
        super.handleOnDestroy();
    }

    @PluginMethod public void get(PluginCall call) {
        String key = call.getString("key");
        if (!AlphaIpcContract.isReadablePreferenceKey(key)) {
            call.reject("Preference key not shared", AlphaIpcContract.FAIL_ROUTE_REFUSED);
            return;
        }
        Object cached = observer != null ? cache.get(key) : null;
        if (cached != null) {
            boolean found = cached != MISSING;
            call.resolve(new JSObject()
                .put("found", found)
                .put("value", found ? cached : JSONObject.NULL));
            return;
        }
        runOnWorker(call, () -> {
            long epoch = cacheEpoch.get();
            Bundle reply = callProvider(AlphaIpcContract.PREF_METHOD_GET, key, null);
            if (reply == null) {
                call.reject("AlphaPreferences unavailable", AlphaIpcContract.FAIL_NOT_READY);
                return;
            }
            String value = valueOf(reply);
            if (!destroyed && observer != null && cacheEpoch.get() == epoch) {
                cache.put(key, value == null ? MISSING : value);
            }
            call.resolve(new JSObject()
                .put("found", value != null)
                .put("value", value == null ? JSONObject.NULL : value));
        });
    }

    @PluginMethod public void set(PluginCall call) {
        String key = call.getString("key");
        String value = call.getString("value");
        if (!AlphaIpcContract.isSharedPreferenceKey(key) || value == null) {
            call.reject("Preference key not writable", AlphaIpcContract.FAIL_ROUTE_REFUSED);
            return;
        }
        runOnWorker(call, () -> {
            long epoch = cacheEpoch.incrementAndGet();
            cache.remove(key);
            Bundle extras = new Bundle();
            extras.putString(AlphaIpcContract.PREF_ARG_VALUE, value);
            Bundle reply = callProvider(AlphaIpcContract.PREF_METHOD_SET, key, extras);
            boolean ok = reply != null && reply.getBoolean(AlphaIpcContract.PREF_RESULT_OK, false);
            if (ok && !destroyed && observer != null && cacheEpoch.get() == epoch) {
                cache.put(key, value);
            }
            call.resolve(new JSObject().put("ok", ok));
        });
    }

    @PluginMethod public void remove(PluginCall call) {
        String key = call.getString("key");
        if (!AlphaIpcContract.isSharedPreferenceKey(key)) {
            call.reject("Preference key not writable", AlphaIpcContract.FAIL_ROUTE_REFUSED);
            return;
        }
        runOnWorker(call, () -> {
            long epoch = cacheEpoch.incrementAndGet();
            cache.remove(key);
            Bundle reply = callProvider(AlphaIpcContract.PREF_METHOD_REMOVE, key, null);
            boolean ok = reply != null && reply.getBoolean(AlphaIpcContract.PREF_RESULT_OK, false);
            if (ok && !destroyed && observer != null && cacheEpoch.get() == epoch) {
                cache.put(key, MISSING);
            }
            call.resolve(new JSObject().put("ok", ok));
        });
    }

    @PluginMethod public void snapshot(PluginCall call) {
        runOnWorker(call, () -> {
            long epoch = cacheEpoch.get();
            Bundle reply = callProvider(AlphaIpcContract.PREF_METHOD_SNAPSHOT, null, null);
            JSObject values = new JSObject();
            if (reply != null) {
                Bundle bundle = reply.getBundle(AlphaIpcContract.PREF_RESULT_SNAPSHOT);
                if (bundle == null) bundle = reply;
                boolean canCache = !destroyed && observer != null && cacheEpoch.get() == epoch;
                for (String key : AlphaIpcContract.READABLE_PREFERENCE_KEYS) {
                    String value = bundle.getString(key);
                    if (value != null) {
                        values.put(key, value);
                        if (canCache && cacheEpoch.get() == epoch) cache.put(key, value);
                    } else if (canCache && cacheEpoch.get() == epoch) {
                        cache.put(key, MISSING);
                    }
                }
            }
            call.resolve(new JSObject().put("values", values));
        });
    }

    private void runOnWorker(PluginCall call, Runnable work) {
        ExecutorService pool = workers;
        if (destroyed || pool == null) {
            call.reject("AlphaPreferences unavailable", AlphaIpcContract.FAIL_NOT_READY);
            return;
        }
        try {
            pool.execute(work);
        } catch (RejectedExecutionException closed) {
            call.reject("AlphaPreferences unavailable", AlphaIpcContract.FAIL_NOT_READY);
        }
    }

    private void runBackground(Runnable work) {
        ExecutorService pool = workers;
        if (destroyed || pool == null) return;
        try {
            pool.execute(work);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private static String valueOf(Bundle reply) {
        if (!reply.getBoolean(AlphaIpcContract.PREF_RESULT_FOUND, false)) return null;
        return reply.getString(AlphaIpcContract.PREF_ARG_VALUE);
    }

    private Bundle callProvider(String method, String key, Bundle extras) {
        if (destroyed || !AlphaIpcContract.hasSameSignatureAsCore(getContext())) return null;
        try {
            return getContext().getContentResolver().call(
                Uri.parse(AlphaIpcContract.PREFERENCES_URI_STRING),
                method,
                key,
                extras
            );
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}

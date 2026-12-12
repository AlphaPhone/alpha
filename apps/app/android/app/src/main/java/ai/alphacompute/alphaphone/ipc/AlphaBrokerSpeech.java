package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.alphaphone.AlphaCoreSpeechHost;
import ai.alphacompute.ipc.IAlphaEventCallback;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.RemoteCallbackList;
import android.os.RemoteException;
import androidx.core.content.ContextCompat;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Speech events and in-flight replies for one signed Binder client. */
final class AlphaBrokerSpeech implements AutoCloseable {
    record Client(int uid, String packageName) {}

    private final Client client;
    private final Supplier<BooleanSupplier> admission;
    private final AtomicLong sequence = new AtomicLong();
    private final RemoteCallbackList<IAlphaEventCallback> observers = new RemoteCallbackList<>() {
        @Override public void onCallbackDied(IAlphaEventCallback callback) {
            releaseIfUnused();
        }
    };
    private volatile Visit active;
    private boolean closed;

    AlphaBrokerSpeech(Client client, Supplier<BooleanSupplier> admission) {
        this.client = client;
        this.admission = admission;
    }

    static AutoCloseable observeLock(Context context, Runnable retire) {
        var filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_BACKGROUND);
        var receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context source, Intent event) {
                String action = event == null ? null : event.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action) || Intent.ACTION_USER_BACKGROUND.equals(action)) retire.run();
            }
        };
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        return () -> context.unregisterReceiver(receiver);
    }

    synchronized void register(IAlphaEventCallback callback) {
        if (!closed) observers.register(callback);
    }

    void unregister(IAlphaEventCallback callback) {
        if (observers.unregister(callback)) releaseIfUnused();
    }

    private synchronized void releaseIfUnused() {
        if (observers.getRegisteredCallbackCount() == 0) retire();
    }

    synchronized Visit open() {
        if (closed) return null;
        if (active != null && active.current()) return active;
        retire();
        BooleanSupplier admitted = admission.get();
        if (!admitted.getAsBoolean()) return null;
        active = new Visit(admitted);
        return active;
    }

    synchronized void retire() {
        Visit old = active;
        active = null;
        if (old != null) old.release();
    }

    @Override public synchronized void close() {
        closed = true;
        observers.kill();
        retire();
    }

    private List<IAlphaEventCallback> listeners() {
        synchronized (observers) {
            int count = observers.beginBroadcast();
            try {
                List<IAlphaEventCallback> callbacks = new ArrayList<>(count);
                for (int index = 0; index < count; index++) callbacks.add(observers.getBroadcastItem(index));
                return callbacks;
            } finally {
                observers.finishBroadcast();
            }
        }
    }

    final class Visit implements AlphaCoreSpeechHost.EventSink {
        private final BooleanSupplier admitted;
        private final List<Capture> captures = new CopyOnWriteArrayList<>();
        private volatile boolean retired;
        private AlphaCoreSpeechHost host;

        private Visit(BooleanSupplier admitted) {
            this.admitted = admitted;
        }

        boolean current() {
            if (retired || active != this) return false;
            if (!admitted.getAsBoolean()) retired = true;
            return !retired && active == this;
        }

        synchronized AlphaCoreSpeechHost host(Context context) {
            if (!current()) return null;
            if (host == null) host = AlphaCoreSpeechHost.forBroker(context, client.uid(), this);
            return host;
        }

        private synchronized void release() {
            retired = true;
            for (Capture capture : captures) capture.response.complete(null);
            captures.clear();
            if (host != null) host.close();
            host = null;
        }

        synchronized Capture capture(String plugin) {
            if (!current()) return null;
            Capture capture = new Capture(plugin);
            captures.add(capture);
            return capture;
        }

        @Override public void emit(String plugin, String name, JSONObject data) {
            if (plugin == null || plugin.isBlank() || name == null || name.isBlank() || !current()) return;
            JSONObject payload = data == null ? new JSONObject() : data;
            try {
                for (Capture capture : captures) {
                    if (plugin.equals(capture.plugin)) capture.append(name, payload);
                }
                List<IAlphaEventCallback> callbacks = listeners();
                if (callbacks.isEmpty()) return;
                String wrapped = new JSONObject().put("plugin", plugin).put("name", name).put("payload", payload).toString();
                long index = sequence.incrementAndGet();
                for (IAlphaEventCallback callback : callbacks) {
                    if (!current()) return;
                    try {
                        callback.onEvent("speechEvent", index, wrapped);
                    } catch (RemoteException ignored) {
                    }
                }
            } catch (JSONException ignored) {
            }
        }

        final class Capture implements AutoCloseable {
            final CompletableFuture<String> response = new CompletableFuture<>();
            private final String plugin;
            private final JSONArray events = new JSONArray();
            private boolean playbackStopped;

            private Capture(String plugin) {
                this.plugin = plugin;
            }

            private synchronized void append(String name, JSONObject data) throws JSONException {
                if (events.length() < 256) events.put(new JSONObject().put("name", name).put("payload", data));
                playbackStopped |= "playbackStopped".equals(name) || "playbackEnded".equals(name) || "playbackFailed".equals(name);
            }

            synchronized String reply(JSONObject data) throws JSONException {
                if (!current()) return null;
                JSONObject out = new JSONObject().put("ok", true).put("result", data == null ? new JSONObject() : data);
                if (events.length() > 0) out.put("events", events);
                if (playbackStopped) out.put("playbackStopped", true);
                return out.toString();
            }

            @Override public void close() {
                captures.remove(this);
                response.complete(null);
            }
        }
    }
}

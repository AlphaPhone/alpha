package ai.alphacompute.runtime;

import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaPlatformBroker;
import android.os.DeadObjectException;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Core-proxied {@code ElizaCloudSpeech} Capacitor plugin delegating cloud speech and
 * voice streaming to AlphaCore and relaying {@code voiceEvent} and
 * {@code cloudSpeechEvent} callbacks back to the suite app WebView.
 */
@CapacitorPlugin(name = "ElizaCloudSpeech")
public final class RemoteCloudSpeechPlugin extends CorePluginProxy {
    private static final String WRAPPED_SPEECH_EVENT = "speechEvent";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object observerLock = new Object();
    private final AtomicReference<IBinder> registeredBrokerBinder = new AtomicReference<>();
    private volatile boolean destroyed;

    private final IAlphaEventCallback.Stub speechObserver = new IAlphaEventCallback.Stub() {
        @Override public void onEvent(String subId, long index, String eventJson) {
            if (destroyed || !WRAPPED_SPEECH_EVENT.equals(subId)) return;
            relayWrappedSpeechEvent(eventJson);
        }

        @Override public void onEnd(String subId, String kind, String failCode) {
            registeredBrokerBinder.set(null);
        }
    };

    @Override protected String corePluginName() { return "ElizaCloudSpeech"; }

    @Override public void load() {
        destroyed = false;
        super.load();
        registerObserverAsync();
    }

    @Override protected void handleOnDestroy() {
        destroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        IBinder previous;
        synchronized (observerLock) {
            previous = registeredBrokerBinder.getAndSet(null);
        }
        if (previous != null) {
            IAlphaPlatformBroker broker = peekBroker();
            if (broker != null) {
                try {
                    broker.unregisterSpeechObserver(speechObserver);
                } catch (RemoteException | SecurityException ignored) {
                }
            }
        }
        super.handleOnDestroy();
    }

    @PluginMethod public void prewarmCloudSpeech(PluginCall call) { forwardCloudSpeech(call, "prewarmCloudSpeech"); }
    @PluginMethod public void cloudStreamTiming(PluginCall call) { forwardCloudSpeech(call, "cloudStreamTiming"); }
    @PluginMethod public void startCloudSpeech(PluginCall call) { forwardCloudSpeech(call, "startCloudSpeech"); }
    @PluginMethod public void stopCloudSpeech(PluginCall call) { forwardCloudSpeech(call, "stopCloudSpeech"); }
    @PluginMethod public void cancelCloudSpeech(PluginCall call) { forwardCloudSpeech(call, "cancelCloudSpeech"); }
    @PluginMethod public void speakCloudSpeech(PluginCall call) { forwardCloudSpeech(call, "speakCloudSpeech"); }
    @PluginMethod public void setCloudSpeechMuted(PluginCall call) { forwardCloudSpeech(call, "setCloudSpeechMuted"); }
    @PluginMethod public void setCloudSpeechOutputMuted(PluginCall call) { forwardCloudSpeech(call, "setCloudSpeechOutputMuted"); }
    @PluginMethod public void startVoice(PluginCall call) { forwardCloudSpeech(call, "startVoice"); }
    @PluginMethod public void updateVoiceContext(PluginCall call) { forwardCloudSpeech(call, "updateVoiceContext"); }
    @PluginMethod public void commitVoice(PluginCall call) { forwardCloudSpeech(call, "commitVoice"); }
    @PluginMethod public void cancelVoice(PluginCall call) { forwardCloudSpeech(call, "cancelVoice"); }
    @PluginMethod public void stopVoice(PluginCall call) { forwardCloudSpeech(call, "stopVoice"); }
    @PluginMethod public void setVoiceMuted(PluginCall call) { forwardCloudSpeech(call, "setVoiceMuted"); }
    @PluginMethod public void setVoiceOutputMuted(PluginCall call) { forwardCloudSpeech(call, "setVoiceOutputMuted"); }
    @PluginMethod public void streamTextTurn(PluginCall call) { forwardCloudSpeech(call, "streamTextTurn"); }
    @PluginMethod public void cancelTextTurn(PluginCall call) { forwardCloudSpeech(call, "cancelTextTurn"); }
    @Override @PluginMethod public void requestPermissions(PluginCall call) { forwardCloudSpeech(call, "requestPermissions"); }

    private void registerObserverAsync() {
        if (destroyed) return;
        runBackground(() -> {
            if (destroyed) return;
            IAlphaPlatformBroker broker = connectBroker();
            if (broker != null) ensureObserverRegistered(broker);
        });
    }

    private boolean ensureObserverRegistered(IAlphaPlatformBroker broker) {
        if (destroyed || broker == null) return false;
        IBinder remote = broker.asBinder();
        if (remote == null) return false;
        synchronized (observerLock) {
            if (destroyed) return false;
            if (registeredBrokerBinder.get() == remote) return true;
            try {
                broker.registerSpeechObserver(speechObserver);
                if (destroyed) {
                    try {
                        broker.unregisterSpeechObserver(speechObserver);
                    } catch (RemoteException | SecurityException ignored) {
                    }
                    return false;
                }
                registeredBrokerBinder.set(remote);
                return true;
            } catch (RemoteException | SecurityException failed) {
                registeredBrokerBinder.compareAndSet(remote, null);
                if (failed instanceof DeadObjectException) invalidateBroker(broker);
                return false;
            }
        }
    }

    private void forwardCloudSpeech(PluginCall call, String method) {
        String argsJson = call.getData() == null ? "{}" : call.getData().toString();
        runOnWorker(call, () -> {
            IAlphaPlatformBroker broker = connectBroker();
            if (broker == null) {
                call.reject("AlphaCoreUnavailable", "AlphaCoreUnavailable");
                return;
            }
            boolean liveObserverActive = ensureObserverRegistered(broker);
            try {
                String raw = broker.corePluginCall(corePluginName(), method, argsJson);
                if (!liveObserverActive) {
                    relayInlineSpeechEvents(raw);
                }
                resolveCoreReply(call, raw);
            } catch (RemoteException | SecurityException refused) {
                if (refused instanceof DeadObjectException) {
                    registeredBrokerBinder.set(null);
                    invalidateBroker(broker);
                }
                String code = refused instanceof SecurityException ? "Rejected" : "AlphaCoreUnavailable";
                call.reject(code, code);
            }
        });
    }

    private void relayWrappedSpeechEvent(String eventJson) {
        if (destroyed || eventJson == null || eventJson.isBlank()) return;
        try {
            JSONObject wrapper = new JSONObject(eventJson);
            String plugin = wrapper.optString("plugin", "");
            if (!corePluginName().equals(plugin)) return;
            String name = wrapper.optString("event", wrapper.optString("name", ""));
            if (name.isEmpty()) return;
            JSONObject payload = wrapper.optJSONObject("data");
            if (payload == null) payload = wrapper.optJSONObject("payload");
            postSpeechEvent(name, payload == null ? new JSObject() : JSObject.fromJSONObject(payload));
        } catch (JSONException ignored) {
        }
    }

    private void relayInlineSpeechEvents(String raw) {
        if (destroyed || raw == null || raw.isBlank()) return;
        try {
            JSONObject parsed = new JSONObject(raw);
            JSONArray events = parsed.optJSONArray("events");
            if (events == null) return;
            for (int index = 0; index < events.length(); index++) {
                JSONObject item = events.optJSONObject(index);
                if (item == null) continue;
                String name = item.optString("name", item.optString("event", ""));
                JSONObject payload = item.optJSONObject("payload");
                if (payload == null) payload = item.optJSONObject("data");
                if (!name.isEmpty()) {
                    postSpeechEvent(name, payload == null ? new JSObject() : JSObject.fromJSONObject(payload));
                }
            }
        } catch (JSONException ignored) {
        }
    }

    private void postSpeechEvent(String eventName, JSObject payload) {
        mainHandler.post(() -> {
            if (!destroyed) {
                notifyListeners(eventName, payload);
            }
        });
    }
}

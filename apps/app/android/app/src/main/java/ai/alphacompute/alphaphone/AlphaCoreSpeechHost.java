package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.AlphaLocalSpeechPlugin.Storage;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import androidx.appcompat.app.AppCompatActivity;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Headless host running the genuine {@link AlphaLocalSpeechPlugin} and {@link AlphaCloudSpeechPlugin}
 * pipelines inside the {@code VoiceInteractionSession} overlay without duplicating speech or audio-focus logic.
 */
public final class AlphaCoreSpeechHost implements AutoCloseable {
    @FunctionalInterface
    public interface EventSink {
        void emit(String pluginName, String eventName, JSONObject data);
    }

    private final HeadlessLocalSpeech localSpeech;
    private final HeadlessCloudSpeech cloudSpeech;
    private final Map<String, Method> localMethods;
    private final Map<String, Method> cloudMethods;
    private volatile boolean closed;

    public AlphaCoreSpeechHost(Context context, EventSink sink) {
        this(context, sink, on -> {}, Storage.BROKER);
    }

    public static AlphaCoreSpeechHost forBroker(Context context, int uid, EventSink sink) {
        if (uid < 0) throw new IllegalArgumentException("A broker caller is required");
        return new AlphaCoreSpeechHost(context, sink, on -> {}, Storage.BROKER, "client-" + uid + "-");
    }

    public static BooleanSupplier brokerOwner(Context context) {
        var owner = AlphaAgentCredentials.owner(context);
        return () -> owner != null && owner.equals(AlphaAgentCredentials.owner(context));
    }

    public static AlphaCoreSpeechHost forOverlay(Context context, EventSink sink) {
        return new AlphaCoreSpeechHost(context, sink, on -> {}, Storage.OVERLAY);
    }

    /** {@code keepScreenOn} keeps the window that shows this host's speech awake while Talk holds the engine. */
    public AlphaCoreSpeechHost(Context context, EventSink sink, Consumer<Boolean> keepScreenOn) {
        this(context, sink, keepScreenOn, Storage.SHEET);
    }

    private AlphaCoreSpeechHost(Context context, EventSink sink, Consumer<Boolean> keepScreenOn, Storage storage) {
        this(context, sink, keepScreenOn, storage, "");
    }

    private AlphaCoreSpeechHost(Context context, EventSink sink, Consumer<Boolean> keepScreenOn, Storage storage, String namespace) {
        Context appContext = context.getApplicationContext();
        this.localSpeech = new HeadlessLocalSpeech(appContext, (event, data) -> sink.emit("AlphaVoiceCloud", event, data), keepScreenOn, storage, namespace);
        this.cloudSpeech = new HeadlessCloudSpeech(appContext, (event, data) -> sink.emit("ElizaCloudSpeech", event, data));
        this.localMethods = indexPluginMethods(storage == Storage.OVERLAY ? HeadlessLocalSpeech.class : AlphaLocalSpeechPlugin.class);
        this.cloudMethods = indexPluginMethods(AlphaCloudSpeechPlugin.class);
        try {
            this.localSpeech.load();
            this.cloudSpeech.load();
        } catch (RuntimeException unavailable) {
            close();
            throw unavailable;
        }
    }

    /** Invokes a {@code AlphaVoiceCloud} or {@code ElizaCloudSpeech} method headlessly. */
    public boolean dispatch(
        String pluginName,
        String methodName,
        String callId,
        JSONObject options,
        Consumer<JSONObject> resolve,
        BiConsumer<String, String> reject
    ) {
        if (closed) {
            reject.accept("UNAVAILABLE", "Overlay speech host closed");
            return true;
        }
        Plugin target;
        Method method;
        if ("AlphaVoiceCloud".equals(pluginName)) {
            target = localSpeech;
            method = localMethods.get(methodName);
        } else if ("ElizaCloudSpeech".equals(pluginName)) {
            target = cloudSpeech;
            method = cloudMethods.get(methodName);
        } else {
            return false;
        }
        if (method == null) {
            reject.accept("UNIMPLEMENTED", "Unsupported method " + pluginName + "." + methodName);
            return true;
        }
        JSObject data;
        try {
            data = options == null ? new JSObject() : JSObject.fromJSONObject(options);
        } catch (JSONException malformed) {
            data = new JSObject();
        }
        PluginCall call = speechCall(pluginName, callId, methodName, data, resolve, reject);
        try {
            method.invoke(target, call);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getTargetException();
            reject.accept("ERROR", cause == null ? "Speech call failed" : String.valueOf(cause.getMessage()));
        } catch (IllegalAccessException | RuntimeException failure) {
            reject.accept("ERROR", failure.getMessage() == null ? "Speech call failed" : failure.getMessage());
        }
        return true;
    }

    public void transcribeSavedNoteWindow(String request, AlphaLocalSpeechPlugin.WavSource source,
        Consumer<JSONObject> resolve, BiConsumer<String, String> reject) {
        if (closed) {
            reject.accept("UNAVAILABLE", "The local recognizer is unavailable");
            return;
        }
        var options = new JSObject().put("requestId", request);
        localSpeech.transcribeNoteWindow(speechCall("AlphaVoiceCloud", request, "transcribeSavedNote", options, resolve, reject), source);
    }

    private static PluginCall speechCall(String pluginName, String callId, String method, JSObject data,
        Consumer<JSONObject> resolve, BiConsumer<String, String> reject) {
        return new PluginCall(null, pluginName, callId, method, data) {
            @Override public void resolve(JSObject result) {
                resolve.accept(result == null ? new JSONObject() : result);
            }

            @Override public void resolve() {
                resolve.accept(new JSONObject());
            }

            @Override public void reject(String message, String code, Exception cause, JSObject errorData) {
                reject.accept(code == null || code.isEmpty() ? "ERROR" : code, message == null ? "Speech error" : message);
            }
        };
    }

    /** Notifies both speech pipelines that the Ask Alpha overlay became visible. */
    public void onOverlayShow() {
        if (closed) return;
        localSpeech.onOverlayResume();
        cloudSpeech.onOverlayResume();
    }

    /** Notifies both speech pipelines that the Ask Alpha overlay hid. */
    public void onOverlayHide() {
        if (closed) return;
        localSpeech.onOverlayPause();
        cloudSpeech.onOverlayPause();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        localSpeech.onOverlayDestroy();
        cloudSpeech.onOverlayDestroy();
    }

    private static Map<String, Method> indexPluginMethods(Class<?> pluginClass) {
        Map<String, Method> methods = new HashMap<>();
        for (Class<?> cursor = pluginClass; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            for (Method method : cursor.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(PluginMethod.class)) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 1 || params[0] != PluginCall.class) continue;
                if (!methods.containsKey(method.getName())) {
                    method.setAccessible(true);
                    methods.put(method.getName(), method);
                }
            }
        }
        return Collections.unmodifiableMap(methods);
    }

    private static PermissionState microphoneState(Context context) {
        return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            ? PermissionState.GRANTED
            : PermissionState.DENIED;
    }

    static final class HeadlessLocalSpeech extends AlphaLocalSpeechPlugin {
        private final Context appContext;
        private final BiConsumer<String, JSONObject> events;
        private final Consumer<Boolean> screen;
        private final boolean overlay;

        HeadlessLocalSpeech(Context appContext, BiConsumer<String, JSONObject> events, Consumer<Boolean> screen, Storage storage) {
            this(appContext, events, screen, storage, "");
        }

        private HeadlessLocalSpeech(Context appContext, BiConsumer<String, JSONObject> events, Consumer<Boolean> screen, Storage storage, String namespace) {
            super(storage, namespace);
            this.appContext = appContext;
            this.events = events;
            this.screen = screen;
            this.overlay = storage == Storage.OVERLAY;
        }

        @Override protected ResidentRoute residentRoute(String ownerId) {
            if (!overlay) return super.residentRoute(ownerId);
            return () -> AlphaTalkTransport.openOverlay(appContext, ownerId);
        }

        @Override @PluginMethod public void startRecording(PluginCall call) {
            if (overlay && (!AlphaIpcContract.isInteractiveAndUnlocked(appContext)
                || microphoneState(appContext) != PermissionState.GRANTED)) {
                call.reject("Microphone unavailable", "permission-denied");
                return;
            }
            super.startRecording(call);
        }

        @PluginMethod public void discardRecording(PluginCall call) {
            String id = call.getString("recordingId");
            if (id == null || id.isBlank()) {
                call.reject("Missing recording ID");
                return;
            }
            if (recording().selected(id) != null) recording().discard(id);
            call.resolve();
        }

        @Override protected void keepScreenOn(boolean on) {
            screen.accept(on);
        }

        @Override public Context getContext() {
            return appContext;
        }

        @Override public AppCompatActivity getActivity() {
            return null;
        }

        @Override protected boolean isHeadlessHost() {
            return true;
        }

        @Override public Map<String, PermissionState> getPermissionStates() {
            return Collections.singletonMap("microphone", microphoneState(appContext));
        }

        @Override public void requestPermissions(PluginCall call) {
            checkPermissions(call);
        }

        @Override protected boolean launch(PluginCall call, Runnable request) {
            call.reject("Microphone permission must be granted before using voice in the overlay", "permission-denied");
            return false;
        }

        @Override protected void deliverPluginEvent(String eventName, JSObject data, boolean retainUntilConsumed) {
            events.accept(eventName, data == null ? new JSONObject() : data);
        }
    }

    private static final class HeadlessCloudSpeech extends AlphaCloudSpeechPlugin {
        private final Context appContext;
        private final BiConsumer<String, JSONObject> events;

        HeadlessCloudSpeech(Context appContext, BiConsumer<String, JSONObject> events) {
            this.appContext = appContext;
            this.events = events;
        }

        @Override public Context getContext() {
            return appContext;
        }

        @Override public AppCompatActivity getActivity() {
            return null;
        }

        @Override public Map<String, PermissionState> getPermissionStates() {
            return Collections.singletonMap("microphone", microphoneState(appContext));
        }

        @Override public void requestPermissions(PluginCall call) {
            checkPermissions(call);
        }

        @Override protected boolean launch(PluginCall call, Runnable request) {
            call.reject("Microphone permission must be granted before using cloud voice in the overlay", "permission-denied");
            return false;
        }

        @Override protected void notifyListeners(String eventName, JSObject data, boolean retainUntilConsumed) {
            events.accept(eventName, data == null ? new JSONObject() : data);
        }
    }
}

package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaPlatformBroker;
import ai.alphacompute.ipc.PfdStreams;
import android.os.DeadObjectException;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.webkit.WebView;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONException;
import org.json.JSONObject;

/** Drop-in Capacitor {@code ElizaSignIn} proxy delegating sign-in queries, lease upgrades, and {@code signInSettled} broadcasts to {@link IAlphaPlatformBroker}. */
@CapacitorPlugin(name = "ElizaSignIn")
public final class RemoteSignInPlugin extends Plugin {
    private static final int MAX_WORKERS = 4;
    private static final int MAX_QUEUED_WORK = 64;

    private final ExecutorService workers = PfdStreams.newBoundedDaemonPool(MAX_WORKERS, MAX_QUEUED_WORK, "AlphaRemoteSignIn");
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicReference<IBinder> registeredBrokerBinder = new AtomicReference<>();
    private volatile boolean destroyed;
    private CoreServiceConnector<IAlphaPlatformBroker> connector;

    private static final String BILLING_RETURN_DOM_EVENT = "window.dispatchEvent(new CustomEvent('alpha-billing-return'))";

    private final IAlphaEventCallback.Stub signInObserver = new IAlphaEventCallback.Stub() {
        @Override public void onEvent(String subId, long index, String eventJson) {
            if (destroyed) return;
            String eventName = subId == null || subId.isBlank() ? "signInSettled" : subId;
            if (AlphaIpcContract.CREDENTIAL_RETIRED.equals(eventName)) {
                mainHandler.post(() -> notifyPage(AlphaIpcContract.CREDENTIAL_RETIRED_SCRIPT));
                return;
            }
            if (!"signInSettled".equals(eventName)
                && !"billingReturned".equals(eventName)
                && !"signInReadinessChanged".equals(eventName)) {
                return;
            }
            JSObject payload;
            try {
                payload = eventJson == null || eventJson.isBlank() ? new JSObject() : new JSObject(eventJson);
            } catch (JSONException malformed) {
                payload = new JSObject();
            }
            JSObject finalPayload = payload;
            mainHandler.post(() -> {
                if (destroyed) return;
                notifyListeners(eventName, finalPayload);
                if ("billingReturned".equals(eventName)) notifyPage(BILLING_RETURN_DOM_EVENT);
            });
        }

        @Override public void onEnd(String subId, String kind, String failCode) {
            registeredBrokerBinder.set(null);
        }
    };

    private void notifyPage(String script) {
        if (destroyed) return;
        var bridge = getBridge();
        WebView page = bridge == null ? null : bridge.getWebView();
        if (page != null) page.evaluateJavascript(script, null);
    }

    @Override public void load() {
        super.load();
        destroyed = false;
        connector = new CoreServiceConnector<>(getContext(), AlphaIpcContract.ACTION_PLATFORM_BROKER, IAlphaPlatformBroker.Stub::asInterface);
        connector.warmUp();
        registerObserverAsync();
    }

    @Override protected void handleOnDestroy() {
        destroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        IBinder previouslyRegistered = registeredBrokerBinder.getAndSet(null);
        if (previouslyRegistered != null && connector != null) {
            IAlphaPlatformBroker broker = connector.peekConnected();
            if (broker != null) {
                try {
                    broker.unregisterSignInObserver(signInObserver);
                } catch (RemoteException | SecurityException ignored) {
                }
            }
        }
        if (connector != null) connector.close();
        PfdStreams.shutdownAndClosePending(workers);
        super.handleOnDestroy();
    }

    @PluginMethod public void startEmail(PluginCall call) { forward(call, "startEmail"); }
    @PluginMethod public void startPhone(PluginCall call) { forward(call, "startPhone"); }
    @PluginMethod public void startGoogle(PluginCall call) { forward(call, "startGoogle"); }
    @PluginMethod public void upgradeMailLease(PluginCall call) { forward(call, "upgradeMailLease"); }
    @PluginMethod public void cancelMailLeaseUpgrade(PluginCall call) { forward(call, "cancelMailLeaseUpgrade"); }
    @PluginMethod public void reauthenticate(PluginCall call) { forward(call, "reauthenticate"); }
    @PluginMethod public void resend(PluginCall call) { forward(call, "resend"); }
    @PluginMethod public void verify(PluginCall call) { forward(call, "verify"); }
    @PluginMethod public void sendFactorCode(PluginCall call) { forward(call, "sendFactorCode"); }
    @PluginMethod public void cancel(PluginCall call) { forward(call, "cancel"); }
    @PluginMethod public void signOut(PluginCall call) { forward(call, "signOut"); }
    @PluginMethod public void status(PluginCall call) { forward(call, "status"); }
    @PluginMethod public void serviceInfo(PluginCall call) { forward(call, "serviceInfo"); }

    private void registerObserverAsync() {
        if (destroyed) return;
        try {
            workers.execute(() -> {
                if (destroyed) return;
                CoreServiceConnector<IAlphaPlatformBroker> current = connector;
                IAlphaPlatformBroker broker = current == null ? null : current.connect();
                if (broker == null) return;
                ensureObserverRegistered(broker);
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void ensureObserverRegistered(IAlphaPlatformBroker broker) {
        if (destroyed || broker == null) return;
        IBinder remote = broker.asBinder();
        if (remote == null) return;
        IBinder previous = registeredBrokerBinder.get();
        if (previous == remote) return;
        if (!registeredBrokerBinder.compareAndSet(previous, remote)) return;
        try {
            broker.registerSignInObserver(signInObserver);
            if (destroyed) {
                registeredBrokerBinder.compareAndSet(remote, null);
                try {
                    broker.unregisterSignInObserver(signInObserver);
                } catch (RemoteException | SecurityException ignored) {
                }
            }
        } catch (RemoteException | SecurityException failed) {
            registeredBrokerBinder.compareAndSet(remote, null);
            if (failed instanceof DeadObjectException && connector != null) {
                connector.invalidate(broker);
            }
        }
    }

    private void forward(PluginCall call, String method) {
        String argsJson = call.getData() == null ? "{}" : call.getData().toString();
        try {
            workers.execute(() -> {
                boolean statusQuery = "status".equals(method);
                CoreServiceConnector<IAlphaPlatformBroker> current = connector;
                IAlphaPlatformBroker broker = current == null ? null : current.connect();
                if (broker == null) {
                    if (statusQuery) {
                        call.resolve(signedOutStatus());
                    } else {
                        call.reject("Sign-in service unavailable", "unavailable");
                    }
                    return;
                }
                ensureObserverRegistered(broker);
                try {
                    String raw = broker.signInCall(method, argsJson);
                    if (raw == null || raw.isBlank()) {
                        if (statusQuery) {
                            call.resolve(signedOutStatus());
                        } else {
                            call.reject("Sign-in request rejected", "rejected");
                        }
                        return;
                    }
                    JSObject parsed = new JSObject(raw);
                    if (parsed.has("error") && !parsed.optBoolean("ok", true)) {
                        if (statusQuery) {
                            call.resolve(signedOutStatus());
                            return;
                        }
                        String code = normalizeFailureCode(parsed.optString("error", "rejected"), "rejected");
                        String message = parsed.optString("message", code);
                        call.reject(message, code);
                        return;
                    }
                    if (statusQuery) {
                        call.resolve(normalizeStatusReply(parsed));
                        return;
                    }
                    call.resolve(parsed);
                } catch (JSONException malformed) {
                    if (statusQuery) {
                        call.resolve(signedOutStatus());
                    } else {
                        call.reject("Malformed sign-in reply", "unavailable");
                    }
                } catch (RemoteException | SecurityException refused) {
                    if (refused instanceof DeadObjectException) {
                        registeredBrokerBinder.set(null);
                        current.invalidate(broker);
                    }
                    if (statusQuery && refused instanceof RemoteException) {
                        call.resolve(signedOutStatus());
                        return;
                    }
                    String code = refused instanceof SecurityException ? "rejected" : "unavailable";
                    call.reject(code, code);
                }
            });
        } catch (RejectedExecutionException closed) {
            if ("status".equals(method)) {
                call.resolve(signedOutStatus());
            } else {
                call.reject("Sign-in service unavailable", "unavailable");
            }
        }
    }

    /** Normalizes broker error codes to the lowercase {@code FailureWire} codes expected by {@code @elizaos/os-bridges}. */
    static String normalizeFailureCode(String code, String fallback) {
        if (code == null || code.isEmpty()) return fallback;
        return switch (code) {
            case "cancelled", "busy", "invalid-input", "wrong-code", "expired",
                "too-many-attempts", "unavailable", "google-unavailable", "wrong-account", "rejected" -> code;
            case "Unavailable", "SignInUnavailable", "MalformedSignInReply" -> "unavailable";
            case "Rejected", "UNIMPLEMENTED" -> "rejected";
            default -> fallback;
        };
    }

    private static JSObject signedOutStatus() {
        return new JSObject()
            .put("environment", "production")
            .put("methodsKnown", false)
            .put("email", false)
            .put("sms", false)
            .put("google", false)
            .put("googleMode", "browser")
            .put("account", new JSObject().put("signedIn", false));
    }

    /** Normalizes a broker {@code ElizaSignIn.status()} reply to match {@code @elizaos/os-bridges}'s schema. */
    static JSObject normalizeStatusReply(JSObject raw) throws JSONException {
        JSObject out = new JSObject();
        out.put("environment", raw.optString("environment", "production"));
        out.put("methodsKnown", raw.optBoolean("methodsKnown", false));
        out.put("email", raw.optBoolean("email", false));
        out.put("sms", raw.optBoolean("sms", false));
        out.put("google", raw.optBoolean("google", false));
        String googleMode = raw.optString("googleMode", "browser");
        out.put("googleMode", "picker".equals(googleMode) ? "picker" : "browser");

        JSONObject rawAccount = raw.optJSONObject("account");
        boolean signedIn = rawAccount != null
            ? rawAccount.optBoolean("signedIn", false)
            : raw.optBoolean("signedIn", false);
        JSObject account = new JSObject();
        if (signedIn && rawAccount != null) {
            String userId = rawAccount.optString("userId", "");
            String orgId = rawAccount.optString("organizationId", "");
            String credId = rawAccount.optString("credentialId", raw.optString("credentialId", ""));
            Object expiresAt = rawAccount.opt("keyExpiresAt");
            long expiresAtMs = expiresAt instanceof Number number ? number.longValue() : 0L;
            if (!userId.isEmpty() && !orgId.isEmpty() && !credId.isEmpty() && expiresAtMs > 0L) {
                account.put("signedIn", true);
                account.put("userId", userId);
                account.put("organizationId", orgId);
                account.put("credentialId", credId);
                account.put("keyExpiresAt", expiresAtMs);
            } else {
                account.put("signedIn", false);
            }
        } else {
            account.put("signedIn", false);
        }
        out.put("account", account);
        return out;
    }
}

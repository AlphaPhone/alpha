// spec/app/account/signIn.md, "Story: Choose how to sign in"; spec/app/account/session.md, "Story: Hold the account signed in"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.plugins.signin.BrowserSignIn;
import ai.eliza.plugins.signin.ElizaSignInPlugin;
import ai.eliza.plugins.signin.GoogleSignIn;
import ai.eliza.plugins.signin.SignInCustody;
import ai.eliza.plugins.signin.SignInRegistration;
import android.content.Context;
import android.content.Intent;
import androidx.appcompat.app.AppCompatActivity;
import com.getcapacitor.CapConfig;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginConfig;
import com.getcapacitor.PluginMethod;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Shared headless host running the genuine {@link ElizaSignInPlugin} state machine inside AlphaCore
 * so standalone thin apps (such as {@code ai.alphacompute.settings}) and the Ask Alpha overlay
 * execute full Email/Phone OTP, Google OAuth, 2FA, mail lease upgrade, and sign-out flows directly
 * over {@code DeviceCustody} without duplicating sign-in policy.
 */
public final class AlphaCoreSignInHost {
    private static final long STANDARD_TIMEOUT_MS = 25_000L;
    private static final long BROWSER_OAUTH_TIMEOUT_MS = 180_000L;
    private static final long ACTIVITY_LAUNCH_TIMEOUT_MS = 5_000L;
    private static final Set<String> BROWSER_METHODS = Set.of("startGoogle", "upgradeMailLease", "reauthenticate");
    private static final Set<String> ACTIVITY_HOSTED_METHODS = Set.of("startGoogle", "upgradeMailLease");
    private static final Object SINGLETON_LOCK = new Object();
    private static AlphaCoreSignInHost sharedInstance;

    /** Listener notified whenever {@code ElizaSignInPlugin} emits {@code signInSettled} or {@code signInReadinessChanged}. */
    @FunctionalInterface
    public interface EventListener {
        /** Receives a sign-in plugin event payload. */
        void onEvent(String eventName, JSONObject data);
    }

    private final Context appContext;
    private final Object pluginLock = new Object();
    private volatile HeadlessSignInPlugin plugin;
    private final Map<String, Method> methods;
    private final Set<EventListener> listeners = new CopyOnWriteArraySet<>();

    // spec/app/account/signIn.md, "Story: Sign in with Google"
    // A manually reopened Welcome on a completed phone owns its return. Only that
    // screen knows whether the owner has since left the sign-in step.
    static String browserReturnPackage(String caller, String method, JSONObject options) {
        if (caller == null || caller.isBlank() || AlphaIpcContract.CORE_PACKAGE.equals(caller)
            || !BROWSER_METHODS.contains(method)) return null;
        boolean selfReturning = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE.equals(caller)
            && "startGoogle".equals(method) && options != null
            && Boolean.TRUE.equals(options.opt(AlphaBillingReturnActivity.EXTRA_RESUME_RETURN));
        return selfReturning ? null : caller;
    }

    AlphaCoreSignInHost(Context context) {
        this.appContext = context.getApplicationContext();
        this.methods = indexPluginMethods(ElizaSignInPlugin.class);
    }

    /** Returns the process-wide shared sign-in host backed by AlphaCore's {@code ElizaSignIn} configuration. */
    public static AlphaCoreSignInHost shared(Context context) {
        synchronized (SINGLETON_LOCK) {
            if (sharedInstance == null) {
                sharedInstance = new AlphaCoreSignInHost(context);
            }
            return sharedInstance;
        }
    }

    private HeadlessSignInPlugin ensurePlugin() {
        HeadlessSignInPlugin current = this.plugin;
        if (current != null) return current;
        synchronized (pluginLock) {
            if (this.plugin == null) {
                PluginConfig config = CapConfig.loadDefault(this.appContext).getPluginConfiguration("ElizaSignIn");
                HeadlessSignInPlugin created = new HeadlessSignInPlugin(this.appContext, config, this::handlePluginEvent);
                created.load();
                this.plugin = created;
            }
            return this.plugin;
        }
    }

    /** Subscribes to live {@code signInSettled} and {@code signInReadinessChanged} events from this host. */
    public AutoCloseable subscribe(EventListener listener) {
        if (listener == null) return () -> {};
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** Notifies the hosted {@link ElizaSignInPlugin} that a foreground sign-in activity resumed. */
    void onHostActivityResume() {
        HeadlessSignInPlugin current = this.plugin;
        if (current != null) {
            current.resumeHeadless();
        }
    }

    /** Dispatches an {@code ElizaSignIn} method asynchronously and settles via {@code resolve} or {@code reject}. */
    public void dispatch(
        String callingPackage,
        String methodName,
        JSONObject options,
        Consumer<JSONObject> resolve,
        BiConsumer<String, String> reject
    ) {
        var caller = browserReturnPackage(callingPackage, methodName, options);
        dispatch(callingPackage, methodName, options, null, data -> {
            restoreCallerPackage(caller, data);
            resolve.accept(data);
        }, reject);
    }

    private void dispatch(String callingPackage, String methodName, JSONObject options, AlphaAgentService.SettingsSignOut hold,
                          Consumer<JSONObject> resolve, BiConsumer<String, String> reject) {
        if (!AlphaApplication.credentialsReady(appContext)) {
            reject.accept("unavailable", "Credential storage is unavailable. Unlock the phone and try again.");
            return;
        }
        if ("openSignIn".equals(methodName)) {
            openSignInSurface(callingPackage, resolve, reject);
            return;
        }
        if ("signOut".equals(methodName) && AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE.equals(callingPackage)) {
            String reviewed = options == null ? "" : options.optString("expectedCredentialId", "");
            if (hold == null || reviewed.isBlank() || !reviewed.equals(AlphaCorePluginDispatch.signInStatus(appContext).optString("credentialId", ""))) {
                reject.accept("wrong-account", "Review the current account before signing out");
                return;
            }
        }
        Method method = methods.get(methodName);
        if (method == null) {
            reject.accept("rejected", "Unsupported ElizaSignIn method: " + methodName);
            return;
        }
        boolean launchedTrampoline = false;
        if (ACTIVITY_HOSTED_METHODS.contains(methodName) && AlphaCoreSignInActivity.current() == null) {
            launchedTrampoline = AlphaCoreSignInActivity.ensureActivity(appContext, callingPackage, ACTIVITY_LAUNCH_TIMEOUT_MS) != null;
        }
        boolean closeTrampolineOnReject = launchedTrampoline;
        JSONObject rawArgs = options == null ? new JSONObject() : options;
        if (!rawArgs.has("environment") && needsEnvironment(methodName)) {
            try {
                rawArgs = new JSONObject(rawArgs.toString()).put("environment", "production");
            } catch (JSONException ignored) {
            }
        }
        JSObject data;
        try {
            data = JSObject.fromJSONObject(rawArgs);
        } catch (JSONException malformed) {
            data = new JSObject();
        }
        PluginCall call = new PluginCall(null, "ElizaSignIn", "core-signin-" + UUID.randomUUID(), methodName, data) {
            @Override public void resolve(JSObject result) {
                resolve.accept(result == null ? new JSONObject() : result);
            }

            @Override public void resolve() {
                resolve.accept(new JSONObject());
            }

            @Override public void reject(String message, String code, Exception cause, JSObject errorData) {
                if (closeTrampolineOnReject) {
                    AlphaCoreSignInActivity.finishActive();
                }
                String resolvedCode = normalizeWireFailureCode(code, "rejected");
                String resolvedMessage = message == null || message.isEmpty() ? resolvedCode : message;
                reject.accept(resolvedCode, resolvedMessage);
            }
        };
        try {
            method.invoke(ensurePlugin(), call);
        } catch (InvocationTargetException failure) {
            if (closeTrampolineOnReject) AlphaCoreSignInActivity.finishActive();
            Throwable cause = failure.getTargetException();
            reject.accept("unavailable", cause == null ? "Sign-in call failed" : String.valueOf(cause.getMessage()));
        } catch (IllegalAccessException | RuntimeException failure) {
            if (closeTrampolineOnReject) AlphaCoreSignInActivity.finishActive();
            reject.accept("unavailable", failure.getMessage() == null ? "Sign-in call failed" : failure.getMessage());
        }
    }

    /** Executes an {@code ElizaSignIn} broker call synchronously and returns the flat JSON payload expected by {@code RemoteSignInPlugin}. */
    public String invokeSync(String callingPackage, String methodName, String argsJson) {
        JSONObject options;
        try {
            options = argsJson == null || argsJson.isBlank() ? new JSONObject() : new JSONObject(argsJson);
        } catch (JSONException malformed) {
            options = new JSONObject();
        }
        if (!"signOut".equals(methodName) || !AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE.equals(callingPackage)) {
            return invoke(callingPackage, methodName, options, null);
        }
        var hold = AlphaAgentService.beginSettingsSignOut(appContext, options.optString("expectedCredentialId", ""));
        if (hold == null) return errorJson("wrong-account", "Review the current account before signing out");
        try {
            if (!AlphaAgentService.awaitSettingsSignOut(appContext, hold)) {
                return errorJson("unavailable", "Could not verify the account and stop Alpha. Review the account and try again.");
            }
            return invoke(callingPackage, methodName, options, hold);
        } finally {
            AlphaAgentService.finishSettingsSignOut(appContext, hold);
        }
    }

    private String invoke(String callingPackage, String methodName, JSONObject options, AlphaAgentService.SettingsSignOut hold) {
        CompletableFuture<String> pending = new CompletableFuture<>();
        dispatch(
            callingPackage,
            methodName,
            options,
            hold,
            resolvePending(browserReturnPackage(callingPackage, methodName, options), pending),
            (code, message) -> pending.complete(errorJson(code, message))
        );
        long timeoutMs = BROWSER_METHODS.contains(methodName) ? BROWSER_OAUTH_TIMEOUT_MS : STANDARD_TIMEOUT_MS;
        try {
            return pending.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception timedOut) {
            pending.cancel(false);
            return errorJson("unavailable", "Sign-in request timed out");
        }
    }

    static void credentialRetired() {
        AlphaCoreSignInHost host;
        synchronized (SINGLETON_LOCK) {
            host = sharedInstance;
        }
        if (host != null) host.handlePluginEvent(AlphaIpcContract.CREDENTIAL_RETIRED, new JSONObject());
    }

    private void handlePluginEvent(String eventName, JSONObject data) {
        for (EventListener listener : listeners) {
            try {
                listener.onEvent(eventName, data);
            } catch (RuntimeException ignored) {
            }
        }
        if ("signInSettled".equals(eventName)) {
            try {
                String verdict = data == null ? null : data.optString("verdict", null);
                AlphaAgentService.onCloudSignInSettled(appContext, verdict);
            } catch (RuntimeException ignored) {
            }
            AlphaCoreSignInActivity.finishActive();
        }
    }

    // Route the result of this request only. An overlapping rejection or a late reply
    // must not take the first request's screen or reopen an expired browser visit.
    Consumer<JSONObject> resolvePending(String caller, CompletableFuture<String> pending) {
        return result -> {
            if (pending.complete((result == null ? new JSONObject() : result).toString())) {
                restoreCallerPackage(caller, result);
            }
        };
    }

    private void restoreCallerPackage(String caller, JSONObject result) {
        if (caller == null || result == null || !result.has("verdict")) return;
        if (AlphaIpcContract.hasCoreSignature(appContext, caller)) {
            AlphaBillingReturnActivity.bringPackageToFront(appContext, caller);
        }
    }

    private void openSignInSurface(String callingPackage, Consumer<JSONObject> resolve, BiConsumer<String, String> reject) {
        try {
            Intent intent = new Intent(appContext, AlphaCoreSignInActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (callingPackage != null && !callingPackage.isBlank()) {
                intent.putExtra(AlphaCoreSignInActivity.EXTRA_CALLER_PACKAGE, callingPackage);
            }
            appContext.startActivity(intent);
            JSONObject out = new JSONObject();
            out.put("opened", true);
            resolve.accept(out);
        } catch (JSONException | RuntimeException unavailable) {
            reject.accept("unavailable", "Sign-in activity unavailable");
        }
    }

    private static boolean needsEnvironment(String methodName) {
        return switch (methodName) {
            case "status", "serviceInfo", "startEmail", "startPhone", "startGoogle",
                "reauthenticate", "upgradeMailLease", "cancelMailLeaseUpgrade", "signOut" -> true;
            default -> false;
        };
    }

    /** Normalizes sign-in failure codes to the lowercase wire values expected by {@code @elizaos/os-bridges}. */
    static String normalizeWireFailureCode(String code, String fallback) {
        if (code == null || code.isEmpty()) return fallback;
        return switch (code) {
            case "cancelled", "busy", "invalid-input", "wrong-code", "expired",
                "too-many-attempts", "unavailable", "google-unavailable", "wrong-account", "rejected" -> code;
            case "Unavailable", "SignInUnavailable", "MalformedSignInReply" -> "unavailable";
            case "Rejected", "UNIMPLEMENTED" -> "rejected";
            default -> fallback;
        };
    }

    private static String errorJson(String code, String message) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false)
                .put("error", normalizeWireFailureCode(code, "rejected"))
                .put("message", message == null || message.isEmpty() ? "Sign-in failed" : message);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return out.toString();
    }

    private static Map<String, Method> indexPluginMethods(Class<?> pluginClass) {
        Map<String, Method> found = new HashMap<>();
        for (Class<?> cursor = pluginClass; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            for (Method method : cursor.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(PluginMethod.class)) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 1 || params[0] != PluginCall.class) continue;
                if (!found.containsKey(method.getName())) {
                    method.setAccessible(true);
                    found.put(method.getName(), method);
                }
            }
        }
        return Collections.unmodifiableMap(found);
    }

    private static final class HeadlessSignInPlugin extends AlphaSignInPlugin {
        private final Context appContext;
        private final PluginConfig config;
        private final BiConsumer<String, JSONObject> events;

        HeadlessSignInPlugin(Context appContext, PluginConfig config, BiConsumer<String, JSONObject> events) {
            this.appContext = appContext;
            this.config = config;
            this.events = events;
        }

        @Override public Context getContext() {
            return appContext;
        }

        @Override public PluginConfig getConfig() {
            return config;
        }

        @Override public AppCompatActivity getActivity() {
            return AlphaCoreSignInActivity.current();
        }

        @Override protected GoogleSignIn.Browser browser(SignInRegistration registration, SignInCustody custody) {
            return new GoogleSignIn.Browser() {
                private volatile GoogleSignIn.Browser delegate;

                private GoogleSignIn.Browser ensureDelegate() {
                    GoogleSignIn.Browser current = delegate;
                    if (current != null) return current;
                    synchronized (this) {
                        if (delegate == null) {
                            delegate = BrowserSignIn.browser(HeadlessSignInPlugin.this, registration, custody);
                        }
                        return delegate;
                    }
                }

                @Override public void open(
                    int attempt,
                    SignInRegistration.Environment environment,
                    boolean reauthenticate,
                    GoogleSignIn.Returned returned
                ) {
                    ensureDelegate().open(attempt, environment, reauthenticate, returned);
                }

                @Override public void cancel(int attempt) {
                    GoogleSignIn.Browser current = delegate;
                    if (current != null) {
                        current.cancel(attempt);
                    }
                }
            };
        }

        @Override protected void notifyListeners(String eventName, JSObject data, boolean retainUntilConsumed) {
            events.accept(eventName, data == null ? new JSONObject() : data);
        }

        void resumeHeadless() {
            handleOnResume();
        }
    }
}

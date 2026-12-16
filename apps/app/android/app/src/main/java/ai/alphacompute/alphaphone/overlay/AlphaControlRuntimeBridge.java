package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaUiControlExecutor;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import android.content.Context;
import android.net.Uri;
import android.util.Log;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/** Connects {@link AlphaUiControlExecutor} to {@link AlphaAgentService} and relays {@code AssistContent.webUri} into {@link AlphaAccessibilityService}. */
public final class AlphaControlRuntimeBridge {
    private static final String TAG = "AlphaControlBridge";
    private static final Object LOCK = new Object();

    private static AlphaUiControlExecutor executor;
    private static volatile AlphaAgentService.Session session;
    private static AutoCloseable statusObserver;
    private static AutoCloseable readyObserver;

    private AlphaControlRuntimeBridge() {}

    /** Attaches the native external-app control executor to the running resident agent lifecycle. */
    public static void attach(Context context) {
        if (context == null) return;
        Context appContext = context.getApplicationContext();
        synchronized (LOCK) {
            if (statusObserver == null) {
                statusObserver = AlphaAgentService.observe(() -> reconcile(appContext));
                readyObserver = AlphaAgentService.onReady(() -> reconcile(appContext));
            }
        }
        reconcile(appContext);
    }

    public static void reconcile(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            if (statusObserver == null) return;
            var current = AlphaAgentService.servingSession(app);
            if (Objects.equals(current, session)) return;
            stopLocked();
            if (current == null || AgentService.channel().policy().servingEpoch() != current.epoch()) return;
            session = current;
            executor = new AlphaUiControlExecutor(app,
                (method, path, body) -> dispatchNativeRequest(app, current, method, path, body));
            AlphaUiControlExecutor.setBrowserDomBridge(AlphaBrowserTabs.createDomBridge(
                app, current, () -> current == session && current.equals(AlphaAgentService.servingSession(app))));
            Log.i(TAG, "Starting control executor for resident epoch " + current.epoch());
            executor.start();
        }
    }

    private static void stopLocked() {
        session = null;
        AlphaUiControlExecutor.setBrowserDomBridge(null);
        if (executor != null) executor.stop();
        executor = null;
    }

    /** Stops the native external-app control executor and detaches lifecycle observers. */
    public static void detach() {
        synchronized (LOCK) {
            closeQuietly(readyObserver);
            closeQuietly(statusObserver);
            statusObserver = null;
            readyObserver = null;
            stopLocked();
        }
    }

    /** Relays a verified HTTPS {@code AssistContent.webUri} captured by {@link AlphaVoiceInteractionSession} into {@link AlphaAccessibilityService}. */
    public static void forwardAssistWebUri(String packageName, Uri webUri) {
        if (packageName == null || packageName.isBlank()) return;
        AlphaAccessibilityService.updateAssistWebUri(packageName, webUri == null ? null : webUri.toString());
    }

    static void withdrawScreenContent() {
        AlphaUiControlExecutor active;
        synchronized (LOCK) {
            active = executor;
        }
        if (active != null) active.withdrawScreenContent();
    }

    static CompletableFuture<Integer> publishNamedObservation(AlphaAccessibilityService.PreparedObservation prepared, BooleanSupplier current) {
        AlphaUiControlExecutor active;
        synchronized (LOCK) {
            active = executor;
        }
        return active == null || prepared == null ? CompletableFuture.completedFuture(0)
            : active.pushPreparedObservation(prepared, current);
    }

    private static CompletableFuture<AlphaUiControlExecutor.TransportResponse> dispatchNativeRequest(
        Context context,
        AlphaAgentService.Session owner,
        String method,
        String path,
        byte[] body
    ) {
        var unavailable = new AlphaUiControlExecutor.TransportResponse(503, new byte[0]);
        if (owner != session || !owner.equals(AlphaAgentService.servingSession(context))) {
            return CompletableFuture.completedFuture(unavailable);
        }
        CompletableFuture<AgentChannel.Response> request;
        var policy = AgentService.channel().policy();
        synchronized (policy) {
            if (owner != session || owner.epoch() != policy.servingEpoch()) {
                return CompletableFuture.completedFuture(unavailable);
            }
            request = AgentService.request(method, path, body);
        }
        return request.handle((response, error) -> {
            if (error != null || response == null || owner != session
                || !owner.equals(AlphaAgentService.servingSession(context))) return unavailable;
            return new AlphaUiControlExecutor.TransportResponse(response.status(), response.body());
        });
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
    }
}

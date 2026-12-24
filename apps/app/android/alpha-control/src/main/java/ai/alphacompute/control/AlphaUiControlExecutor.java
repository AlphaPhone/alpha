// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"; spec/agent/index.md, "Only Android's native control executor can post UI observations, poll queued operations, submit receipts, or fire native interrupts"
package ai.alphacompute.control;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Native non-WebView execution loop bridging AlphaAccessibilityService, optional Tier-2
 * AlphaControlBridgeClient, and Android 16+ AppFunctionManager directly to the resident
 * agent's native control routes.
 */
public final class AlphaUiControlExecutor implements AlphaAccessibilityService.ControlListener {
    /** Native HTTP-over-socket transport wired by AlphaCore to AgentService.request(CallerKind.NATIVE, ...). */
    public interface NativeAgentTransport {
        CompletableFuture<TransportResponse> request(String method, String path, byte[] body);
    }

    /** Bridge notifying the always-floating Ask Alpha pill of active control steps and coordinate auto-dodge. */
    public interface OverlayBridge {
        void onControlStep(String packageName, String opType, boolean active);
        void onDodgeCoordinates(float x, float y, long durationMs);

        /** Whether Ask Alpha's sheet window is still on screen, where a gesture or a read would land on Alpha instead of the app. */
        boolean coversScreen();
        BooleanSupplier ambientScreenConsent();
    }

    /** Bridge connecting AlphaUiControlExecutor to Alpha's native Browser isolated-world DOM channel. */
    public interface BrowserDomBridge {
        /** Result of one bounded native Browser DOM command. */
        record ControlReply(boolean ok, JSONObject data, String handoff, String errorCode, String message) {}

        /** Whether Alpha's native Browser currently holds a live, non-sensitive HTTPS page visit. */
        boolean isAvailable();

        /** Run one allowlisted page command (snapshot/click/fill/select/scroll/follow/guide) in the isolated world. */
        ControlReply controlPage(JSONObject command);
    }

    /** Minimal HTTP response returned by the native resident agent transport. */
    public static final class TransportResponse {
        public final int status;
        public final byte[] body;

        public TransportResponse(int status, byte[] body) {
            this.status = status;
            this.body = body == null ? new byte[0] : body;
        }
    }

    enum ReadbackEvidence { NONE, TEXT_VERIFIED, NAMED_PRESS_ACCEPTED }

    /** Execution outcome returned for a single dispatched operation. */
    public static final class StepOutcome {
        public final String outcome;
        public final String refusalCode;
        public final JSONObject result;
        public final int postSnapshotId;
        private final ReadbackEvidence evidence;

        public StepOutcome(String outcome, String refusalCode, JSONObject result) {
            this(outcome, refusalCode, result, 0);
        }

        public StepOutcome(String outcome, String refusalCode, JSONObject result, int postSnapshotId) {
            this(outcome, refusalCode, result, postSnapshotId, ReadbackEvidence.NONE);
        }

        StepOutcome(String outcome, String refusalCode, JSONObject result, int postSnapshotId, ReadbackEvidence evidence) {
            this.outcome = outcome;
            this.refusalCode = refusalCode;
            this.result = result;
            this.postSnapshotId = postSnapshotId;
            this.evidence = evidence;
        }
    }

    private record AcknowledgedObservation(
        AlphaAccessibilityService service, int snapshotId, int localRevision, String packageName, String activityName,
        int primaryWindowId
    ) {
        private boolean hasActionTarget(AlphaAccessibilityService currentService) {
            return localRevision > 0 && hasReadTarget(currentService);
        }

        private boolean hasReadTarget(AlphaAccessibilityService currentService) {
            return currentService == service && primaryWindowId >= 0
                && (service == null || service.matchesActivity(packageName, activityName));
        }

        private boolean matches(AlphaAccessibilityService.CapturedObservation fresh) {
            return matchesCaptureWindow(fresh, packageName, primaryWindowId)
                && AlphaControlPolicy.matchesObservedActivity(activityName, fresh.activityName);
        }
    }

    private record OwnerObservation(AcknowledgedObservation observation, long expiresAt, BooleanSupplier current) {}

    interface OperationDispatcher {
        StepOutcome dispatch(JSONObject op, int boundSnapId, String expectedPackage);
    }

    enum ObservationBody { SCREEN, TARGET, PRIVATE_READBACK }

    record ObservationAccess(BooleanSupplier current, AcknowledgedObservation bound) {}

    interface ObservationPusher {
        int push(boolean includeNonInteractive, int maxNodes, Readback readback, ObservationAccess access);
    }

    /** The operation an observation reads back: the agent completes that operation with this observation as its post-action screen. */
    record Readback(int opId, JSONObject result, JSONObject preCapturedBrowserDom) {
        Readback(int opId, JSONObject result) {
            this(opId, result, null);
        }
    }

    private static final String ROUTE_OBSERVE = "/api/alpha-control/observe";
    private static final String ROUTE_NEXT = "/api/alpha-control/next";
    private static final String ROUTE_RECEIPT = "/api/alpha-control/receipt";
    private static final String ROUTE_INTERRUPT = "/api/alpha-control/interrupt";
    private static final int MAX_TRACKED_OPS = 64;
    private static final long OWNER_OBSERVATION_LIMIT_MS = 5_000;
    private static final long DEFAULT_POST_ACTUATION_SETTLE_MS = 180L;
    private static final long UNCOVER_WAIT_MS = 1_500L;
    private static final int MAX_BROWSER_FILL_CHARS = 4_096;
    private static final int MAX_BROWSER_DOM_ELEMENTS = 120;
    private static final int MAX_BROWSER_DOM_TEXT_CHARS = 4_000;
    private static final Set<String> BROWSER_SCROLL_DIRECTIONS = Set.of("up", "down", "left", "right");
    private static final Set<String> BROWSER_GUIDE_KINDS = Set.of("show", "hide", "pause", "action-status");
    private static volatile OverlayBridge overlayBridge;
    private static volatile BrowserDomBridge browserDomBridge;

    /** Register or clear the native floating-overlay bridge for live control status and coordinate auto-dodge. */
    public static void setOverlayBridge(OverlayBridge bridge) {
        overlayBridge = bridge;
    }

    /** Register or clear the native Browser isolated-world DOM bridge. */
    public static void setBrowserDomBridge(BrowserDomBridge bridge) {
        browserDomBridge = bridge;
    }

    private final Context appContext;
    private final NativeAgentTransport transport;
    private final AlphaControlBridgeClient bridgeClient;
    private final AppFunctionsBridge appFunctionsBridge;
    private final VirtualDisplaySessionManager sessionManager;
    private final ReversibleProfileController profileController;
    private final OperationDispatcher dispatcher;
    private final ObservationPusher observationPusher;
    private final BooleanSupplier accessibilityLiveSupplier;
    private final BrowserDomBridge instanceBrowserDomBridge;
    private final long postActuationSettleMs;
    private final Object workerLock = new Object();
    private final Object opStateLock = new Object();
    private final Object takeoverSyncLock = new Object();
    private final Set<CompletableFuture<Integer>> preparedPublications = new HashSet<>();
    private final Set<Integer> inFlightOpIds = new HashSet<>();
    private final Map<Integer, StepOutcome> completedOutcomes = new LinkedHashMap<Integer, StepOutcome>(32, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, StepOutcome> eldest) {
            return size() > MAX_TRACKED_OPS;
        }
    };
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean reportingTakeover = new AtomicBoolean(false);
    private final AtomicInteger interruptionVersion = new AtomicInteger(0);
    private volatile CompletableFuture<Void> foregroundRetired = CompletableFuture.completedFuture(null);
    private volatile AcknowledgedObservation acknowledgedObservation;
    private volatile OwnerObservation ownerObservation;
    private final AtomicInteger highestSeenOpId = new AtomicInteger(0);
    private boolean takeoverAcknowledgedByCoordinator;
    private int takeoverPausedOpId;
    private int takeoverPausedSnapId;
    private int displayLeaseId;
    private ScheduledExecutorService worker;
    private ExecutorService interruptWorker;
    private volatile String lastObservedPackage = "";
    private volatile ScheduledFuture<?> pollTask;

    /** Construct a native executor backed by the supplied resident-agent transport. */
    public AlphaUiControlExecutor(Context context, NativeAgentTransport transport) {
        this(context, transport, null);
    }

    AlphaUiControlExecutor(Context context, NativeAgentTransport transport, OperationDispatcher customDispatcher) {
        this(context, transport, customDispatcher, null, () -> AlphaAccessibilityService.live() != null, DEFAULT_POST_ACTUATION_SETTLE_MS);
    }

    AlphaUiControlExecutor(
        Context context,
        NativeAgentTransport transport,
        OperationDispatcher customDispatcher,
        ObservationPusher customObservationPusher,
        BooleanSupplier accessibilityLiveSupplier,
        long postActuationSettleMs
    ) {
        this(
            context,
            transport,
            customDispatcher,
            customObservationPusher,
            accessibilityLiveSupplier,
            postActuationSettleMs,
            null,
            null,
            null
        );
    }

    AlphaUiControlExecutor(
        Context context,
        NativeAgentTransport transport,
        OperationDispatcher customDispatcher,
        ObservationPusher customObservationPusher,
        BooleanSupplier accessibilityLiveSupplier,
        long postActuationSettleMs,
        AppFunctionsBridge customAppFunctionsBridge,
        VirtualDisplaySessionManager customSessionManager,
        ReversibleProfileController customProfileController
    ) {
        this(
            context,
            transport,
            customDispatcher,
            customObservationPusher,
            accessibilityLiveSupplier,
            postActuationSettleMs,
            customAppFunctionsBridge,
            customSessionManager,
            customProfileController,
            null
        );
    }

    AlphaUiControlExecutor(
        Context context,
        NativeAgentTransport transport,
        OperationDispatcher customDispatcher,
        ObservationPusher customObservationPusher,
        BooleanSupplier accessibilityLiveSupplier,
        long postActuationSettleMs,
        AppFunctionsBridge customAppFunctionsBridge,
        VirtualDisplaySessionManager customSessionManager,
        ReversibleProfileController customProfileController,
        BrowserDomBridge customBrowserDomBridge
    ) {
        this.appContext = context == null ? null : context.getApplicationContext();
        this.transport = transport;
        this.bridgeClient = this.appContext == null ? null : new AlphaControlBridgeClient(this.appContext);
        this.appFunctionsBridge = customAppFunctionsBridge != null
            ? customAppFunctionsBridge
            : new AppFunctionsBridge(this.appContext);
        this.sessionManager = customSessionManager != null
            ? customSessionManager
            : new VirtualDisplaySessionManager(VirtualDisplaySessionManager.fromClient(this.bridgeClient), this::handleSessionSnapshot);
        this.profileController = customProfileController != null
            ? customProfileController
            : createProfileController(this.appContext);
        this.dispatcher = customDispatcher != null ? customDispatcher : this::executeOperation;
        this.observationPusher = customObservationPusher != null ? customObservationPusher : this::pushObservation;
        this.accessibilityLiveSupplier = accessibilityLiveSupplier != null
            ? accessibilityLiveSupplier
            : () -> AlphaAccessibilityService.live() != null;
        this.instanceBrowserDomBridge = customBrowserDomBridge;
        this.postActuationSettleMs = Math.max(0L, postActuationSettleMs);
    }

    private static ReversibleProfileController createProfileController(Context context) {
        if (context == null) return new ReversibleProfileController(new ReversibleProfileController.InMemorySettingStore(null));
        var device = new ReversibleProfileController.AndroidSettingStore(context);
        return new ReversibleProfileController(device, device);
    }

    private BrowserDomBridge activeBrowserDomBridge() {
        return instanceBrowserDomBridge != null ? instanceBrowserDomBridge : browserDomBridge;
    }

    /** Start listening to AlphaAccessibilityService and poll only while a control service is connected. */
    public void start() {
        if (!running.compareAndSet(false, true)) return;
        AlphaAccessibilityService.setControlListener(this);
        if (accessibilityLiveSupplier.getAsBoolean()) {
            ScheduledExecutorService activeWorker = activateConnectedWorkers();
            if (activeWorker != null) {
                submitOn(activeWorker, ambientObservation());
            }
        }
        if (bridgeClient != null && appContext != null
            && AlphaControlBridgeClient.isVerifiedPlatformBridgeInstalled(appContext.getPackageManager())) {
            ScheduledExecutorService activeWorker = ensureActiveWorker();
            if (activeWorker != null) {
                submitOn(activeWorker, () -> {
                    if (bridgeClient.connect(500L)) {
                        activateConnectedWorkers();
                        if (accessibilityLiveSupplier.getAsBoolean()) {
                            ambientObservation().run();
                        }
                    }
                });
            }
        }
    }

    /** Stop polling, release any managed VirtualDisplay, disconnect any bound Tier-2 bridge, and shut down workers cleanly. */
    public void stop() {
        if (!running.compareAndSet(true, false)) return;
        AlphaAccessibilityService.setControlListener(null);
        interruptionVersion.incrementAndGet();
        acknowledgedObservation = null;
        ownerObservation = null;
        clearTakeoverSyncState();
        sessionManager.stopSession("executor_stop");
        if (bridgeClient != null) {
            bridgeClient.disconnect();
        }
        ScheduledExecutorService toShutdown;
        ExecutorService interruptToShutdown;
        List<CompletableFuture<Integer>> refusedPublications;
        synchronized (workerLock) {
            foregroundRetired = CompletableFuture.completedFuture(null);
            stopPollingLocked(true);
            toShutdown = worker;
            worker = null;
            interruptToShutdown = interruptWorker;
            interruptWorker = null;
            refusedPublications = List.copyOf(preparedPublications);
            preparedPublications.clear();
        }
        refusedPublications.forEach(publication -> publication.complete(0));
        if (toShutdown != null) {
            toShutdown.shutdownNow();
        }
        if (interruptToShutdown != null) {
            interruptToShutdown.shutdownNow();
        }
        synchronized (opStateLock) {
            inFlightOpIds.clear();
            completedOutcomes.clear();
        }
    }

    /** Permanently tear down the executor and its daemon worker thread. */
    public void shutdown() {
        stop();
    }

    /** Compute the current Tier-1 / Tier-2 control tier based on connected native services. */
    public AlphaControlPolicy.ControlTier currentTier() {
        if (AlphaAccessibilityService.live() == null) return AlphaControlPolicy.ControlTier.TierNone;
        if (bridgeClient != null && bridgeClient.isConnected()) {
            return AlphaControlPolicy.ControlTier.TierPrivileged;
        }
        return AlphaControlPolicy.ControlTier.TierAccessibility;
    }

    /** Compute the negotiated capability list for the current runtime tier and Android API level. */
    public List<String> currentCapabilities() {
        AlphaControlPolicy.ControlTier tier = currentTier();
        if (tier == AlphaControlPolicy.ControlTier.TierNone) return List.of();
        List<String> caps = new ArrayList<>();
        caps.add("ui.observe.v1");
        caps.add("ui.act.v1");
        caps.add("app.launch.v1");
        if (tier == AlphaControlPolicy.ControlTier.TierPrivileged && bridgeClient != null) {
            if (bridgeClient.supportsCaptureDisplay()) caps.add("ui.screenshot.v1");
            if (bridgeClient.supportsInjectEvents()) caps.add("ui.inject.v1");
            if (bridgeClient.supportsVirtualDisplay()) caps.add("ui.virtual_display.v1");
            if (bridgeClient.supportsPerDisplayInput()) caps.add("ui.per_display_input.v1");
        } else {
            caps.add("ui.screenshot.throttled.v1");
        }
        if (hasAppFunctionsManager()) {
            caps.add("app.functions.v1");
            caps.add("app.functions.v2");
        }
        if (activeBrowserDomBridge() != null) {
            caps.add("browser.dom.v1");
        }
        caps.add("os.profile.reversible.v1");
        return caps;
    }

    @Override
    public void onServiceStateChanged(boolean connected) {
        if (!connected) {
            retireForeground(lastObservedPackage, true);
            return;
        }
        var retired = foregroundRetired;
        Runnable observe = ambientObservation();
        retired.thenRun(() -> {
            if (retired != foregroundRetired || !accessibilityLiveSupplier.getAsBoolean()) return;
            ScheduledExecutorService activeWorker = activateConnectedWorkers();
            if (activeWorker != null) submitOn(activeWorker, observe);
        });
    }

    // spec/app/control/index.md, "Each phone observation advances the snapshot id, reconciles post-interrupt state once clear, preempts in-flight work if the screen turns protected, blocked, or leaves the bound app, and revokes any lease on screen lock"
    private void retireForeground(String packageName, boolean disconnected) {
        var retiring = new CompletableFuture<Void>();
        synchronized (workerLock) {
            if (!disconnected && (!running.get() || !foregroundRetired.isDone())) return;
            if (running.get()) foregroundRetired = retiring;
        }
        synchronized (opStateLock) {
            interruptionVersion.incrementAndGet();
            acknowledgedObservation = null;
            ownerObservation = null;
        }
        if (disconnected) {
            clearTakeoverSyncState();
            sessionManager.stopSession("service_disabled");
            synchronized (workerLock) {
                if (!isControlConnected()) stopPollingLocked(false);
            }
        }
        Runnable refresh = disconnected ? null : ambientObservation();
        submitInterrupt(() -> {
            try {
                postInterrupt(disconnected ? "service_disabled" : "blocked_package", packageName);
            } finally {
                retiring.complete(null);
                if (refresh != null && retiring == foregroundRetired) submitWorker(refresh);
            }
        });
    }

    @Override
    public void onForegroundChanged(String packageName, String activityName) {
        if (!foregroundRetired.isDone()) return;
        boolean blocked = !packageName.isEmpty() && AlphaControlPolicy.isBlockedObservation(packageName, activityName);
        if (blocked && !"com.android.systemui".equals(packageName)) {
            retireForeground(packageName, false);
            return;
        }
        Runnable observe = ambientObservation();
        submitWorker(() -> {
            if (!blocked && keepsOwnerObservation()) return;
            ownerObservation = null;
            observe.run();
        });
    }

    // spec/app/control/index.md, "The agent dispatches one operation at a time only under an active reconciled lease on a clear unblocked screen with no takeover pause, binding the exact live snapshot for every UI operation"
    private Runnable ambientObservation() {
        OverlayBridge source = overlayBridge;
        BooleanSupplier consent = source == null ? () -> false : source.ambientScreenConsent();
        var retired = foregroundRetired;
        return () -> {
            if (retired != foregroundRetired || !retired.isDone() || !running.get()) return;
            observationPusher.push(false, 80, null, new ObservationAccess(() -> source == overlayBridge && consent.getAsBoolean(), null));
        };
    }

    public void withdrawScreenContent() {
        submitWorker(() -> {
            ownerObservation = null;
            observationPusher.push(false, 80, null, new ObservationAccess(() -> false, null));
        });
    }

    private boolean keepsOwnerObservation() {
        OwnerObservation owner = ownerObservation;
        return owner != null && owner.observation() == acknowledgedObservation
            && SystemClock.elapsedRealtime() < owner.expiresAt() && owner.current().getAsBoolean();
    }

    @Override
    public void onScreenOff() {
        synchronized (opStateLock) {
            interruptionVersion.incrementAndGet();
            acknowledgedObservation = null;
            ownerObservation = null;
        }
        clearTakeoverSyncState();
        sessionManager.stopSession("screen_locked");
        submitInterrupt(() -> postInterrupt("screen_locked", null));
    }

    @Override
    public void onPhysicalPreemption(String packageName) {
        interruptionVersion.incrementAndGet();
        clearTakeoverSyncState();
        sessionManager.stopSession("user_touch");
        submitInterrupt(() -> postInterrupt("user_touch", packageName));
    }

    // spec/app/control/index.md, "Each phone observation advances the snapshot id, reconciles post-interrupt state once clear, preempts in-flight work if the screen turns protected, blocked, or leaves the bound app, and revokes any lease on screen lock"
    BooleanSupplier captureGuard() {
        var retired = foregroundRetired;
        int version = interruptionVersion.get();
        return () -> retired.isDone() && retired == foregroundRetired && version == interruptionVersion.get();
    }

    /** Push a fresh observation to the resident agent and return the assigned monotonic snapshotId. */
    private int pushObservation(boolean includeNonInteractive, int maxNodes, Readback readback, ObservationAccess access) {
        var current = captureGuard();
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null || !current.getAsBoolean()) return 0;
        if (!access.current().getAsBoolean()) {
            if (access.bound() != null) return 0;
            return postObservation(service, service.captureControlTarget(), null, ObservationBody.TARGET, null, current, null);
        }
        AlphaAccessibilityService.CapturedObservation obs = service.captureObservation(includeNonInteractive, maxNodes);
        if (access.bound() == null) return postObservation(service, obs, null, ObservationBody.SCREEN, null,
            () -> access.current().getAsBoolean() && current.getAsBoolean(), readback);
        return postLeasedTree(service, obs, access, () -> service.canCaptureTarget(obs.packageName, obs.primaryWindowId, false));
    }

    int postLeasedTree(AlphaAccessibilityService service, AlphaAccessibilityService.CapturedObservation obs,
        ObservationAccess access, BooleanSupplier focused) {
        var bound = access.bound();
        if (bound == null || !bound.hasReadTarget(service) || !access.current().getAsBoolean()) return 0;
        if (obs.protection != AlphaControlPolicy.ScreenProtection.ScreenClear) {
            postObservation(service, obs, null, ObservationBody.TARGET, null, access.current(), null);
            return 0;
        }
        if (!bound.matches(obs)) return 0;
        return postObservation(service, obs, null, ObservationBody.SCREEN, null,
            () -> access.current().getAsBoolean() && focused.getAsBoolean(), null);
    }

    /** Publishes the captured owner window and adopts its actual native handles only after the resident acknowledges it. */
    public CompletableFuture<Integer> pushPreparedObservation(AlphaAccessibilityService.PreparedObservation prepared, BooleanSupplier current) {
        if (prepared == null || current == null) return CompletableFuture.completedFuture(0);
        CompletableFuture<Integer> publication = new CompletableFuture<>();
        ScheduledExecutorService target;
        synchronized (workerLock) {
            if (!running.get()) return CompletableFuture.completedFuture(0);
            target = ensureWorkerLocked();
            preparedPublications.add(publication);
        }
        int interruption = interruptionVersion.get();
        BooleanSupplier active = () -> running.get() && foregroundRetired.isDone() && interruptionVersion.get() == interruption
            && current.getAsBoolean() && prepared.isFocusedCurrent();
        BooleanSupplier eligible = () -> !publication.isDone() && active.getAsBoolean();
        publication.whenComplete((ignored, failed) -> {
            synchronized (workerLock) { preparedPublications.remove(publication); }
        });
        try {
            target.execute(() -> {
                int acknowledged = 0;
                try {
                    AlphaAccessibilityService service = AlphaAccessibilityService.live();
                    if (service != null && eligible.getAsBoolean() && service.preparedOwnerCurrent(prepared)) {
                        acknowledged = postObservation(service, prepared.observation(), null, ObservationBody.SCREEN, prepared, eligible, null);
                        AcknowledgedObservation accepted = acknowledgedObservation;
                        if (acknowledged > 0 && accepted != null && accepted.snapshotId() == acknowledged) {
                            ownerObservation = new OwnerObservation(accepted, SystemClock.elapsedRealtime() + OWNER_OBSERVATION_LIMIT_MS, active);
                        }
                    }
                } catch (RuntimeException unavailable) {
                    acknowledged = 0;
                }
                publication.complete(Math.max(0, acknowledged));
            });
        } catch (RejectedExecutionException unavailable) {
            publication.complete(0);
        }
        return publication;
    }

    int postObservation(AlphaAccessibilityService service, AlphaAccessibilityService.CapturedObservation obs,
        AlphaAccessibilityService.ScreenshotCapture shot, ObservationBody body,
        AlphaAccessibilityService.PreparedObservation prepared, BooleanSupplier current, Readback readback) {
        boolean discloseContent = body == ObservationBody.SCREEN
            && obs.protection == AlphaControlPolicy.ScreenProtection.ScreenClear
            && !AlphaControlPolicy.isBlockedObservation(obs.packageName, obs.activityName);
        if (shot != null && !discloseContent) return 0;
        int version = interruptionVersion.get();
        try {
            JSONObject payload = new JSONObject();
            payload.put("tier", currentTier().name());
            payload.put("capabilities", new JSONArray(currentCapabilities()));
            payload.put("packageName", obs.packageName);
            payload.put("activityName", obs.activityName);
            if (discloseContent && obs.webUri != null) payload.put("webUri", obs.webUri);
            payload.put("protection", obs.protection.name());
            payload.put("windowCount", obs.windowCount);
            JSONArray nodes = new JSONArray();
            List<AlphaAccessibilityService.SerializedNode> visibleNodes = discloseContent ? obs.nodes : List.of();
            for (AlphaAccessibilityService.SerializedNode node : visibleNodes) {
                JSONObject item = new JSONObject();
                item.put("nodeId", node.nodeId);
                item.put("role", node.role);
                if (node.resourceId != null) item.put("resourceId", node.resourceId);
                if (node.text != null) item.put("text", node.text);
                if (node.contentDescription != null) item.put("contentDescription", node.contentDescription);
                if (node.hintText != null) item.put("hintText", node.hintText);
                JSONObject bounds = new JSONObject();
                bounds.put("left", node.bounds.left);
                bounds.put("top", node.bounds.top);
                bounds.put("right", node.bounds.right);
                bounds.put("bottom", node.bounds.bottom);
                item.put("bounds", bounds);
                item.put("clickable", node.clickable);
                item.put("editable", node.editable);
                item.put("scrollable", node.scrollable);
                item.put("sensitive", node.sensitive);
                nodes.put(item);
            }
            payload.put("nodes", nodes);
            if (discloseContent && shot != null && shot.base64Jpeg != null) {
                payload.put("screenshotBase64", shot.base64Jpeg);
                payload.put("screenshotWidth", shot.width);
                payload.put("screenshotHeight", shot.height);
            }
            if (discloseContent && AlphaControlPolicy.isNativeBrowserPackage(obs.packageName)) {
                if (readback != null && readback.preCapturedBrowserDom() != null) {
                    applyBrowserDomObservation(payload, readback.preCapturedBrowserDom());
                } else {
                    enrichBrowserDomObservation(payload);
                }
            }
            if (readback != null) {
                payload.put("readbackOpId", readback.opId());
                if (readback.result() != null) payload.put("result", readback.result());
            }
            if (version != interruptionVersion.get() || !current.getAsBoolean() || service != AlphaAccessibilityService.live()
                || (appContext != null && !AlphaAccessibilityService.interactiveOwner(appContext))
                || (prepared != null && !service.preparedOwnerCurrent(prepared))) return 0;
            if (prepared == null && shot == null) lastObservedPackage = obs.packageName;
            TransportResponse response = sendJson("POST", ROUTE_OBSERVE, payload);
            if (!current.getAsBoolean() || service != AlphaAccessibilityService.live()) return 0;
            if (response != null && response.status == 200) {
                JSONObject reply = new JSONObject(new String(response.body, StandardCharsets.UTF_8));
                int assigned = reply.optInt("snapshotId", 0);
                if (assigned > 0) {
                    var published = obs;
                    if (prepared != null) {
                        if (!current.getAsBoolean()) return 0;
                        published = service.adoptPreparedObservation(prepared);
                        if (published == null || !current.getAsBoolean()) return 0;
                        lastObservedPackage = published.packageName;
                    }
                    synchronized (opStateLock) {
                        if (interruptionVersion.get() != version) return 0;
                        acknowledgedObservation = new AcknowledgedObservation(
                            service, assigned, body == ObservationBody.PRIVATE_READBACK ? 0 : published.localRevision,
                            published.packageName, published.activityName, published.primaryWindowId
                        );
                    }
                }
                return assigned;
            }
        } catch (JSONException ignored) {
            return 0;
        }
        return 0;
    }

    /** Poll `/api/alpha-control/next` once, execute each opId at most once, and post or retry its receipt. */
    public void pollOnce() {
        profileController.restoreExpired(System.currentTimeMillis());
        TransportResponse response = sendJson("GET", ROUTE_NEXT, null);
        if (response == null || response.status != 200 || response.body.length == 0) return;
        try {
            JSONObject envelope = new JSONObject(new String(response.body, StandardCharsets.UTF_8));
            JSONObject pending = envelope.optJSONObject("op");
            // spec/app/control/index.md, "An expired lease is revoked, releases any virtual display, and halts any in-flight operation"; spec/app/control/index.md, "The kill-switch immediately revokes any active lease, clears any in-flight operation, releases any virtual display, and signals the native bridge and overlay"
            if (envelope.has("activeLease") && !leaseKeepsDisplay(envelope.optJSONObject("activeLease"))) {
                sessionManager.stopSession("lease_ended");
            }
            if (pending == null) return;
            int opId = pending.optInt("opId", 0);
            int boundSnapId = pending.optInt("boundSnapId", 0);
            String expectedPackage = pending.optString("expectedPackage", "");
            JSONObject op = pending.optJSONObject("op");
            if (opId <= 0 || op == null) return;

            StepOutcome cachedOutcome;
            synchronized (opStateLock) {
                cachedOutcome = completedOutcomes.get(opId);
                if (cachedOutcome == null && !inFlightOpIds.add(opId)) {
                    return;
                }
            }
            if (cachedOutcome != null) {
                postReceipt(opId, cachedOutcome);
                return;
            }

            String opType = op.optString("type", "");
            StepOutcome outcome = null;
            boolean readBack = false;
            try {
                reconcileTakeoverPauseForCoordinatorOp(opId, boundSnapId);
                highestSeenOpId.accumulateAndGet(opId, Math::max);
                AlphaAccessibilityService.setActuationInProgress(usesOwnerDisplay(op));
                try {
                    outcome = dispatcher.dispatch(op, boundSnapId, expectedPackage);
                } catch (RuntimeException failed) {
                    outcome = new StepOutcome("refused", refusalCodeForException(failed), null);
                } finally {
                    AlphaAccessibilityService.setActuationInProgress(false);
                    if (ownsVirtualDisplay()) displayLeaseId = pending.optInt("leaseId", 0);
                }
                if (outcome != null && "done".equals(outcome.outcome)) {
                    ReadbackEvidence required = requiredEvidence(op);
                    if (required != ReadbackEvidence.NONE
                        && (outcome.evidence != required || outcome.postSnapshotId <= boundSnapId)) {
                        outcome = unconfirmed(required);
                    }
                }
                if (outcome != null
                    && "done".equals(outcome.outcome)
                    && outcome.postSnapshotId <= 0
                    && shouldRefreshPostActuation(opType)
                    && accessibilityLiveSupplier.getAsBoolean()) {
                    boolean isBrowserSnapshot = "browser_snapshot".equals(opType);
                    if (!isBrowserSnapshot) {
                        settleActuation();
                    }
                    Readback readback = isBrowserSnapshot && outcome.result != null
                        ? new Readback(opId, outcome.result, outcome.result)
                        : new Readback(opId, outcome.result);
                    int postSnap = observationPusher.push(false, 120, readback, new ObservationAccess(() -> true, null));
                    if (postSnap > 0) {
                        outcome = new StepOutcome(outcome.outcome, outcome.refusalCode, outcome.result, postSnap);
                        readBack = true;
                    }
                }
            } finally {
                synchronized (opStateLock) {
                    inFlightOpIds.remove(opId);
                    if (outcome != null) {
                        completedOutcomes.put(opId, outcome);
                    }
                }
            }
            if (!readBack) postReceipt(opId, outcome);
        } catch (JSONException ignored) {
            return;
        }
    }

    private boolean leaseKeepsDisplay(JSONObject activeLease) {
        return !ownsVirtualDisplay() || (activeLease != null
            && (activeLease.optInt("leaseId", 0) == displayLeaseId
                || activeLease.optInt("displayId", 0) == sessionManager.currentSnapshot().displayId));
    }

    // spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
    private boolean usesOwnerDisplay(JSONObject op) {
        return !"virtual_display_create".equals(op.optString("type"))
            && op.optInt("displayId", sessionManager.currentSnapshot().displayId) == Display.DEFAULT_DISPLAY;
    }

    private boolean ownsVirtualDisplay() {
        return sessionManager.currentSnapshot().mode == VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY;
    }

    /** Execute a validated typed control operation against Android APIs with strict safety checks. */
    public StepOutcome executeOperation(JSONObject op, int boundSnapId, String expectedPackage) {
        int operationInterruptionVersion = interruptionVersion.get();
        String type = op.optString("type", "");
        if (appContext != null && !allowsScreenState(type, AlphaAccessibilityService.interactiveOwner(appContext))) {
            return new StepOutcome("refused", "SCREEN_PROTECTED", null);
        }
        boolean isProfileOp = "profile_preview".equals(type) || "profile_apply".equals(type) || "profile_restore".equals(type);
        if (!isProfileOp && !"virtual_display_release".equals(type) && AlphaControlPolicy.isBlockedTarget(expectedPackage, null)) {
            return new StepOutcome("refused", "BLOCKED_PACKAGE", null);
        }
        VirtualDisplaySessionManager.SessionSnapshot activeSession = sessionManager.currentSnapshot();
        if (isBlockedByTakeoverPause(type, activeSession.state)) {
            return new StepOutcome("refused", "TAKEOVER_PAUSED", null);
        }
        AcknowledgedObservation observation = acknowledgedObservation;
        int requestedDisplay = op.optInt("displayId", activeSession.displayId);
        boolean bound = AlphaControlPolicy.requiresSnapshot(type);
        if (bound) {
            if (observation == null || boundSnapId != observation.snapshotId()
                || !expectedPackage.equals(observation.packageName()) || !expectedPackage.equals(lastObservedPackage)) {
                return new StepOutcome("refused", "STALE_SNAPSHOT", null);
            }
            if (requestedDisplay < Display.DEFAULT_DISPLAY || requestedDisplay != activeSession.displayId
                || (requestedDisplay != Display.DEFAULT_DISPLAY && ("ui_scroll".equals(type) || "ui_global_action".equals(type)))) {
                return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
            }
            AlphaAccessibilityService liveService = AlphaAccessibilityService.live();
            if (liveService != null) {
                if (requestedDisplay == Display.DEFAULT_DISPLAY) liveService.refreshSecureWindow();
                AlphaAccessibilityService.ForegroundTarget liveTarget = liveService.liveForegroundTarget();
                boolean foregroundProtected = requestedDisplay == Display.DEFAULT_DISPLAY
                    && liveService.isForegroundProtectedOrBlockedForCapture();
                String liveRefusal = checkLiveForegroundForOp(
                    type,
                    requestedDisplay,
                    expectedPackage,
                    liveTarget.packageName,
                    liveTarget.activityName,
                    foregroundProtected
                );
                if (liveRefusal != null) {
                    return new StepOutcome("refused", liveRefusal, null);
                }
            }
        }
        OverlayBridge bridge = overlayBridge;
        if (bridge != null) {
            bridge.onControlStep(expectedPackage, type, true);
        }
        try {
            if (staysCovered(type, op, bridge, requestedDisplay)) {
                return new StepOutcome("refused", "SCREEN_COVERED", null);
            }
            boolean launch = "app_launch_package".equals(type) || "app_open_url".equals(type)
                || "virtual_display_launch".equals(type) || "virtual_display_create".equals(type);
            BooleanSupplier active = () -> !Thread.currentThread().isInterrupted()
                && operationInterruptionVersion == interruptionVersion.get() && activeSession == sessionManager.currentSnapshot();
            if ((launch || bound) && (!active.getAsBoolean() || (bound && observation != acknowledgedObservation))) {
                return new StepOutcome("refused", "STALE_SNAPSHOT", null);
            }
            BooleanSupplier current = bound ? () -> uiOperationCurrent(observation, activeSession, active) : () -> launchCurrent(active);
            switch (type) {
                case "app_launch_package":
                case "virtual_display_launch":
                    if (requestedDisplay != activeSession.displayId || requestedDisplay < Display.DEFAULT_DISPLAY
                        || (requestedDisplay > Display.DEFAULT_DISPLAY && !activeSession.packageName.equals(expectedPackage))
                        || ("virtual_display_launch".equals(type) && requestedDisplay == Display.DEFAULT_DISPLAY
                            && !activeSession.fellBackToForeground)) {
                        return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
                    }
                    return executeLaunchPackage(op.optString("packageName", ""), expectedPackage, requestedDisplay,
                        op.optString("activityName", ""), current);
                case "app_open_url":
                    if (requestedDisplay != Display.DEFAULT_DISPLAY || activeSession.displayId != Display.DEFAULT_DISPLAY) {
                        return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
                    }
                    return executeOpenUrl(op.optString("url", ""), op.optString("packageName", ""), expectedPackage, current);
                case "ui_read_tree":
                    if (requestedDisplay != Display.DEFAULT_DISPLAY) {
                        return new StepOutcome("refused", "SCREEN_CHANGED", null);
                    }
                    return executeReadTree(observation, operationInterruptionVersion,
                        op.optBoolean("includeNonInteractive", false), op.optInt("maxNodes", 120));
                case "ui_capture_screen":
                    return executeCaptureScreen(
                        observation, operationInterruptionVersion,
                        op.optInt("maxWidth", 720),
                        op.optInt("quality", 70),
                        requestedDisplay
                    );
                case "ui_click":
                    return executeClick(op, observation, operationInterruptionVersion, requestedDisplay, current);
                case "ui_set_text":
                    if (activeSession.displayId != Display.DEFAULT_DISPLAY
                        || op.optInt("displayId", Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY) {
                        return new StepOutcome("refused", "TEXT_FILL_REQUIRES_FOREGROUND", null);
                    }
                    return executeSetText(op, observation, operationInterruptionVersion);
                case "ui_scroll":
                    return executeScroll(op, observation, current);
                case "ui_key_event":
                    return executeKeyEvent(op.optString("keyCode", ""), requestedDisplay, current);
                case "ui_gesture":
                    return executeGesture(op, requestedDisplay, current);
                case "ui_global_action":
                    return executeGlobalAction(op.optString("action", ""), current);
                case "app_functions_discover":
                    return executeAppFunctionsDiscover(op.optString("packageName", ""), expectedPackage);
                case "app_function_execute":
                    return executeAppFunction(op, expectedPackage, current);
                case "virtual_display_create":
                    return executeVirtualDisplayCreate(op, expectedPackage, current);
                case "virtual_display_release":
                    return executeVirtualDisplayRelease(op);
                case "profile_preview":
                    return executeProfilePreview(op);
                case "profile_apply":
                    return executeProfileApply(op);
                case "profile_restore":
                    return executeProfileRestore(op);
                case "browser_snapshot":
                case "browser_click":
                case "browser_fill":
                case "browser_select":
                case "browser_scroll":
                case "browser_follow":
                case "browser_guide": {
                    BooleanSupplier browserCurrent = () -> active.getAsBoolean()
                        && observation == acknowledgedObservation
                        && observation != null
                        && observation.packageName().equals(lastObservedPackage)
                        && (AlphaAccessibilityService.live() == null || uiOperationCurrent(observation, activeSession, active));
                    return executeBrowserDomOperation(type, op, observation, expectedPackage, requestedDisplay, browserCurrent);
                }
                default:
                    return new StepOutcome("refused", "UNKNOWN_OPERATION", null);
            }
        } finally {
            if (bridge != null) {
                bridge.onControlStep(expectedPackage, type, false);
            }
        }
    }

    /** Whether Ask Alpha's sheet still covers the screen a step reads or lands on, after the overlay was asked to step aside; a step on an observed node is never covered. */
    private boolean staysCovered(String type, JSONObject op, OverlayBridge bridge, int display) {
        boolean onNode = "ui_set_text".equals(type) || "ui_click".equals(type) && op.has("nodeId");
        if (bridge == null || onNode || display != Display.DEFAULT_DISPLAY || !AlphaControlPolicy.requiresSnapshot(type)) return false;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(UNCOVER_WAIT_MS);
        while (bridge.coversScreen()) {
            if (System.nanoTime() >= deadline) return true;
            try {
                Thread.sleep(50L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return true;
            }
        }
        return false;
    }

    /** Notify the resident agent immediately of a native interrupt condition. */
    public void postInterrupt(String reason, String packageName) {
        try {
            JSONObject body = new JSONObject();
            body.put("reason", reason);
            if (packageName != null && !packageName.isEmpty()) body.put("packageName", packageName);
            sendJson("POST", ROUTE_INTERRUPT, body);
        } catch (JSONException ignored) {
            return;
        }
    }

    /** Map a phone-side VirtualDisplay takeover reason to the coordinator wire enum, or null if non-takeover. */
    static String wireTakeoverReason(VirtualDisplaySessionManager.TakeoverReason reason) {
        if (reason == null) return null;
        switch (reason) {
            case SIGN_IN:
                return "TakeoverAuth";
            case PAYMENT:
                return "TakeoverPayment";
            case PERMISSION:
                return "TakeoverPermission";
            case AMBIGUOUS_TARGET:
                return "TakeoverAmbiguous";
            default:
                return null;
        }
    }

    /** Notify the resident agent immediately of a phone-detected human takeover pause. */
    public void postTakeover(VirtualDisplaySessionManager.TakeoverReason reason, String packageName) {
        String wire = wireTakeoverReason(reason);
        if (wire == null) {
            String fallbackReason = reason == null ? "interrupted" : reason.name().toLowerCase(java.util.Locale.ROOT);
            TransportResponse response = sendInterruptResponse(fallbackReason, null, packageName);
            recordTakeoverInterruptAck(response, false);
            return;
        }
        TransportResponse response = sendInterruptResponse("takeover_paused", wire, packageName);
        recordTakeoverInterruptAck(response, true);
    }

    private TransportResponse sendInterruptResponse(String reason, String wireTakeoverReason, String packageName) {
        try {
            JSONObject body = new JSONObject();
            body.put("reason", reason);
            if (wireTakeoverReason != null && !wireTakeoverReason.isEmpty()) {
                body.put("takeoverReason", wireTakeoverReason);
            }
            if (packageName != null && !packageName.isEmpty()) {
                body.put("packageName", packageName);
            }
            return sendJson("POST", ROUTE_INTERRUPT, body);
        } catch (JSONException ignored) {
            return null;
        }
    }

    private void markTakeoverPausePending() {
        synchronized (takeoverSyncLock) {
            takeoverAcknowledgedByCoordinator = false;
            takeoverPausedOpId = highestSeenOpId.get();
            AcknowledgedObservation observation = acknowledgedObservation;
            takeoverPausedSnapId = observation == null ? 0 : observation.snapshotId();
        }
    }

    private void clearTakeoverSyncState() {
        synchronized (takeoverSyncLock) {
            takeoverAcknowledgedByCoordinator = false;
        }
    }

    private void recordTakeoverInterruptAck(TransportResponse response, boolean requireActiveTakeoverField) {
        if (response == null || response.status != 200) {
            return;
        }
        int reportedSnapId = 0;
        if (response.body.length > 0) {
            try {
                JSONObject json = new JSONObject(new String(response.body, StandardCharsets.UTF_8));
                if (requireActiveTakeoverField && json.has("takeover") && "TakeoverNone".equals(json.optString("takeover", ""))) {
                    return;
                }
                JSONObject fg = json.optJSONObject("foreground");
                if (fg != null) {
                    reportedSnapId = fg.optInt("snapId", 0);
                }
            } catch (JSONException ignored) {
                return;
            }
        }
        synchronized (takeoverSyncLock) {
            if (sessionManager.currentSnapshot().state == VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER) {
                takeoverAcknowledgedByCoordinator = true;
                if (reportedSnapId > takeoverPausedSnapId) {
                    takeoverPausedSnapId = reportedSnapId;
                }
            }
        }
    }

    /** Pause the active VirtualDisplay session for human takeover and report the pause to the resident agent. */
    public VirtualDisplaySessionManager.SessionSnapshot pauseSessionForTakeover(
        VirtualDisplaySessionManager.TakeoverReason reason,
        String detail,
        String activityName
    ) {
        VirtualDisplaySessionManager.SessionSnapshot snapshot;
        reportingTakeover.set(true);
        try {
            snapshot = sessionManager.pauseForTakeover(reason, detail, activityName);
        } finally {
            reportingTakeover.set(false);
        }
        if (snapshot.state == VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER) {
            markTakeoverPausePending();
            postTakeover(snapshot.takeoverReason, snapshot.packageName);
        }
        return snapshot;
    }

    /** Pause the active VirtualDisplay session for human takeover without an explicit activity class name. */
    public VirtualDisplaySessionManager.SessionSnapshot pauseSessionForTakeover(
        VirtualDisplaySessionManager.TakeoverReason reason,
        String detail
    ) {
        return pauseSessionForTakeover(reason, detail, "");
    }

    /** Resume the paused session onto foreground execution after owner takeover completes. */
    public VirtualDisplaySessionManager.SessionSnapshot resumeSessionAfterTakeover() {
        clearTakeoverSyncState();
        return sessionManager.resumeAfterTakeover();
    }

    private void reconcileTakeoverPauseForCoordinatorOp(int opId, int boundSnapId) {
        boolean shouldResume;
        synchronized (takeoverSyncLock) {
            shouldResume = shouldResumeTakeoverOnNextOp(
                sessionManager.currentSnapshot().state,
                takeoverAcknowledgedByCoordinator,
                opId,
                takeoverPausedOpId,
                boundSnapId,
                takeoverPausedSnapId
            );
            if (shouldResume) {
                takeoverAcknowledgedByCoordinator = false;
            }
        }
        if (shouldResume) {
            sessionManager.resumeAfterTakeover();
        }
    }

    static boolean shouldResumeTakeoverOnNextOp(
        VirtualDisplaySessionManager.SessionState sessionState,
        boolean coordinatorAcknowledged,
        int opId,
        int pausedAtOpId,
        int boundSnapId,
        int pausedAtSnapId
    ) {
        if (sessionState != VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER) {
            return false;
        }
        if (!coordinatorAcknowledged) {
            return false;
        }
        if (opId <= 0 || opId <= pausedAtOpId) {
            return false;
        }
        return boundSnapId <= 0 || boundSnapId > pausedAtSnapId;
    }

    private void handleSessionSnapshot(VirtualDisplaySessionManager.SessionSnapshot snapshot) {
        if (!reportingTakeover.get()
            && snapshot != null
            && snapshot.state == VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER) {
            markTakeoverPausePending();
            submitInterrupt(() -> postTakeover(snapshot.takeoverReason, snapshot.packageName));
        }
    }

    static String resolveLeasedPackage(String explicitPackage, String expectedPackage) {
        String explicitPkg = explicitPackage == null ? "" : explicitPackage.trim();
        String leasedPkg = expectedPackage == null ? "" : expectedPackage.trim();
        if (!explicitPkg.isEmpty() && !leasedPkg.isEmpty() && !explicitPkg.equals(leasedPkg)) {
            return null;
        }
        return !explicitPkg.isEmpty() ? explicitPkg : leasedPkg;
    }

    private boolean launchCurrent(BooleanSupplier active) {
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        try {
            if (appContext != null && (service == null || service.isForegroundProtectedOrBlockedForCapture())) return false;
            return accessibilityLiveSupplier.getAsBoolean() && service == AlphaAccessibilityService.live() && active.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private StepOutcome executeLaunchPackage(
        String packageName, String expectedPackage, int displayId, String activityName, BooleanSupplier current
    ) {
        String targetPkg = resolveLeasedPackage(packageName, expectedPackage);
        if (targetPkg == null) {
            return new StepOutcome("refused", "PACKAGE_MISMATCH", null);
        }
        if (!AlphaControlPolicy.isValidPackageName(targetPkg) || AlphaControlPolicy.isBlockedTarget(targetPkg, activityName)) {
            return new StepOutcome("refused", "BLOCKED_PACKAGE", null);
        }
        if (displayId > Display.DEFAULT_DISPLAY) {
            if (!isOwnedActiveVirtualDisplay(displayId)) {
                return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
            }
            if (bridgeClient == null || !bridgeClient.supportsVirtualDisplay()) {
                return new StepOutcome("refused", "VIRTUAL_DISPLAY_UNAVAILABLE", null);
            }
            if (!current.getAsBoolean()) return new StepOutcome("refused", "SCREEN_CHANGED", null);
            boolean launched = bridgeClient.launchPackageOnDisplay(displayId, targetPkg, activityName);
            return launched
                ? new StepOutcome("done", null, null)
                : new StepOutcome("refused", "VIRTUAL_DISPLAY_LAUNCH_FAILED", null);
        }
        if (appContext == null) return new StepOutcome("refused", "CONTEXT_UNAVAILABLE", null);
        Intent intent = appContext.getPackageManager().getLaunchIntentForPackage(targetPkg);
        if (intent == null) return new StepOutcome("refused", "APP_NOT_FOUND", null);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!current.getAsBoolean()) return new StepOutcome("refused", "SCREEN_CHANGED", null);
        try {
            appContext.startActivity(intent);
            return new StepOutcome("done", null, null);
        } catch (ActivityNotFoundException missing) {
            return new StepOutcome("refused", "APP_NOT_FOUND", null);
        } catch (SecurityException denied) {
            return new StepOutcome("refused", "SECURITY_EXCEPTION", null);
        }
    }

    private StepOutcome executeOpenUrl(String url, String packageName, String expectedPackage, BooleanSupplier current) {
        if (!AlphaControlPolicy.isValidHttpsUrl(url)) return new StepOutcome("refused", "INVALID_URL", null);
        String targetPkg = resolveLeasedPackage(packageName, expectedPackage);
        if (targetPkg == null) {
            return new StepOutcome("refused", "PACKAGE_MISMATCH", null);
        }
        if (targetPkg.isEmpty() || !AlphaControlPolicy.isValidPackageName(targetPkg) || AlphaControlPolicy.isBlockedTarget(targetPkg, null)) {
            return new StepOutcome("refused", "BLOCKED_PACKAGE", null);
        }
        if (appContext == null) return new StepOutcome("refused", "CONTEXT_UNAVAILABLE", null);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.setPackage(targetPkg);
        if (!current.getAsBoolean()) return new StepOutcome("refused", "SCREEN_CHANGED", null);
        try {
            appContext.startActivity(intent);
            return new StepOutcome("done", null, null);
        } catch (ActivityNotFoundException missing) {
            return new StepOutcome("refused", "APP_NOT_FOUND", null);
        } catch (SecurityException denied) {
            return new StepOutcome("refused", "SECURITY_EXCEPTION", null);
        }
    }

    private StepOutcome executeReadTree(AcknowledgedObservation observation, int version, boolean includeNonInteractive, int maxNodes) {
        var access = new ObservationAccess(() -> observation == acknowledgedObservation && version == interruptionVersion.get(), observation);
        int snapId = observationPusher.push(includeNonInteractive, maxNodes, null, access);
        if (snapId <= 0) return new StepOutcome("refused", "OBSERVE_FAILED", null);
        try {
            return new StepOutcome("done", null, new JSONObject().put("snapshotId", snapId), snapId);
        } catch (JSONException failed) {
            return new StepOutcome("done", null, null, snapId);
        }
    }

    private boolean captureStillAllowed(
        AlphaAccessibilityService service, AcknowledgedObservation observation, int version, boolean wholeDisplay
    ) {
        return service != null && service == AlphaAccessibilityService.live() && version == interruptionVersion.get()
            && observation != null && observation == acknowledgedObservation && observation.hasReadTarget(service)
            && service.canCaptureTarget(observation.packageName(), observation.primaryWindowId(), wholeDisplay);
    }

    static boolean matchesCaptureWindow(AlphaAccessibilityService.CapturedObservation fresh, String owner, int windowId) {
        return windowId >= 0 && fresh.primaryWindowId == windowId && fresh.packageName.equals(owner)
            && fresh.protection == AlphaControlPolicy.ScreenProtection.ScreenClear
            && !AlphaControlPolicy.isBlockedObservation(fresh.packageName, fresh.activityName);
    }

    private StepOutcome publishCapture(
        AlphaAccessibilityService service, AcknowledgedObservation observation, int version, boolean wholeDisplay,
        VirtualDisplaySessionManager.SessionSnapshot virtual, AlphaAccessibilityService.ScreenshotCapture shot
    ) {
        AlphaAccessibilityService.CapturedObservation fresh;
        BooleanSupplier current;
        if (virtual != null) {
            current = () -> {
                var active = sessionManager.currentSnapshot();
                return AlphaAccessibilityService.interactiveOwner(appContext)
                    && version == interruptionVersion.get() && observation == acknowledgedObservation
                    && active.sessionId == virtual.sessionId && active.displayId == virtual.displayId
                    && active.state == VirtualDisplaySessionManager.SessionState.RUNNING
                    && active.mode == VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY
                    && active.packageName.equals(observation.packageName());
            };
            fresh = new AlphaAccessibilityService.CapturedObservation(0, virtual.packageName, "", null,
                AlphaControlPolicy.ScreenProtection.ScreenClear, 1, -1, List.of());
        } else {
            current = () -> captureStillAllowed(service, observation, version, wholeDisplay);
            if (!current.getAsBoolean()) return new StepOutcome("refused", "SCREEN_CHANGED", null);
            fresh = service.captureObservation(false, 120);
            if (!observation.matches(fresh)) {
                return new StepOutcome("refused", "SCREEN_CHANGED", null);
            }
        }
        int snapId = postObservation(service, fresh, shot, ObservationBody.SCREEN, null, current, null);
        return snapId > 0 ? new StepOutcome("done", null, null, snapId)
            : new StepOutcome("refused", current.getAsBoolean() ? "OBSERVE_FAILED" : "SCREEN_CHANGED", null);
    }

    private StepOutcome executeCaptureScreen(
        AcknowledgedObservation observation, int version, int maxWidth, int quality, int displayId
    ) {
        int targetDisplay = Math.max(Display.DEFAULT_DISPLAY, displayId);
        boolean virtual = targetDisplay != Display.DEFAULT_DISPLAY;
        var session = virtual ? sessionManager.currentSnapshot() : null;
        if (virtual && (observation == null || session.displayId != targetDisplay || !isOwnedActiveVirtualDisplay(targetDisplay)
                || !observation.packageName().equals(session.packageName))) {
            return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
        }
        boolean wholeDisplay = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE;
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (!virtual && !captureStillAllowed(service, observation, version, wholeDisplay)) {
            return new StepOutcome("refused", "SCREEN_PROTECTED", null);
        }
        if ((virtual || wholeDisplay) && bridgeClient != null && bridgeClient.supportsCaptureDisplay()) {
            byte[] jpeg = bridgeClient.captureDisplayBytes(targetDisplay, maxWidth, quality);
            if (jpeg != null && jpeg.length > 0) {
                if (virtual ? !isOwnedActiveVirtualDisplay(targetDisplay) || version != interruptionVersion.get()
                        : !captureStillAllowed(service, observation, version, true)) {
                    return new StepOutcome("refused", "SCREEN_CHANGED", null);
                }
                int[] dims = decodeJpegDimensions(jpeg, maxWidth);
                String b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP);
                return publishCapture(service, observation, version, wholeDisplay, session,
                    new AlphaAccessibilityService.ScreenshotCapture(b64, dims[0], dims[1], null));
            }
        }
        if (virtual) return new StepOutcome("refused", "VIRTUAL_DISPLAY_CAPTURE_FAILED", null);
        AlphaAccessibilityService.ScreenshotCapture shot = service.captureTier1Screenshot(
            maxWidth, quality, observation.packageName(), observation.primaryWindowId());
        if (!captureStillAllowed(service, observation, version, wholeDisplay)) {
            return new StepOutcome("refused", "SCREEN_CHANGED", null);
        }
        if (shot.errorCode != null) return new StepOutcome("refused", shot.errorCode, null);
        return publishCapture(service, observation, version, wholeDisplay, null, shot);
    }

    private StepOutcome executeClick(
        JSONObject op, AcknowledgedObservation observation, int operationInterruptionVersion, int targetDisplay, BooleanSupplier current
    ) {
        if (targetDisplay > Display.DEFAULT_DISPLAY && !isOwnedActiveVirtualDisplay(targetDisplay)) {
            return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
        }
        boolean longClick = op.optBoolean("longClick", false);
        if (op.has("nodeId")) {
            if (!(op.opt("nodeId") instanceof String nodeId) || nodeId.isBlank() || op.has("x") || op.has("y")) {
                return new StepOutcome("refused", "INVALID_OPERATION", null);
            }
            if (targetDisplay != Display.DEFAULT_DISPLAY || sessionManager.currentSnapshot().displayId != Display.DEFAULT_DISPLAY) {
                return new StepOutcome("refused", "NAMED_PRESS_REQUIRES_FOREGROUND", null);
            }
            return executeNamedPress(nodeId, longClick, observation, operationInterruptionVersion);
        }
        float x = (float) op.optDouble("x", -1.0);
        float y = (float) op.optDouble("y", -1.0);
        if (!isValidCoordinate(x) || !isValidCoordinate(y)) return new StepOutcome("refused", "INVALID_COORDINATES", null);
        if (targetDisplay == Display.DEFAULT_DISPLAY) {
            dodgeOverlayIfNeeded(x, y, longClick ? 700L : 150L);
        }
        if (bridgeClient != null && bridgeClient.supportsInjectEvents() && !longClick) {
            if (!current.getAsBoolean()) return new StepOutcome("refused", "STALE_SNAPSHOT", null);
            boolean ok = AlphaAccessibilityService.performOwnTouch(() -> {
                long down = SystemClock.uptimeMillis();
                return bridgeClient.injectMotionEventOnDisplay(targetDisplay, MotionEvent.ACTION_DOWN, x, y, down, down)
                    && bridgeClient.injectMotionEventOnDisplay(targetDisplay, MotionEvent.ACTION_UP, x, y, down, down + 40L);
            });
            if (ok) return new StepOutcome("done", null, null);
            return new StepOutcome("refused", targetDisplay == Display.DEFAULT_DISPLAY
                ? "GESTURE_CLICK_FAILED" : "VIRTUAL_DISPLAY_INPUT_FAILED", null);
        }
        if (targetDisplay > Display.DEFAULT_DISPLAY) {
            return new StepOutcome("refused", "VIRTUAL_DISPLAY_INPUT_FAILED", null);
        }
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return new StepOutcome("refused", "SERVICE_DISCONNECTED", null);
        return service.dispatchPointGesture(x, y, longClick ? 650L : 80L, current)
            ? new StepOutcome("done", null, null)
            : new StepOutcome("refused", "GESTURE_CLICK_FAILED", null);
    }

    private StepOutcome executeNamedPress(
        String nodeId, boolean longClick, AcknowledgedObservation observation, int operationInterruptionVersion
    ) {
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return new StepOutcome("refused", "SERVICE_DISCONNECTED", null);
        if (!observation.hasActionTarget(service)) return new StepOutcome("refused", "STALE_SNAPSHOT", null);
        BooleanSupplier interrupted = interruptedSince(service, operationInterruptionVersion);
        AlphaAccessibilityService.NamedPressOutcome pressed = service.clickNode(
            nodeId, longClick, observation.packageName(), observation.localRevision(), interrupted
        );
        if (interrupted.getAsBoolean()) return new StepOutcome("preempted", "NAMED_PRESS_INTERRUPTED", null);
        if (pressed == AlphaAccessibilityService.NamedPressOutcome.REFUSED) {
            return new StepOutcome("refused", "NODE_CLICK_FAILED", null);
        }
        if (pressed == AlphaAccessibilityService.NamedPressOutcome.UNCONFIRMED) {
            return unconfirmed(ReadbackEvidence.NAMED_PRESS_ACCEPTED);
        }
        settleActuation();
        return finishObservedAction(observation, interrupted, ReadbackEvidence.NAMED_PRESS_ACCEPTED);
    }

    private StepOutcome executeSetText(JSONObject op, AcknowledgedObservation observation, int operationInterruptionVersion) {
        if (op.has("submit") && !Boolean.FALSE.equals(op.opt("submit"))) {
            return new StepOutcome("refused", "TEXT_SUBMIT_REQUIRES_SEPARATE_ACTION", null);
        }
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return new StepOutcome("refused", "SERVICE_DISCONNECTED", null);
        if (!observation.hasActionTarget(service)) return new StepOutcome("refused", "STALE_SNAPSHOT", null);
        if (!(op.opt("text") instanceof String text)) {
            return new StepOutcome("refused", "INVALID_OPERATION", null);
        }
        BooleanSupplier interrupted = interruptedSince(service, operationInterruptionVersion);
        AlphaAccessibilityService.TextFillOutcome fill = service.setNodeText(
            op.optString("nodeId", ""), text, observation.packageName(), observation.localRevision(), interrupted
        );
        if (interrupted.getAsBoolean()) return new StepOutcome("preempted", "TEXT_FILL_INTERRUPTED", null);
        if (fill == AlphaAccessibilityService.TextFillOutcome.REFUSED) {
            return new StepOutcome("refused", "SET_TEXT_FAILED", null);
        }
        if (fill == AlphaAccessibilityService.TextFillOutcome.UNCONFIRMED) {
            return unconfirmed(ReadbackEvidence.TEXT_VERIFIED);
        }
        return finishObservedAction(observation, interrupted, ReadbackEvidence.TEXT_VERIFIED);
    }

    private StepOutcome finishObservedAction(
        AcknowledgedObservation previous, BooleanSupplier interrupted, ReadbackEvidence evidence
    ) {
        boolean text = evidence == ReadbackEvidence.TEXT_VERIFIED;
        int postSnapId = 0;
        try {
            if (!interrupted.getAsBoolean()) {
                AlphaAccessibilityService service = previous.service();
                AlphaAccessibilityService.CapturedObservation refreshed = service.captureObservation(false, text ? 1 : 120);
                if (!interrupted.getAsBoolean() && refreshed.primaryWindowId >= 0 && refreshed.packageName.equals(previous.packageName())
                    && (!text || refreshed.primaryWindowId == previous.primaryWindowId())
                    && refreshed.protection == AlphaControlPolicy.ScreenProtection.ScreenClear) {
                    postSnapId = postObservation(service, refreshed, null,
                        text ? ObservationBody.PRIVATE_READBACK : ObservationBody.SCREEN, null, () -> true, null);
                }
            }
        } catch (RuntimeException failed) {
            postSnapId = 0;
        }
        if (interrupted.getAsBoolean()) {
            return new StepOutcome("preempted", text ? "TEXT_FILL_INTERRUPTED" : "NAMED_PRESS_INTERRUPTED", null);
        }
        return postSnapId > previous.snapshotId()
            ? new StepOutcome("done", null, null, postSnapId, evidence)
            : unconfirmed(evidence);
    }

    private BooleanSupplier interruptedSince(AlphaAccessibilityService service, int operationInterruptionVersion) {
        return () -> Thread.currentThread().isInterrupted()
            || interruptionVersion.get() != operationInterruptionVersion || AlphaAccessibilityService.live() != service
            || !AlphaAccessibilityService.interactiveOwner(service);
    }

    private void settleActuation() {
        if (postActuationSettleMs <= 0L) return;
        try {
            Thread.sleep(postActuationSettleMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static ReadbackEvidence requiredEvidence(JSONObject op) {
        return switch (op.optString("type", "")) {
            case "ui_set_text" -> ReadbackEvidence.TEXT_VERIFIED;
            case "ui_click" -> op.has("nodeId") ? ReadbackEvidence.NAMED_PRESS_ACCEPTED : ReadbackEvidence.NONE;
            default -> ReadbackEvidence.NONE;
        };
    }

    private static StepOutcome unconfirmed(ReadbackEvidence evidence) {
        return new StepOutcome("refused", evidence == ReadbackEvidence.TEXT_VERIFIED
            ? "TEXT_FILL_UNCONFIRMED" : "NAMED_PRESS_UNCONFIRMED", null);
    }

    private StepOutcome executeScroll(JSONObject op, AcknowledgedObservation observation, BooleanSupplier current) {
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return new StepOutcome("refused", "SERVICE_DISCONNECTED", null);
        String nodeId = op.has("nodeId") && !op.isNull("nodeId") ? op.optString("nodeId", null) : null;
        String direction = op.optString("direction", "down");
        if (service.scrollNode(nodeId, direction, observation.packageName(), observation.primaryWindowId(),
            observation.localRevision(), current)) return new StepOutcome("done", null, null);
        return new StepOutcome("refused", "SCROLL_FAILED", null);
    }

    private StepOutcome executeKeyEvent(String keyCodeName, int targetDisplay, BooleanSupplier current) {
        int keyCode = AlphaControlPolicy.resolveAllowlistedKeyCode(keyCodeName);
        if (keyCode < 0) return new StepOutcome("refused", "KEYCODE_NOT_ALLOWED", null);
        if (targetDisplay > Display.DEFAULT_DISPLAY && !isOwnedActiveVirtualDisplay(targetDisplay)) {
            return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
        }
        if (bridgeClient == null || !bridgeClient.supportsInjectEvents()) {
            return new StepOutcome("refused", "TIER_PRIVILEGED_REQUIRED", null);
        }
        if (!current.getAsBoolean()) return new StepOutcome("refused", "STALE_SNAPSHOT", null);
        boolean ok = bridgeClient.injectKeyEventOnDisplay(targetDisplay, keyCode, 0, KeyEvent.ACTION_DOWN)
            && bridgeClient.injectKeyEventOnDisplay(targetDisplay, keyCode, 0, KeyEvent.ACTION_UP);
        return ok ? new StepOutcome("done", null, null) : new StepOutcome("refused", "KEY_INJECT_FAILED", null);
    }

    static String validateGestureOp(JSONObject op, int targetDisplay) {
        if (targetDisplay > Display.DEFAULT_DISPLAY) {
            return "VIRTUAL_DISPLAY_GESTURE_UNSUPPORTED";
        }
        if (op == null) return "INVALID_GESTURE";
        String kind = op.optString("kind", "").trim();
        if (!"tap".equals(kind) && !"long_press".equals(kind) && !"swipe".equals(kind)) {
            return "INVALID_GESTURE";
        }
        float startX = (float) op.optDouble("startX", -1.0);
        float startY = (float) op.optDouble("startY", -1.0);
        if (!isValidCoordinate(startX) || !isValidCoordinate(startY)) {
            return "INVALID_COORDINATES";
        }
        if ("swipe".equals(kind)) {
            float endX = (float) op.optDouble("endX", -1.0);
            float endY = (float) op.optDouble("endY", -1.0);
            if (!isValidCoordinate(endX) || !isValidCoordinate(endY)) {
                return "INVALID_COORDINATES";
            }
        }
        return null;
    }

    private StepOutcome executeGesture(JSONObject op, int targetDisplay, BooleanSupplier current) {
        String refusal = validateGestureOp(op, targetDisplay);
        if (refusal != null) {
            return new StepOutcome("refused", refusal, null);
        }
        String kind = op.optString("kind", "").trim();
        float startX = (float) op.optDouble("startX", -1.0);
        float startY = (float) op.optDouble("startY", -1.0);
        long durationMs = op.optLong("durationMs", "long_press".equals(kind) ? 650L : 150L);
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return new StepOutcome("refused", "SERVICE_DISCONNECTED", null);
        if ("swipe".equals(kind)) {
            float endX = (float) op.optDouble("endX", -1.0);
            float endY = (float) op.optDouble("endY", -1.0);
            dodgeOverlayIfNeeded(startX, startY, Math.max(150L, durationMs));
            dodgeOverlayIfNeeded(endX, endY, Math.max(150L, durationMs));
            return service.dispatchSwipeGesture(startX, startY, endX, endY, durationMs, current)
                ? new StepOutcome("done", null, null)
                : new StepOutcome("refused", "GESTURE_FAILED", null);
        }
        dodgeOverlayIfNeeded(startX, startY, Math.max(150L, durationMs));
        return service.dispatchPointGesture(startX, startY, durationMs, current)
            ? new StepOutcome("done", null, null)
            : new StepOutcome("refused", "GESTURE_FAILED", null);
    }

    private static void dodgeOverlayIfNeeded(float x, float y, long durationMs) {
        OverlayBridge bridge = overlayBridge;
        if (bridge != null) {
            bridge.onDodgeCoordinates(x, y, Math.max(150L, durationMs));
        }
    }

    private StepOutcome executeGlobalAction(String action, BooleanSupplier current) {
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return new StepOutcome("refused", "SERVICE_DISCONNECTED", null);
        return service.runGlobalAction(action, current)
            ? new StepOutcome("done", null, null)
            : new StepOutcome("refused", "GLOBAL_ACTION_FAILED", null);
    }

    private StepOutcome executeAppFunctionsDiscover(String explicitPackage, String expectedPackage) {
        String targetPkg = resolveLeasedPackage(explicitPackage, expectedPackage);
        if (targetPkg == null) {
            return new StepOutcome("refused", "PACKAGE_MISMATCH", null);
        }
        AppFunctionsBridge.DiscoveryOutcome outcome = appFunctionsBridge.discover(targetPkg);
        if (!outcome.ok) {
            return new StepOutcome("refused", outcome.refusalCode, null);
        }
        try {
            return new StepOutcome("done", null, outcome.toJson());
        } catch (JSONException failed) {
            return new StepOutcome("refused", "APP_FUNCTIONS_FAILED", null);
        }
    }

    // spec/app/control/index.md, "The agent dispatches one operation at a time only under an active reconciled lease on a clear unblocked screen with no takeover pause, binding the exact live snapshot for every UI operation"
    private boolean uiOperationCurrent(
        AcknowledgedObservation observation, VirtualDisplaySessionManager.SessionSnapshot session, BooleanSupplier active
    ) {
        if (observation == null || observation != acknowledgedObservation || !active.getAsBoolean()) return false;
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null || service != observation.service()) return false;
        if (session.mode == VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY) {
            if (!AlphaAccessibilityService.interactiveOwner(service)
                || session.state != VirtualDisplaySessionManager.SessionState.RUNNING || session.displayId <= Display.DEFAULT_DISPLAY
                || !observation.packageName().equals(session.packageName) || bridgeClient == null || !bridgeClient.isConnected()) return false;
        } else {
            OverlayBridge bridge = overlayBridge;
            if ((bridge != null && bridge.coversScreen()) || !observation.hasActionTarget(service)
                || !service.canActOnWindow(observation.packageName(), observation.primaryWindowId(), observation.localRevision())) return false;
        }
        return observation == acknowledgedObservation && observation.packageName().equals(lastObservedPackage)
            && service == AlphaAccessibilityService.live() && active.getAsBoolean();
    }

    private StepOutcome executeAppFunction(JSONObject op, String expectedPackage, BooleanSupplier current) {
        String functionId = op.optString("functionId", "");
        String explicitPkg = op.optString("expectedPackage", "").trim();
        if (explicitPkg.isEmpty()) explicitPkg = op.optString("packageName", "").trim();
        String targetPkg = resolveLeasedPackage(explicitPkg, expectedPackage);
        if (targetPkg == null) {
            return new StepOutcome("refused", "PACKAGE_MISMATCH", null);
        }
        JSONObject parameters = op.optJSONObject("parameters");
        AppFunctionsBridge.ExecutionOutcome outcome = appFunctionsBridge.execute(targetPkg, functionId, parameters, current);
        if (!outcome.ok) {
            return new StepOutcome("refused", outcome.refusalCode, null);
        }
        return new StepOutcome("done", null, outcome.result);
    }

    private StepOutcome executeVirtualDisplayCreate(JSONObject op, String expectedPackage, BooleanSupplier current) {
        String targetPkg = resolveLeasedPackage(op.optString("packageName", ""), expectedPackage);
        if (targetPkg == null) {
            return new StepOutcome("refused", "PACKAGE_MISMATCH", null);
        }
        String activityName = op.optString("activityName", "");
        int width = op.optInt("width", VirtualDisplaySessionManager.DEFAULT_VD_WIDTH);
        int height = op.optInt("height", VirtualDisplaySessionManager.DEFAULT_VD_HEIGHT);
        int densityDpi = op.optInt("densityDpi", VirtualDisplaySessionManager.DEFAULT_VD_DENSITY_DPI);
        boolean allowFallback = op.optBoolean("allowForegroundFallback", true);
        VirtualDisplaySessionManager.StartResult started = sessionManager.startSession(
            targetPkg,
            activityName,
            VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY,
            width,
            height,
            densityDpi,
            allowFallback,
            current
        );
        if (!started.ok) {
            return new StepOutcome("refused", started.refusalCode, null);
        }
        try {
            JSONObject result = new JSONObject();
            result.put("sessionId", started.snapshot.sessionId);
            result.put("displayId", started.snapshot.displayId);
            result.put("mode", started.snapshot.mode.name());
            result.put("packageName", started.snapshot.packageName);
            result.put("fellBackToForeground", started.snapshot.fellBackToForeground);
            return new StepOutcome("done", null, result);
        } catch (JSONException failed) {
            return new StepOutcome("refused", "EXECUTION_FAILED", null);
        }
    }

    private StepOutcome executeVirtualDisplayRelease(JSONObject op) {
        VirtualDisplaySessionManager.SessionSnapshot before = sessionManager.currentSnapshot();
        int requestedDisplayId = op.has("displayId") && !op.isNull("displayId")
            ? op.optInt("displayId", before.displayId)
            : before.displayId;
        if (requestedDisplayId > Display.DEFAULT_DISPLAY && !isOwnedActiveVirtualDisplay(requestedDisplayId)) {
            return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
        }
        int releasedDisplayId = before.mode == VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY
            ? before.displayId
            : Display.DEFAULT_DISPLAY;
        VirtualDisplaySessionManager.SessionSnapshot stopped = sessionManager.stopSession("released");
        try {
            JSONObject result = new JSONObject();
            result.put("releasedDisplayId", releasedDisplayId);
            result.put("state", stopped.state.name());
            return new StepOutcome("done", null, result);
        } catch (JSONException failed) {
            return new StepOutcome("refused", "EXECUTION_FAILED", null);
        }
    }

    private StepOutcome executeProfilePreview(JSONObject op) {
        ReversibleProfileController.ProfileSpec spec = resolveProfileSpec(op);
        if (spec == null) return new StepOutcome("refused", "INVALID_PROFILE", null);
        if (profileController.activeReceipt() != null) return profileActive();
        try {
            return new StepOutcome("done", null, profileController.preview(spec).toJson());
        } catch (JSONException failed) {
            return new StepOutcome("refused", "PROFILE_FAILED", null);
        }
    }

    private StepOutcome profileActive() {
        ReversibleProfileController.ProfileReceipt active = profileController.activeReceipt();
        try {
            return new StepOutcome("refused", "PROFILE_ACTIVE", active == null ? null : active.toJson());
        } catch (JSONException failed) {
            return new StepOutcome("refused", "PROFILE_ACTIVE", null);
        }
    }

    private StepOutcome executeProfileApply(JSONObject op) {
        ReversibleProfileController.ProfileSpec spec = resolveProfileSpec(op);
        if (spec == null) return new StepOutcome("refused", "INVALID_PROFILE", null);
        long nowMs = System.currentTimeMillis();
        long ttlMs = op.optLong("durationMs", 0L);
        try {
            ReversibleProfileController.ProfileReceipt receipt = profileController.apply(spec, nowMs, ttlMs);
            if (receipt == null) return profileActive();
            JSONObject json = receipt.toJson();
            if (receipt.entries.isEmpty()) json.remove("receiptId");
            if (receipt.writeDenied()) {
                return new StepOutcome("refused", "PROFILE_WRITE_DENIED", json);
            }
            return new StepOutcome("done", null, json);
        } catch (JSONException failed) {
            return new StepOutcome("refused", "PROFILE_FAILED", null);
        }
    }

    private StepOutcome executeProfileRestore(JSONObject op) {
        String receiptId = op.optString("receiptId", "");
        ReversibleProfileController.RestoreResult restored = profileController.restore(receiptId);
        if (!restored.ok) {
            if (!restored.failedKeys.isEmpty()) {
                try {
                    return new StepOutcome("refused", "PROFILE_RESTORE_FAILED", restored.toJson());
                } catch (JSONException failed) {
                    return new StepOutcome("refused", "PROFILE_RESTORE_FAILED", null);
                }
            }
            return new StepOutcome("refused", "RECEIPT_NOT_FOUND", null);
        }
        try {
            return new StepOutcome("done", null, restored.toJson());
        } catch (JSONException failed) {
            return new StepOutcome("refused", "PROFILE_FAILED", null);
        }
    }

    private static void applyBrowserDomObservation(JSONObject payload, JSONObject normalized) throws JSONException {
        if (normalized == null) return;
        payload.put("browserDom", normalized);
        if (!payload.has("webUri")) {
            String domUrl = optNonNullString(normalized, "url", "");
            if (AlphaControlPolicy.isValidHttpsUrl(domUrl)) {
                payload.put("webUri", domUrl);
            }
        }
    }

    private void enrichBrowserDomObservation(JSONObject payload) {
        BrowserDomBridge domBridge = activeBrowserDomBridge();
        if (domBridge == null || !domBridge.isAvailable()) return;
        try {
            JSONObject snapshotCmd = new JSONObject()
                .put("subaction", "snapshot")
                .put("structuredRegions", true);
            BrowserDomBridge.ControlReply reply = domBridge.controlPage(snapshotCmd);
            if (reply == null) return;
            String handoff = resolveBrowserHandoff(reply);
            if (handoff != null) {
                payload.put("browserHandoff", handoff);
                return;
            }
            if (!reply.ok() || reply.data() == null) return;
            JSONObject normalized = normalizeBrowserDomSnapshot(reply.data());
            applyBrowserDomObservation(payload, normalized);
        } catch (RuntimeException | JSONException ignored) {
            // Fall back cleanly to the accessibility tree if the isolated DOM channel is not ready.
        }
    }

    private StepOutcome executeBrowserDomOperation(
        String type,
        JSONObject op,
        AcknowledgedObservation observation,
        String expectedPackage,
        int requestedDisplay,
        BooleanSupplier current
    ) {
        if (requestedDisplay != Display.DEFAULT_DISPLAY || sessionManager.currentSnapshot().displayId != Display.DEFAULT_DISPLAY) {
            return new StepOutcome("refused", "INVALID_DISPLAY_ID", null);
        }
        if (!AlphaControlPolicy.isNativeBrowserPackage(expectedPackage)
            || observation == null
            || !AlphaControlPolicy.isNativeBrowserPackage(observation.packageName())) {
            return new StepOutcome("refused", "UNSUPPORTED_BROWSER_PACKAGE", null);
        }
        if (!current.getAsBoolean()) {
            return new StepOutcome("refused", "STALE_SNAPSHOT", null);
        }
        JSONObject command = buildBrowserDomCommand(type, op);
        if (command == null) {
            return new StepOutcome("refused", "INVALID_OPERATION", null);
        }
        BrowserDomBridge domBridge = activeBrowserDomBridge();
        if (domBridge == null || !domBridge.isAvailable()) {
            return new StepOutcome("refused", "BROWSER_DOM_UNAVAILABLE", null);
        }
        BrowserDomBridge.ControlReply reply = domBridge.controlPage(command);
        if (reply == null) {
            return new StepOutcome("refused", "BROWSER_DOM_UNAVAILABLE", null);
        }
        String handoff = resolveBrowserHandoff(reply);
        if (handoff != null) {
            String takeoverReason = takeoverReasonForBrowserHandoff(handoff, reply.data());
            String refusalCode = handoffRefusalCode(handoff);
            JSONObject handoffResult = new JSONObject();
            try {
                handoffResult.put("handoff", handoff);
                handoffResult.put("takeoverReason", takeoverReason);
                if (reply.message() != null && !reply.message().isBlank()) {
                    handoffResult.put("message", clampBrowserString(reply.message(), 256));
                }
                if (reply.data() != null) {
                    String origin = optNonNullString(reply.data(), "origin", "").trim();
                    if (!origin.isEmpty() && AlphaControlPolicy.isValidHttpsUrl(origin)) {
                        handoffResult.put("origin", origin);
                    }
                    String category = optNonNullString(reply.data(), "category", "").trim();
                    if (!category.isEmpty()) {
                        handoffResult.put("category", clampBrowserString(category, 64));
                    }
                    String label = optNonNullString(reply.data(), "label", "").trim();
                    if (!label.isEmpty()) {
                        handoffResult.put("label", clampBrowserString(label, 120));
                    }
                }
            } catch (JSONException ignored) {
                // Keep partial handoff payload.
            }
            return new StepOutcome("refused", refusalCode, handoffResult);
        }
        if (!reply.ok()) {
            String code = sanitizeBrowserErrorCode(reply.errorCode());
            JSONObject errorResult = null;
            if (reply.message() != null && !reply.message().isBlank()) {
                try {
                    errorResult = new JSONObject().put("message", clampBrowserString(reply.message(), 256));
                } catch (JSONException ignored) {
                    errorResult = null;
                }
            }
            return new StepOutcome("refused", code, errorResult);
        }
        if ("browser_snapshot".equals(type)) {
            JSONObject normalized = normalizeBrowserDomSnapshot(reply.data());
            return normalized != null
                ? new StepOutcome("done", null, normalized)
                : new StepOutcome("refused", "BROWSER_DOM_UNAVAILABLE", null);
        }
        JSONObject result = reply.data() != null ? sanitizeBrowserActionResult(reply.data()) : null;
        return new StepOutcome("done", null, result);
    }

    /** Build a strictly allowlisted page-command JSON object for {@code IAlphaBrowserPageSource.controlPage}. */
    static JSONObject buildBrowserDomCommand(String type, JSONObject op) {
        if (type == null || op == null) return null;
        try {
            switch (type) {
                case "browser_snapshot": {
                    JSONObject cmd = new JSONObject();
                    cmd.put("subaction", "snapshot");
                    cmd.put("structuredRegions", op.optBoolean("structuredRegions", true));
                    return cmd;
                }
                case "browser_click":
                case "browser_follow": {
                    String documentId = validBrowserToken(op.opt("documentId"));
                    String domSnapshotId = validBrowserToken(op.has("domSnapshotId") ? op.opt("domSnapshotId") : op.opt("snapshotId"));
                    String nodeId = validBrowserToken(op.opt("nodeId"));
                    if (documentId == null || domSnapshotId == null || nodeId == null) return null;
                    return new JSONObject()
                        .put("subaction", "browser_click".equals(type) ? "click" : "follow")
                        .put("documentId", documentId)
                        .put("snapshotId", domSnapshotId)
                        .put("nodeId", nodeId);
                }
                case "browser_fill":
                case "browser_select": {
                    String documentId = validBrowserToken(op.opt("documentId"));
                    String domSnapshotId = validBrowserToken(op.has("domSnapshotId") ? op.opt("domSnapshotId") : op.opt("snapshotId"));
                    String nodeId = validBrowserToken(op.opt("nodeId"));
                    if (!(op.opt("text") instanceof String text) || text.length() > MAX_BROWSER_FILL_CHARS || text.indexOf('\0') >= 0) {
                        return null;
                    }
                    if (documentId == null || domSnapshotId == null || nodeId == null) return null;
                    return new JSONObject()
                        .put("subaction", "browser_fill".equals(type) ? "fill" : "select")
                        .put("documentId", documentId)
                        .put("snapshotId", domSnapshotId)
                        .put("nodeId", nodeId)
                        .put("text", text);
                }
                case "browser_scroll": {
                    String documentId = validBrowserToken(op.opt("documentId"));
                    String domSnapshotId = validBrowserToken(op.has("domSnapshotId") ? op.opt("domSnapshotId") : op.opt("snapshotId"));
                    String direction = op.optString("direction", "").trim();
                    if (documentId == null || domSnapshotId == null || !BROWSER_SCROLL_DIRECTIONS.contains(direction)) {
                        return null;
                    }
                    JSONObject cmd = new JSONObject()
                        .put("subaction", "scroll")
                        .put("documentId", documentId)
                        .put("snapshotId", domSnapshotId)
                        .put("direction", direction);
                    if (op.has("nodeId") && !op.isNull("nodeId")) {
                        String nodeId = validBrowserToken(op.opt("nodeId"));
                        if (nodeId == null) return null;
                        cmd.put("nodeId", nodeId);
                    }
                    return cmd;
                }
                case "browser_guide": {
                    String documentId = validBrowserToken(op.opt("documentId"));
                    String domSnapshotId = validBrowserToken(op.has("domSnapshotId") ? op.opt("domSnapshotId") : op.opt("snapshotId"));
                    JSONObject guidance = op.optJSONObject("guidance");
                    if (documentId == null || domSnapshotId == null || guidance == null) return null;
                    String kind = guidance.optString("kind", "").trim();
                    if (!BROWSER_GUIDE_KINDS.contains(kind)
                        || guidance.has("answers")
                        || guidance.has("answerKey")
                        || "offer".equals(guidance.optString("tone", ""))) {
                        return null;
                    }
                    return new JSONObject()
                        .put("subaction", "guide")
                        .put("documentId", documentId)
                        .put("snapshotId", domSnapshotId)
                        .put("guidance", new JSONObject(guidance.toString()));
                }
                default:
                    return null;
            }
        } catch (JSONException invalid) {
            return null;
        }
    }

    private static final Set<String> NON_EDITABLE_INPUT_TYPES = Set.of(
        "button", "submit", "reset", "image", "checkbox", "radio", "file", "hidden", "range", "color"
    );
    private static final Set<String> CLICKABLE_INPUT_TYPES = Set.of(
        "button", "submit", "reset", "image", "checkbox", "radio"
    );
    private static final Set<String> CLICKABLE_ROLES = Set.of(
        "button", "link", "menuitem", "tab", "checkbox", "radio", "switch", "option"
    );

    private static String optNonNullString(JSONObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback;
        Object raw = obj.opt(key);
        if (raw == null || raw == JSONObject.NULL) return fallback;
        return raw.toString();
    }

    private static String firstNonBlankField(JSONObject obj, String... keys) {
        for (String key : keys) {
            String value = optNonNullString(obj, key, "").trim();
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static boolean isSensitiveDomElement(JSONObject item) {
        if (item == null) return false;
        if (!item.isNull("sensitive")) {
            Object rawSensitive = item.opt("sensitive");
            if (Boolean.TRUE.equals(rawSensitive)) return true;
            if (rawSensitive instanceof String str) {
                String trimmed = str.trim().toLowerCase(java.util.Locale.ROOT);
                if (!trimmed.isEmpty() && !"false".equals(trimmed) && !"null".equals(trimmed)) {
                    return true;
                }
            }
        }
        String type = optNonNullString(item, "type", "").trim().toLowerCase(java.util.Locale.ROOT);
        String inputType = optNonNullString(item, "inputType", "").trim().toLowerCase(java.util.Locale.ROOT);
        return "password".equals(type) || "password".equals(inputType);
    }

    /** Normalize either nested ({documentId, result:{snapshotId,...}}) or flat snapshot JSON into bounded browserDom shape. */
    static JSONObject normalizeBrowserDomSnapshot(JSONObject raw) {
        if (raw == null) return null;
        JSONObject inner = raw.optJSONObject("result");
        JSONObject source = inner != null ? inner : raw;
        String documentId = validBrowserToken(!raw.isNull("documentId") ? raw.opt("documentId") : source.opt("documentId"));
        String snapshotId = validBrowserToken(!source.isNull("snapshotId") ? source.opt("snapshotId") : raw.opt("snapshotId"));
        String url = optNonNullString(source, "url", optNonNullString(raw, "url", "")).trim();
        if (documentId == null || snapshotId == null || !AlphaControlPolicy.isValidHttpsUrl(url)) {
            return null;
        }
        try {
            JSONObject out = new JSONObject();
            out.put("documentId", documentId);
            out.put("snapshotId", snapshotId);
            out.put("url", url);
            String title = optNonNullString(source, "title", optNonNullString(raw, "title", "")).trim();
            if (!title.isEmpty()) out.put("title", clampBrowserString(title, 200));
            String text = optNonNullString(source, "text", optNonNullString(source, "visibleText", "")).trim();
            if (!text.isEmpty()) out.put("text", clampBrowserString(text, MAX_BROWSER_DOM_TEXT_CHARS));
            JSONArray rawElements = source.optJSONArray("elements");
            if (rawElements == null) rawElements = source.optJSONArray("nodes");
            if (rawElements == null) rawElements = source.optJSONArray("controls");
            JSONArray elements = new JSONArray();
            if (rawElements != null) {
                int limit = Math.min(rawElements.length(), MAX_BROWSER_DOM_ELEMENTS);
                for (int i = 0; i < limit; i++) {
                    JSONObject item = rawElements.optJSONObject(i);
                    if (item == null) continue;
                    String nodeId = validBrowserToken(!item.isNull("nodeId") ? item.opt("nodeId") : item.opt("id"));
                    if (nodeId == null) continue;
                    boolean sensitive = isSensitiveDomElement(item);
                    JSONObject entry = new JSONObject();
                    entry.put("nodeId", nodeId);
                    String tag = optNonNullString(item, "tag", "").trim().toLowerCase(java.util.Locale.ROOT);
                    String type = optNonNullString(item, "type", optNonNullString(item, "inputType", ""))
                        .trim().toLowerCase(java.util.Locale.ROOT);
                    String rawRole = optNonNullString(item, "role", "").trim();
                    String resolvedRole = !rawRole.isEmpty() ? rawRole : (!tag.isEmpty() ? tag : "element");
                    String roleLower = resolvedRole.toLowerCase(java.util.Locale.ROOT);
                    entry.put("role", clampBrowserString(resolvedRole, 64));
                    String label = firstNonBlankField(item, "label", "text", "name", "fieldName", "placeholder", "title");
                    if (!label.isEmpty()) {
                        entry.put("label", sensitive ? "[REDACTED]" : clampBrowserString(label, 180));
                    }
                    String href = optNonNullString(item, "href", "").trim();
                    if (!sensitive && AlphaControlPolicy.isValidHttpsUrl(href)) {
                        entry.put("href", clampBrowserString(href, 512));
                    }
                    boolean scrollOnly = item.optBoolean("scrollOnly", false);
                    String pressable = optNonNullString(item, "pressable", "").trim();
                    String consequence = optNonNullString(item, "consequence", "").trim().toLowerCase(java.util.Locale.ROOT);
                    boolean selectable = item.optBoolean("selectable", false)
                        || "select".equals(tag)
                        || "combobox".equals(roleLower)
                        || "listbox".equals(roleLower)
                        || item.optJSONArray("options") != null;
                    boolean editable = item.optBoolean("editable", false)
                        || "textarea".equals(tag)
                        || "textbox".equals(roleLower)
                        || "searchbox".equals(roleLower)
                        || "spinbutton".equals(roleLower)
                        || ("input".equals(tag) && !NON_EDITABLE_INPUT_TYPES.contains(type));
                    boolean clickable = item.optBoolean("clickable", false)
                        || (!scrollOnly && (
                            "a".equals(tag)
                            || "button".equals(tag)
                            || "summary".equals(tag)
                            || CLICKABLE_ROLES.contains(roleLower)
                            || ("input".equals(tag) && CLICKABLE_INPUT_TYPES.contains(type))
                            || !pressable.isEmpty()
                        ));
                    boolean commitControl = item.optBoolean("commitControl", false)
                        || "commit".equals(consequence)
                        || item.optBoolean("submits", false);
                    if (clickable) entry.put("clickable", true);
                    if (editable) entry.put("editable", true);
                    if (selectable) entry.put("selectable", true);
                    if (commitControl) entry.put("commitControl", true);
                    if (sensitive) entry.put("sensitive", true);
                    elements.put(entry);
                }
            }
            out.put("elements", elements);
            return out;
        } catch (JSONException invalid) {
            return null;
        }
    }

    private static JSONObject sanitizeBrowserActionResult(JSONObject raw) {
        JSONObject out = new JSONObject();
        try {
            if (!raw.isNull("documentId")) {
                String docId = validBrowserToken(raw.opt("documentId"));
                if (docId != null) out.put("documentId", docId);
            }
            JSONObject inner = raw.optJSONObject("result");
            JSONObject source = inner != null ? inner : raw;
            if (!source.isNull("snapshotId")) {
                String snapId = validBrowserToken(source.opt("snapshotId"));
                if (snapId != null) out.put("snapshotId", snapId);
            }
            if (source.has("dispatched") && !source.isNull("dispatched")) out.put("dispatched", source.optBoolean("dispatched"));
            if (source.has("requiresReadback") && !source.isNull("requiresReadback")) out.put("requiresReadback", source.optBoolean("requiresReadback"));
            if (source.has("navigated") && !source.isNull("navigated")) out.put("navigated", source.optBoolean("navigated"));
            String url = optNonNullString(source, "url", "").trim();
            if (AlphaControlPolicy.isValidHttpsUrl(url)) out.put("url", url);
            String title = optNonNullString(source, "title", "").trim();
            if (!title.isEmpty()) out.put("title", clampBrowserString(title, 200));
        } catch (JSONException ignored) {
            return out;
        }
        return out;
    }

    static String resolveBrowserHandoff(BrowserDomBridge.ControlReply reply) {
        if (reply == null) return null;
        String candidate = canonicalHandoff(reply.handoff());
        if (candidate != null) return candidate;
        if (reply.data() != null) {
            candidate = canonicalHandoff(optNonNullString(reply.data(), "handoff", null));
            if (candidate != null) return candidate;
            JSONObject inner = reply.data().optJSONObject("result");
            if (inner != null) {
                candidate = canonicalHandoff(optNonNullString(inner, "handoff", null));
                if (candidate != null) return candidate;
            }
        }
        return canonicalHandoff(reply.errorCode());
    }

    static String canonicalHandoff(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return switch (raw.trim()) {
            case "NeedsPrivateSignIn", "NEEDS_PRIVATE_SIGN_IN" -> "NeedsPrivateSignIn";
            case "NeedsMFA", "NEEDS_MFA" -> "NeedsMFA";
            case "NeedsCaptcha", "NEEDS_CAPTCHA" -> "NeedsCaptcha";
            case "NeedsFileUpload", "NEEDS_FILE_UPLOAD" -> "NeedsFileUpload";
            case "NeedsCommitApproval", "NEEDS_COMMIT_APPROVAL" -> "NeedsCommitApproval";
            case "NeedsUntrustedOriginApproval", "NEEDS_UNTRUSTED_ORIGIN_APPROVAL" -> "NeedsUntrustedOriginApproval";
            case "NeedsUserDisambiguation", "NEEDS_USER_DISAMBIGUATION" -> "NeedsUserDisambiguation";
            default -> null;
        };
    }

    /** Translate a page-command / walkthrough HITL handoff into Alpha's takeover reason wire enum. */
    static String takeoverReasonForBrowserHandoff(String handoff, JSONObject data) {
        if (handoff == null) return "TakeoverPermission";
        return switch (handoff) {
            case "NeedsPrivateSignIn", "NeedsMFA", "NeedsCaptcha" -> "TakeoverAuth";
            case "NeedsCommitApproval" -> {
                String category = optNonNullString(data, "category", "").toLowerCase(java.util.Locale.ROOT);
                String label = optNonNullString(data, "label", "").toLowerCase(java.util.Locale.ROOT);
                boolean payment = category.contains("pay") || category.contains("checkout") || category.contains("purchase")
                    || label.contains("pay") || label.contains("buy") || label.contains("checkout") || label.contains("order");
                yield payment ? "TakeoverPayment" : "TakeoverPermission";
            }
            case "NeedsUserDisambiguation" -> "TakeoverAmbiguous";
            default -> "TakeoverPermission";
        };
    }

    static String handoffRefusalCode(String handoff) {
        return switch (handoff) {
            case "NeedsPrivateSignIn" -> "NEEDS_PRIVATE_SIGN_IN";
            case "NeedsMFA" -> "NEEDS_MFA";
            case "NeedsCaptcha" -> "NEEDS_CAPTCHA";
            case "NeedsFileUpload" -> "NEEDS_FILE_UPLOAD";
            case "NeedsCommitApproval" -> "NEEDS_COMMIT_APPROVAL";
            case "NeedsUntrustedOriginApproval" -> "NEEDS_UNTRUSTED_ORIGIN_APPROVAL";
            case "NeedsUserDisambiguation" -> "NEEDS_USER_DISAMBIGUATION";
            default -> "BROWSER_HANDOFF_REQUIRED";
        };
    }

    private static String sanitizeBrowserErrorCode(String raw) {
        if (raw == null || raw.isBlank()) return "BROWSER_DOM_FAILED";
        String clean = raw.trim().toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
        return clean.isEmpty() ? "BROWSER_DOM_FAILED" : clampBrowserString(clean, 64);
    }

    private static String validBrowserToken(Object value) {
        if (!(value instanceof String str)) return null;
        String trimmed = str.trim();
        if (trimmed.isEmpty() || trimmed.length() > 128) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x21 || c == 0x7F) return null;
        }
        return trimmed;
    }

    private static String clampBrowserString(String value, int maxLen) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }

    private static ReversibleProfileController.ProfileSpec resolveProfileSpec(JSONObject op) {
        String profileId = op.optString("profileId", "");
        JSONObject overrides = op.optJSONObject("settings");
        if (overrides == null || overrides.length() == 0) {
            return ReversibleProfileController.builtInProfile(profileId);
        }
        Map<ReversibleProfileController.SettingKey, String> targets = new java.util.EnumMap<>(ReversibleProfileController.SettingKey.class);
        ReversibleProfileController.ProfileSpec base = ReversibleProfileController.builtInProfile(profileId);
        if (base != null) {
            targets.putAll(base.targetValues);
        }
        java.util.Iterator<String> keys = overrides.keys();
        while (keys.hasNext()) {
            String rawKey = keys.next();
            ReversibleProfileController.SettingKey key = ReversibleProfileController.SettingKey.fromWireName(rawKey);
            if (key == null) return null;
            Object value = overrides.opt(rawKey);
            if (!(value instanceof String str)) return null;
            targets.put(key, str);
        }
        if (profileId.trim().isEmpty() || targets.isEmpty()) return null;
        return new ReversibleProfileController.ProfileSpec(profileId, op.optString("displayName", profileId), targets);
    }

    private boolean hasAppFunctionsManager() {
        return appFunctionsBridge != null && appFunctionsBridge.isAvailable();
    }

    private void postReceipt(int opId, StepOutcome outcome) {
        if (outcome == null) return;
        try {
            JSONObject receipt = new JSONObject();
            receipt.put("opId", opId);
            receipt.put("outcome", outcome.outcome);
            if (outcome.refusalCode != null) receipt.put("refusalCode", outcome.refusalCode);
            if (outcome.postSnapshotId > 0) receipt.put("postSnapshotId", outcome.postSnapshotId);
            if (outcome.evidence == ReadbackEvidence.TEXT_VERIFIED) receipt.put("textVerified", true);
            if (outcome.evidence == ReadbackEvidence.NAMED_PRESS_ACCEPTED) receipt.put("pressAccepted", true);
            if (outcome.result != null) receipt.put("result", outcome.result);
            sendJson("POST", ROUTE_RECEIPT, receipt);
        } catch (JSONException ignored) {
            return;
        }
    }

    static boolean shouldRefreshPostActuation(String opType) {
        if (opType == null) return false;
        switch (opType) {
            case "ui_click":
            case "ui_scroll":
            case "ui_key_event":
            case "ui_gesture":
            case "ui_global_action":
            case "app_open_url":
            case "app_launch_package":
            case "app_function_execute":
            case "browser_snapshot":
            case "browser_click":
            case "browser_fill":
            case "browser_select":
            case "browser_scroll":
            case "browser_follow":
            case "browser_guide":
                return true;
            default:
                return false;
        }
    }

    static boolean isValidCoordinate(float value) {
        return Float.isFinite(value) && value >= 0f;
    }

    static boolean isBlockedByTakeoverPause(String opType, VirtualDisplaySessionManager.SessionState sessionState) {
        if (sessionState != VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER || opType == null) {
            return false;
        }
        switch (opType) {
            case "ui_click":
            case "ui_set_text":
            case "ui_scroll":
            case "ui_key_event":
            case "ui_gesture":
            case "ui_global_action":
            case "app_function_execute":
            case "app_launch_package":
            case "app_open_url":
            case "virtual_display_launch":
            case "browser_click":
            case "browser_fill":
            case "browser_select":
            case "browser_scroll":
            case "browser_follow":
            case "browser_guide":
                return true;
            default:
                return false;
        }
    }

    static boolean allowsScreenState(String type, boolean interactive) {
        return interactive || "profile_restore".equals(type) || "virtual_display_release".equals(type);
    }

    static String checkLiveForegroundForOp(
        String opType,
        int targetDisplay,
        String expectedPackage,
        String livePackage,
        String liveActivity,
        boolean foregroundProtected
    ) {
        if (targetDisplay != Display.DEFAULT_DISPLAY || !AlphaControlPolicy.requiresSnapshot(opType)) {
            return null;
        }
        if (livePackage != null && !livePackage.isEmpty()) {
            if (AlphaControlPolicy.isBlockedObservation(livePackage, liveActivity)) {
                return "BLOCKED_PACKAGE";
            }
            if (expectedPackage != null && !expectedPackage.isEmpty() && !expectedPackage.equals(livePackage)) {
                return "STALE_SNAPSHOT";
            }
        }
        if (foregroundProtected && !"ui_read_tree".equals(opType)) {
            return "SCREEN_PROTECTED";
        }
        return null;
    }

    private boolean isOwnedActiveVirtualDisplay(int displayId) {
        VirtualDisplaySessionManager.SessionSnapshot snap = sessionManager.currentSnapshot();
        return snap.state == VirtualDisplaySessionManager.SessionState.RUNNING
            && snap.mode == VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY
            && snap.displayId == displayId;
    }

    private static String refusalCodeForException(RuntimeException failed) {
        if (failed instanceof ActivityNotFoundException) return "APP_NOT_FOUND";
        if (failed instanceof SecurityException) return "SECURITY_EXCEPTION";
        return "EXECUTION_FAILED";
    }

    private static int[] decodeJpegDimensions(byte[] jpeg, int fallbackWidth) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
        int width = bounds.outWidth > 0 ? bounds.outWidth : fallbackWidth;
        int height = Math.max(0, bounds.outHeight);
        return new int[] { width, height };
    }

    private static ScheduledExecutorService newDaemonWorker() {
        return Executors.newSingleThreadScheduledExecutor((runnable) -> {
            Thread thread = new Thread(runnable, "alpha-control-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static ExecutorService newInterruptWorker() {
        return Executors.newSingleThreadExecutor((runnable) -> {
            Thread thread = new Thread(runnable, "alpha-control-interrupt");
            thread.setDaemon(true);
            return thread;
        });
    }

    private boolean isControlConnected() {
        return accessibilityLiveSupplier.getAsBoolean() || (bridgeClient != null && bridgeClient.isConnected());
    }

    private ScheduledExecutorService ensureWorkerLocked() {
        if (worker == null || worker.isShutdown()) {
            worker = newDaemonWorker();
        }
        return worker;
    }

    private ExecutorService ensureInterruptWorkerLocked() {
        if (interruptWorker == null || interruptWorker.isShutdown()) {
            interruptWorker = newInterruptWorker();
        }
        return interruptWorker;
    }

    private ScheduledExecutorService ensureActiveWorker() {
        synchronized (workerLock) {
            if (!running.get()) return null;
            return ensureWorkerLocked();
        }
    }

    private ScheduledExecutorService activateConnectedWorkers() {
        synchronized (workerLock) {
            if (!running.get()) return null;
            ScheduledExecutorService activeWorker = ensureWorkerLocked();
            ensureInterruptWorkerLocked();
            if (pollTask == null || pollTask.isCancelled() || pollTask.isDone()) {
                try {
                    pollTask = activeWorker.scheduleWithFixedDelay(this::pollOnceSafe, 250L, 400L, TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException ignored) {
                    pollTask = null;
                }
            }
            return activeWorker;
        }
    }

    private void stopPollingLocked(boolean mayInterrupt) {
        ScheduledFuture<?> task = pollTask;
        pollTask = null;
        if (task != null) {
            task.cancel(mayInterrupt);
        }
    }

    private void submitWorker(Runnable task) {
        ScheduledExecutorService activeWorker = ensureActiveWorker();
        if (activeWorker != null) {
            submitOn(activeWorker, task);
        }
    }

    private void submitInterrupt(Runnable task) {
        ExecutorService activeInterrupt;
        synchronized (workerLock) {
            if (!running.get()) return;
            activeInterrupt = ensureInterruptWorkerLocked();
        }
        submitOn(activeInterrupt, task);
    }

    private static void submitOn(ExecutorService target, Runnable task) {
        try {
            target.execute(task);
        } catch (RejectedExecutionException ignored) {
            return;
        }
    }

    private void pollOnceSafe() {
        if (!running.get() || !foregroundRetired.isDone() || !isControlConnected()) return;
        try {
            pollOnce();
        } catch (RuntimeException ignored) {
            return;
        }
    }

    private TransportResponse sendJson(String method, String path, JSONObject body) {
        if (transport == null) return null;
        byte[] bytes = body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8);
        try {
            return transport.request(method, path, bytes).get(5, TimeUnit.SECONDS);
        } catch (Exception unavailable) {
            return null;
        }
    }
}

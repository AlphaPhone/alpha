// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"; spec/app/control/index.md, "Story: Enforce formal safety guarantees over external app control"
package ai.alphacompute.control;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.RegionIterator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;

/**
 * AccessibilityService providing multi-window UI tree perception, Firefox/GeckoView URL and
 * Compose toolbar extraction, protected-screen detection, touch preemption, and semantic actuation.
 */
public final class AlphaAccessibilityService extends AccessibilityService {
    /** Listener notified when physical touch preemption, screen change, or lifecycle state occurs. */
    public interface ControlListener {
        void onServiceStateChanged(boolean connected);
        void onForegroundChanged(String packageName, String activityName);
        void onPhysicalPreemption(String packageName);
        void onScreenOff();
    }

    /** Lifecycle and foreground listener used by the always-floating Ask Alpha native overlay. */
    public interface OverlayLifecycleListener {
        void onAccessibilityConnected(AlphaAccessibilityService service);
        void onAccessibilityDisconnected();
        void onForegroundWindowChanged(String packageName, String activityName, boolean protectedScreen, boolean blockedTarget);
        default void onOverlayEnvironmentChanged(
            boolean systemOverlayHidden,
            boolean externalImeVisible,
            boolean bottomInteractiveControls,
            VolumeRail volumeRail
        ) {}
        default void onOverlayEnvironmentChanged(
            boolean systemOverlayHidden, boolean externalImeVisible, BottomControls controls, VolumeRail volumeRail
        ) {
            onOverlayEnvironmentChanged(systemOverlayHidden, externalImeVisible, controls != null, volumeRail);
        }
    }

    /** Immutable normalized UI node snapshot exported to the resident agent. */
    public static final class SerializedNode {
        public final String nodeId;
        public final String role;
        public final String resourceId;
        public final String text;
        public final String contentDescription;
        public final String hintText;
        public final Rect bounds;
        public final boolean clickable;
        public final boolean editable;
        public final boolean scrollable;
        public final boolean sensitive;

        public SerializedNode(
            String nodeId,
            String role,
            String resourceId,
            String text,
            String contentDescription,
            String hintText,
            Rect bounds,
            boolean clickable,
            boolean editable,
            boolean scrollable,
            boolean sensitive
        ) {
            this.nodeId = nodeId;
            this.role = role;
            this.resourceId = resourceId;
            this.text = text;
            this.contentDescription = contentDescription;
            this.hintText = hintText;
            this.bounds = bounds;
            this.clickable = clickable;
            this.editable = editable;
            this.scrollable = scrollable;
            this.sensitive = sensitive;
        }
    }

    /** Immutable foreground capture returned to AlphaUiControlExecutor. */
    public static final class CapturedObservation {
        public final int localRevision;
        public final String packageName;
        public final String activityName;
        public final String webUri;
        public final AlphaControlPolicy.ScreenProtection protection;
        public final int windowCount;
        public final int primaryWindowId;
        public final List<SerializedNode> nodes;

        public CapturedObservation(
            int localRevision,
            String packageName,
            String activityName,
            String webUri,
            AlphaControlPolicy.ScreenProtection protection,
            int windowCount,
            int primaryWindowId,
            List<SerializedNode> nodes
        ) {
            this.localRevision = localRevision;
            this.packageName = packageName;
            this.activityName = activityName;
            this.webUri = webUri;
            this.protection = protection;
            this.windowCount = windowCount;
            this.primaryWindowId = primaryWindowId;
            this.nodes = nodes;
        }
    }

    /** Holds a visible primary-window capture privately until an explicit owner command publishes it. */
    public static final class PreparedObservation {
        private final AlphaAccessibilityService service;
        private final CapturedObservation observation;
        private final AccessibilityNodeInfo primaryRoot;
        private final Map<String, CachedNode> nodes;

        private PreparedObservation(AlphaAccessibilityService service, CapturedObservation observation,
            AccessibilityNodeInfo primaryRoot, Map<String, CachedNode> nodes) {
            this.service = service;
            this.observation = observation;
            this.primaryRoot = primaryRoot;
            this.nodes = Map.copyOf(nodes);
        }

        public CapturedObservation observation() { return observation; }

        public boolean isCurrent() { return service.preparedOwnerCurrent(this); }

        private ActionWindow visibleWindow() {
            if (Thread.currentThread().isInterrupted() || service != LIVE.get()
                || !service.matchesActivity(observation.packageName, observation.activityName)) return null;
            List<AccessibilityWindowInfo> windows = service.getWindows();
            var primary = findPrimaryAppWindow(windows);
            if (primary == null || primary.getId() != observation.primaryWindowId
                || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && primary.getDisplayId() != Display.DEFAULT_DISPLAY) return null;
            if (!primary.isFocused() && (!observation.packageName.equals(service.activePackage)
                || windows.stream().noneMatch(window -> window.isFocused() && isSelfNode(window.getRoot())
                    && (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || window.getDisplayId() == Display.DEFAULT_DISPLAY)))) return null;
            var visible = service.currentActionWindow(observation.packageName, observation.primaryWindowId, windows, primary);
            return visible != null && primaryRoot.equals(visible.root()) ? visible : null;
        }

        public boolean isVisibleCurrent() {
            try {
                return visibleWindow() != null;
            } catch (RuntimeException windowUnavailable) {
                return false;
            }
        }

        public boolean canCaptureImage() {
            var visible = visibleWindow();
            return visible != null && clearImageTree(visible.root(), visible.window());
        }

        /** An empty list is a clear window without labels. A lost or refused window returns null. */
        public List<SerializedNode> readVisible(int maxNodes) {
            var visible = visibleWindow();
            if (visible == null || maxNodes <= 0 || Thread.currentThread().isInterrupted()) return null;
            var bounds = new Rect();
            visible.window().getBoundsInScreen(bounds);
            if (bounds.isEmpty()) return null;
            List<SerializedNode> words = new ArrayList<>();
            collectNodes(visible.root(), observation.primaryWindowId, false,
                Math.min(maxNodes, AlphaControlPolicy.MAX_OBSERVED_NODES), words, null, observation.packageName, bounds);
            if (words.isEmpty()) return canCaptureImage() ? List.of() : null;
            return isVisibleCurrent() ? List.copyOf(words) : null;
        }

        public boolean isFocusedCurrent() {
            if (!service.matchesActivity(observation.packageName, observation.activityName)) return false;
            ActionWindow focused = service.focusedActionWindow(primaryRoot, observation.packageName);
            return focused != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || focused.window().getDisplayId() == Display.DEFAULT_DISPLAY);
        }

        public boolean awaitFocusedCurrent(BooleanSupplier current) {
            BooleanSupplier interrupted = () -> Thread.currentThread().isInterrupted() || !current.getAsBoolean();
            try {
                return service.awaitActionFocus(primaryRoot, observation.packageName, interrupted, true)
                    && isFocusedCurrent() && !interrupted.getAsBoolean();
            } catch (InterruptedException canceled) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        public PreparedObservation refreshFocused(BooleanSupplier current, int maxNodes) {
            return refreshFocused(current, maxNodes, false);
        }

        public PreparedObservation readFocused(BooleanSupplier current, int maxNodes) {
            return refreshFocused(current, maxNodes, true);
        }

        private PreparedObservation refreshFocused(BooleanSupplier current, int maxNodes, boolean waitForVisibleNodes) {
            if (maxNodes <= 0 || !awaitFocusedCurrent(current)) return null;
            long deadline = SystemClock.elapsedRealtime() + OWNER_SCREEN_SETTLE_LIMIT_MS;
            while (!Thread.currentThread().isInterrupted() && current.getAsBoolean()) {
                OwnerCapture sample = service.sampleOwnerObservation(maxNodes, this);
                if (sample instanceof ObservedOwnerWindow visible) {
                    PreparedObservation fresh = visible.prepared();
                    return fresh.isFocusedCurrent() && !Thread.currentThread().isInterrupted() && current.getAsBoolean() ? fresh : null;
                }
                if (!waitForVisibleNodes || sample != UnavailableOwnerWindow.EMPTY_TREE || !isFocusedCurrent()) return null;
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) return null;
                try {
                    Thread.sleep(Math.min(remaining, ACTION_SAMPLE_INTERVAL_MS));
                } catch (InterruptedException canceled) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                if (SystemClock.elapsedRealtime() > deadline) return null;
            }
            return null;
        }
    }

    private sealed interface OwnerCapture permits ObservedOwnerWindow, UnavailableOwnerWindow {}
    private record ObservedOwnerWindow(PreparedObservation prepared) implements OwnerCapture {}
    private enum UnavailableOwnerWindow implements OwnerCapture { EMPTY_TREE, REFUSED }

    /** Result of a Tier-1 AccessibilityService screenshot capture. */
    public static final class ScreenshotCapture {
        public final String base64Jpeg;
        public final int width;
        public final int height;
        public final String errorCode;

        public ScreenshotCapture(String base64Jpeg, int width, int height, String errorCode) {
            this.base64Jpeg = base64Jpeg;
            this.width = width;
            this.height = height;
            this.errorCode = errorCode;
        }
    }

    private static final String TAG_SERVICE = "AlphaAccessibilityService";
    private static final String TAG_POLICY = "AlphaControlPolicy";
    private static final String SELF_PACKAGE = "ai.alphacompute.alphaphone";
    private static final String CALENDAR_PACKAGE = "ai.alphacompute.native.calendar";
    private static final String SHEET_PACKAGE = "ai.alphacompute.os.overlay";
    private static final String SYSTEM_UI_PACKAGE = "com.android.systemui";
    private static final String ANDROID_SYSTEM_PACKAGE = "android";
    private static final String INTENT_RESOLVER_PACKAGE = "com.android.intentresolver";
    private static final String GOOGLE_INTENT_RESOLVER_PACKAGE = "com.google.android.intentresolver";
    private static final int MAX_SYSTEM_SHEET_SCAN_NODES = 64;
    private static final int MAX_WINDOW_NODES = AlphaControlPolicy.MAX_OBSERVED_NODES * 16;
    private static final long RETRY_OBSERVE_INTERVAL_MS = 400L;
    private static final long OVERLAY_ENV_POLL_INTERVAL_MS = 150L;
    private static final long ACTION_FOCUS_LIMIT_MS = 500L;
    private static final long OWNER_SCREEN_SETTLE_LIMIT_MS = 150L;
    private static final long TEXT_READBACK_LIMIT_MS = 350L;
    private static final long ACTION_SAMPLE_INTERVAL_MS = 25L;
    private static final AtomicReference<AlphaAccessibilityService> LIVE = new AtomicReference<>();
    private static final AtomicReference<ControlListener> LISTENER = new AtomicReference<>();
    private static final AtomicReference<OverlayLifecycleListener> OVERLAY_LISTENER = new AtomicReference<>();
    record AssistWebUri(String packageName, String url, long receivedAt) {
        String forObservation(String target, long now) {
            return packageName.equals(target) && now >= receivedAt && now - receivedAt <= 5_000L ? url : null;
        }
    }
    private static final AtomicReference<AssistWebUri> ASSIST_WEB_URI = new AtomicReference<>();
    private static final AtomicBoolean ACTUATION_IN_PROGRESS = new AtomicBoolean(false);
    private static final Executor SCREENSHOT_EXECUTOR = Executors.newSingleThreadExecutor((runnable) -> {
        Thread thread = new Thread(runnable, "alpha-control-screenshot");
        thread.setDaemon(true);
        return thread;
    });

    static final class CoalescingRunner {
        private final Executor executor;
        private final Runnable task;
        private final AtomicBoolean scheduled = new AtomicBoolean(false);
        private final AtomicBoolean dirty = new AtomicBoolean(false);

        CoalescingRunner(Executor executor, Runnable task) {
            this.executor = executor;
            this.task = task;
        }

        void request() {
            dirty.set(true);
            if (!scheduled.compareAndSet(false, true)) {
                return;
            }
            try {
                executor.execute(this::drain);
            } catch (RuntimeException rejected) {
                scheduled.set(false);
            }
        }

        void reset() {
            dirty.set(false);
            scheduled.set(false);
        }

        private void drain() {
            try {
                while (dirty.getAndSet(false)) {
                    task.run();
                }
            } finally {
                scheduled.set(false);
                if (dirty.get() && scheduled.compareAndSet(false, true)) {
                    try {
                        executor.execute(this::drain);
                    } catch (RuntimeException rejected) {
                        scheduled.set(false);
                    }
                }
            }
        }
    }

    private final AtomicInteger localRevision = new AtomicInteger(0);
    private final AtomicInteger lastObservedNodes = new AtomicInteger(0);
    private final AtomicLong lastRetryObserveElapsedMs = new AtomicLong(0L);
    private final AtomicLong lastScreenshotElapsedMs = new AtomicLong(0L);
    private final AtomicLong lastOverlayEnvCheckElapsedMs = new AtomicLong(0L);
    private final Handler overlayEnvHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean overlayEnvTrailingPending = new AtomicBoolean(false);
    private final Object overlayEnvExecutorLock = new Object();
    private ExecutorService overlayEnvExecutor;
    private CoalescingRunner overlayEnvRunner;
    private CoalescingRunner overlayForegroundRunner;
    private CoalescingRunner systemUiForegroundRunner;
    private CoalescingRunner fallbackObserveRunner;
    private final AtomicBoolean pendingOverlayEnvForce = new AtomicBoolean(false);
    private record ForegroundCheck(String packageName, String activityName, boolean requireWindow) {}
    private final AtomicReference<ForegroundCheck> latestForegroundCheck = new AtomicReference<>();
    private final AtomicReference<String> pendingSystemUiClassName = new AtomicReference<>("");
    private final AtomicLong foregroundEventEpoch = new AtomicLong(0L);
    private final AtomicLong pendingSystemUiEpoch = new AtomicLong(0L);
    private final AtomicBoolean serviceDestroyed = new AtomicBoolean(false);
    private final WindowChangeWaiters windowChangeWaiters = new WindowChangeWaiters();
    private final Runnable overlayEnvTrailingCheck = () -> {
        overlayEnvTrailingPending.set(false);
        refreshOverlayEnvironmentIfNeeded(true);
    };
    private final Object nodeCacheLock = new Object();
    private final Map<String, CachedNode> liveNodes = new HashMap<>();
    private int nodeCacheRevision;
    private AccessibilityNodeInfo nodeCachePrimaryRoot;
    private volatile String activePackage = "";
    private volatile String activeActivity = "";
    private volatile ActivityWindow restrictedWindow;
    private volatile String lastObservedPackage = "";
    private volatile boolean activeWindowFlagSecure;
    private volatile boolean lastEnvInitialized;
    private volatile boolean lastEnvSystemOverlayHidden;
    private volatile VolumeRail lastEnvVolumeRail;
    private volatile boolean lastEnvExternalImeVisible;
    private volatile BottomControls lastEnvBottomControls;

    /** Return the currently connected accessibility service instance, or null if disabled. */
    public static AlphaAccessibilityService live() {
        return LIVE.get();
    }

    /** Register the native executor listener for lifecycle, foreground, and touch-preemption callbacks. */
    public static void setControlListener(ControlListener listener) {
        LISTENER.set(listener);
    }

    /** Register the always-floating overlay lifecycle listener, immediately notifying if already connected. */
    public static void setOverlayLifecycleListener(OverlayLifecycleListener listener) {
        OVERLAY_LISTENER.set(listener);
        AlphaAccessibilityService current = LIVE.get();
        if (listener != null && current != null) {
            listener.onAccessibilityConnected(current);
            current.refreshOverlayForeground();
        }
    }

    static final class ForegroundTarget {
        final String packageName;
        final String activityName;

        ForegroundTarget(String packageName, String activityName) {
            this.packageName = packageName == null ? "" : packageName;
            this.activityName = activityName == null ? "" : activityName;
        }
    }

    /** Returns the last observed non-overlay foreground application package name. */
    public String currentForegroundPackage() {
        return activePackage;
    }

    // spec/app/assistant/context.md, "The Android overlay attaches a picture of an Alpha app only when the owner chooses Screen and the same app stays clear"
    static final class ScreenshotWindow {
        private record Visit(int id, Object request) {}
        private final AtomicReference<Visit> pending = new AtomicReference<>();

        BooleanSupplier select(int windowId, Object request) {
            var visit = new Visit(windowId, request);
            pending.set(visit);
            return () -> pending.get() == visit;
        }

        void finish(Object request) {
            var visit = pending.get();
            if (visit != null && visit.request() == request) pending.compareAndSet(visit, null);
        }

        void retire() {
            pending.set(null);
        }

        void onWindow(int id, int changes, BooleanSupplier ownOrKeyboard) {
            var visit = pending.get();
            if (visit == null || id < 0) return;
            boolean removed = (changes & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0;
            boolean activated = (changes & (AccessibilityEvent.WINDOWS_CHANGE_ACTIVE | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED)) != 0;
            if (visit.id() == id ? removed : activated && !removed && !ownOrKeyboard.getAsBoolean()) {
                pending.compareAndSet(visit, null);
            }
        }
    }

    private static final ScreenshotWindow SCREENSHOT_WINDOW = new ScreenshotWindow();

    public static BooleanSupplier watchScreenshotWindow(int windowId, Object request) {
        return SCREENSHOT_WINDOW.select(windowId, request);
    }

    public static void finishScreenshotWindow(Object request) {
        SCREENSHOT_WINDOW.finish(request);
    }

    private boolean isOverlayOrInputWindow(int id) {
        var windows = getWindows();
        if (windows == null) return false;
        for (var window : windows) {
            if (window != null && window.getId() == id) return shouldSkipWindowRoot(window);
        }
        return false;
    }

    static final class WindowChangeWaiters {
        private final CopyOnWriteArrayList<CountDownLatch> latches = new CopyOnWriteArrayList<>();

        void register(CountDownLatch latch) {
            if (latch != null) {
                latches.add(latch);
            }
        }

        void unregister(CountDownLatch latch) {
            if (latch != null) {
                latches.remove(latch);
            }
        }

        boolean onWindowEvent(
            int eventType,
            String previousPackage,
            String nextPackage,
            String previousActivity,
            String nextActivity
        ) {
            boolean packageChanged = !safeToken(nextPackage).equals(safeToken(previousPackage));
            boolean activityChanged = !safeToken(nextActivity).equals(safeToken(previousActivity));
            if (packageChanged || activityChanged) {
                notifyAllWaiters();
                return true;
            }
            return false;
        }

        private void notifyAllWaiters() {
            if (latches.isEmpty()) return;
            for (CountDownLatch latch : latches) {
                latches.remove(latch);
                latch.countDown();
            }
        }

        private static String safeToken(String value) {
            return value == null ? "" : value;
        }
    }

    /** Returns the last observed non-overlay foreground activity class name. */
    public String currentForegroundActivity() {
        return activeActivity;
    }

    /** Registers a one-shot latch released when a non-overlay package or activity transition occurs. */
    public void registerWindowChangeLatch(CountDownLatch latch) {
        windowChangeWaiters.register(latch);
    }

    /** Unregisters a previously registered window-change latch. */
    public void unregisterWindowChangeLatch(CountDownLatch latch) {
        windowChangeWaiters.unregister(latch);
    }

    /** Fingerprints the windows other than Alpha's and the primary window's node tree, so a closed dialog, sheet, menu or keyboard reads as a change. */
    public String windowSignature() {
        StringBuilder signature = new StringBuilder();
        List<AccessibilityWindowInfo> windows = getWindows();
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && isSelfNode(root)) continue;
            signature.append(window.getId()).append(':').append(window.getType()).append(':').append(window.getLayer()).append(';');
        }
        AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
        AccessibilityNodeInfo primaryRoot = primary == null ? null : primary.getRoot();
        if (primaryRoot != null) appendTreeShape(primaryRoot, signature, new int[] { 256 });
        return signature.toString();
    }

    private static void appendTreeShape(AccessibilityNodeInfo node, StringBuilder signature, int[] budget) {
        if (node == null || budget[0]-- <= 0) return;
        signature.append('(').append(node.getClassName()).append('#').append(node.getViewIdResourceName());
        for (int i = 0; i < node.getChildCount(); i++) appendTreeShape(node.getChild(i), signature, budget);
        signature.append(')');
    }

    ForegroundTarget liveForegroundTarget() {
        List<AccessibilityWindowInfo> windows = getWindows();
        String securityOverlayPkg = findSystemSecurityOverlayPackage(windows);
        AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
        AccessibilityNodeInfo primaryRoot = primary != null ? primary.getRoot() : null;
        String primaryPkg = (primaryRoot != null && primaryRoot.getPackageName() != null && !isSelfNode(primaryRoot))
            ? primaryRoot.getPackageName().toString()
            : null;
        String pkg = activePackage;
        return resolveLiveForegroundTarget(securityOverlayPkg, primaryPkg, pkg,
            activityOnWindow(pkg, activeActivity, restrictedWindow, primary == null ? -1 : primary.getId()));
    }

    static ForegroundTarget resolveLiveForegroundTarget(
        String securityOverlayPackage,
        String primaryWindowPackage,
        String trackedPackage,
        String trackedActivity
    ) {
        String trackedPkg = trackedPackage == null ? "" : trackedPackage;
        String trackedAct = trackedActivity == null ? "" : trackedActivity;
        if (securityOverlayPackage != null && !securityOverlayPackage.isEmpty()) {
            String act = securityOverlayPackage.equals(trackedPkg) ? trackedAct : "";
            return new ForegroundTarget(securityOverlayPackage, act);
        }
        if (primaryWindowPackage != null && !primaryWindowPackage.isEmpty() && !isOverlayPackage(primaryWindowPackage)) {
            String act = primaryWindowPackage.equals(trackedPkg) ? trackedAct : "";
            return new ForegroundTarget(primaryWindowPackage, act);
        }
        return isOverlayPackage(trackedPkg) ? new ForegroundTarget("", "") : new ForegroundTarget(trackedPkg, trackedAct);
    }

    /** Record a canonical URL supplied by VoiceInteractionSession AssistContent.getWebUri(). */
    public static void updateAssistWebUri(String packageName, String webUri) {
        if (packageName == null || packageName.isBlank() || isOverlayPackage(packageName)
            || webUri == null || !AlphaControlPolicy.isValidHttpsUrl(webUri)) {
            clearAssistWebUri();
            return;
        }
        ASSIST_WEB_URI.set(new AssistWebUri(packageName.trim(), webUri.trim(), SystemClock.elapsedRealtime()));
    }

    public static void clearAssistWebUri() {
        ASSIST_WEB_URI.set(null);
    }

    /** Mark whether an automated actuation step is currently executing so user touch triggers preemption. */
    public static void setActuationInProgress(boolean active) {
        ACTUATION_IN_PROGRESS.set(active);
    }

    private void ensureOverlayRunners() {
        synchronized (overlayEnvExecutorLock) {
            if (serviceDestroyed.get()) return;
            if (overlayEnvExecutor == null || overlayEnvExecutor.isShutdown()) {
                overlayEnvExecutor = Executors.newSingleThreadExecutor((runnable) -> {
                    Thread thread = new Thread(runnable, "alpha-control-overlay-env");
                    thread.setDaemon(true);
                    return thread;
                });
                overlayEnvRunner = new CoalescingRunner(overlayEnvExecutor, this::runOverlayEnvironmentCheckOffMain);
                overlayForegroundRunner = new CoalescingRunner(overlayEnvExecutor, this::runOverlayForegroundCheckOffMain);
                systemUiForegroundRunner = new CoalescingRunner(overlayEnvExecutor, this::runSystemUiForegroundCheckOffMain);
                fallbackObserveRunner = new CoalescingRunner(overlayEnvExecutor, this::runFallbackObserveOffMain);
            }
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        serviceDestroyed.set(false);
        ensureOverlayRunners();
        restrictedWindow = null;
        LIVE.set(this);
        SCREENSHOT_WINDOW.retire();
        Log.i(TAG_SERVICE, "event=connected tier=TierAccessibility");
        ControlListener listener = LISTENER.get();
        if (listener != null) listener.onServiceStateChanged(true);
        OverlayLifecycleListener overlayListener = OVERLAY_LISTENER.get();
        if (overlayListener != null) {
            overlayListener.onAccessibilityConnected(this);
            refreshOverlayForeground();
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START && ACTUATION_IN_PROGRESS.get()) {
            ControlListener listener = LISTENER.get();
            if (listener != null) listener.onPhysicalPreemption(activePackage);
            return;
        }
        CharSequence rawEventPkg = event.getPackageName();
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            restrictedWindow = nextActivityWindow(restrictedWindow, type, null, null, event.getWindowId(),
                event.getWindowChanges(), this::declaredActivity);
            if (LIVE.get() == this) {
                int id = event.getWindowId();
                SCREENSHOT_WINDOW.onWindow(id, event.getWindowChanges(),
                    () -> (rawEventPkg != null && isOverlayPackage(rawEventPkg.toString())) || isOverlayOrInputWindow(id));
            }
            refreshOverlayEnvironmentIfNeeded(lastEnvSystemOverlayHidden);
            if (overlayEnvTrailingPending.compareAndSet(false, true)) {
                overlayEnvHandler.postDelayed(overlayEnvTrailingCheck, OVERLAY_ENV_POLL_INTERVAL_MS);
            }
        }
        if (rawEventPkg != null && isOverlayPackage(rawEventPkg.toString())) {
            return;
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (SYSTEM_UI_PACKAGE.equals(nodeText(rawEventPkg))) {
                refreshOverlayEnvironmentIfNeeded(true);
                scheduleSystemUiForegroundUpdate(event.getClassName() == null ? "" : event.getClassName().toString());
                return;
            }
            clearAssistWebUri();
            if (ANDROID_SYSTEM_PACKAGE.equals(nodeText(rawEventPkg))) {
                refreshOverlayEnvironmentIfNeeded(true);
                if (overlayEnvTrailingPending.compareAndSet(false, true)) {
                    overlayEnvHandler.postDelayed(overlayEnvTrailingCheck, OVERLAY_ENV_POLL_INTERVAL_MS);
                }
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                restrictedWindow = nextActivityWindow(restrictedWindow, type, nodeText(rawEventPkg),
                    nodeText(event.getClassName()), event.getWindowId(), 0, this::declaredActivity);
            }
            String previousPackage = activePackage;
            String previousActivity = activeActivity;
            CharSequence pkg = rawEventPkg;
            CharSequence cls = event.getClassName();
            if (pkg != null && pkg.length() > 0 && !isOverlayPackage(pkg.toString())) {
                foregroundEventEpoch.incrementAndGet();
                activePackage = pkg.toString();
            }
            activeActivity = resolveNextActivity(
                previousPackage,
                activePackage,
                activeActivity,
                cls == null ? null : cls.toString()
            );
            boolean packageChanged = !activePackage.equals(previousPackage);
            if (packageChanged) {
                activeWindowFlagSecure = false;
                lastObservedNodes.set(0);
                lastRetryObserveElapsedMs.set(0L);
            }
            boolean moved = windowChangeWaiters.onWindowEvent(type, previousPackage, activePackage, previousActivity, activeActivity);
            if (LIVE.get() == this) {
                if (moved) SCREENSHOT_WINDOW.retire();
                else if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    SCREENSHOT_WINDOW.onWindow(event.getWindowId(), AccessibilityEvent.WINDOWS_CHANGE_ACTIVE, () -> false);
                }
            }
            notifyOverlayForeground(false);
            ControlListener listener = LISTENER.get();
            if (listener != null) {
                if (AlphaControlPolicy.isBlockedTarget(activePackage, activeActivity)) {
                    Log.i(TAG_POLICY, "event=refuse pkg=" + activePackage + " targetKind=BlockedApp protection=ScreenClear");
                }
                listener.onForegroundChanged(activePackage, activeActivity);
            } else if (!activePackage.isEmpty()) {
                long nowMs = SystemClock.elapsedRealtime();
                boolean shouldObserve = (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && packageChanged)
                    || shouldRetryEmptyObservation(
                        activePackage,
                        activeActivity,
                        lastObservedPackage,
                        lastObservedNodes.get(),
                        lastRetryObserveElapsedMs.get(),
                        nowMs
                    );
                if (shouldObserve) {
                    scheduleFallbackObservation();
                }
            }
            return;
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            CharSequence eventPkgSeq = event.getPackageName();
            String eventPkg = eventPkgSeq == null ? "" : eventPkgSeq.toString();
            if (activePackage.isEmpty()
                && !eventPkg.isEmpty()
                && !ANDROID_SYSTEM_PACKAGE.equals(eventPkg)
                && !AlphaControlPolicy.isBlockedTarget(eventPkg, null)) {
                activePackage = eventPkg;
            }
            refreshOverlayEnvironmentIfNeeded(ANDROID_SYSTEM_PACKAGE.equals(eventPkg));
            long nowMs = SystemClock.elapsedRealtime();
            if (shouldRetryEmptyObservation(
                activePackage,
                activeActivity,
                lastObservedPackage,
                lastObservedNodes.get(),
                lastRetryObserveElapsedMs.get(),
                nowMs
            )) {
                lastRetryObserveElapsedMs.set(nowMs);
                ControlListener listener = LISTENER.get();
                if (listener != null) {
                    listener.onForegroundChanged(activePackage, activeActivity);
                } else {
                    scheduleFallbackObservation();
                }
            }
        }
    }

    private void scheduleSystemUiForegroundUpdate(String className) {
        if (serviceDestroyed.get()) return;
        long capturedEpoch = foregroundEventEpoch.get();
        pendingSystemUiClassName.set(className == null ? "" : className);
        pendingSystemUiEpoch.set(capturedEpoch);
        ensureOverlayRunners();
        CoalescingRunner runner;
        synchronized (overlayEnvExecutorLock) {
            runner = systemUiForegroundRunner;
        }
        if (runner != null) {
            runner.request();
        }
    }

    private void runSystemUiForegroundCheckOffMain() {
        if (serviceDestroyed.get()) return;
        String cls = pendingSystemUiClassName.get();
        long capturedEpoch = pendingSystemUiEpoch.get();
        boolean ownsForeground;
        try {
            ownsForeground = systemUiOwnsForeground();
        } catch (RuntimeException ignored) {
            return;
        }
        if (!ownsForeground || serviceDestroyed.get() || foregroundEventEpoch.get() != capturedEpoch) {
            return;
        }
        overlayEnvHandler.post(() -> applyConfirmedSystemUiForeground(cls, capturedEpoch));
    }

    private void applyConfirmedSystemUiForeground(String cls, long capturedEpoch) {
        if (serviceDestroyed.get() || LIVE.get() != this || foregroundEventEpoch.get() != capturedEpoch) return;
        String previousPackage = activePackage;
        clearAssistWebUri();
        SCREENSHOT_WINDOW.retire();
        restrictedWindow = null;
        activePackage = SYSTEM_UI_PACKAGE;
        activeActivity = resolveNextActivity(
            previousPackage,
            activePackage,
            activeActivity,
            cls == null || cls.isEmpty() ? null : cls
        );
        boolean packageChanged = !activePackage.equals(previousPackage);
        if (packageChanged) {
            activeWindowFlagSecure = false;
            lastObservedNodes.set(0);
            lastRetryObserveElapsedMs.set(0L);
        }
        notifyOverlayForeground(false);
        ControlListener listener = LISTENER.get();
        if (listener != null) {
            if (AlphaControlPolicy.isBlockedTarget(activePackage, activeActivity)) {
                Log.i(TAG_POLICY, "event=refuse pkg=" + activePackage + " targetKind=BlockedApp protection=ScreenClear");
            }
            listener.onForegroundChanged(activePackage, activeActivity);
        }
    }

    static void dispatchSystemUiForegroundCheck(
        java.util.function.BooleanSupplier ownsForegroundSupplier,
        Executor workerExecutor,
        java.util.function.Consumer<Runnable> mainPoster,
        Runnable onConfirmed
    ) {
        if (ownsForegroundSupplier == null || workerExecutor == null || mainPoster == null || onConfirmed == null) {
            return;
        }
        workerExecutor.execute(() -> {
            if (ownsForegroundSupplier.getAsBoolean()) {
                mainPoster.accept(onConfirmed);
            }
        });
    }

    private void scheduleFallbackObservation() {
        ensureOverlayRunners();
        CoalescingRunner runner;
        synchronized (overlayEnvExecutorLock) {
            runner = fallbackObserveRunner;
        }
        if (runner != null) {
            runner.request();
        }
    }

    private void runFallbackObserveOffMain() {
        if (serviceDestroyed.get() || activePackage.isEmpty() || LISTENER.get() != null) return;
        try {
            captureObservation(false, 80, null, false, true);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onInterrupt() {
        ControlListener listener = LISTENER.get();
        if (listener != null) listener.onPhysicalPreemption(activePackage);
    }

    @Override
    public void onDestroy() {
        serviceDestroyed.set(true);
        boolean wasLive = LIVE.compareAndSet(this, null);
        if (wasLive) {
            SCREENSHOT_WINDOW.retire();
            clearAssistWebUri();
        }
        overlayEnvHandler.removeCallbacks(overlayEnvTrailingCheck);
        overlayEnvTrailingPending.set(false);
        pendingOverlayEnvForce.set(false);
        latestForegroundCheck.set(null);
        pendingSystemUiClassName.set("");
        synchronized (overlayEnvExecutorLock) {
            if (overlayEnvRunner != null) overlayEnvRunner.reset();
            if (overlayForegroundRunner != null) overlayForegroundRunner.reset();
            if (systemUiForegroundRunner != null) systemUiForegroundRunner.reset();
            if (fallbackObserveRunner != null) fallbackObserveRunner.reset();
            if (overlayEnvExecutor != null) {
                overlayEnvExecutor.shutdownNow();
                overlayEnvExecutor = null;
            }
            overlayEnvRunner = null;
            overlayForegroundRunner = null;
            systemUiForegroundRunner = null;
            fallbackObserveRunner = null;
        }
        replaceNodeCache(localRevision.incrementAndGet(), null, Collections.emptyMap());
        lastObservedNodes.set(0);
        lastObservedPackage = "";
        lastRetryObserveElapsedMs.set(0L);
        if (wasLive) {
            ControlListener listener = LISTENER.get();
            if (listener != null) listener.onServiceStateChanged(false);
            OverlayLifecycleListener overlayListener = OVERLAY_LISTENER.get();
            if (overlayListener != null) overlayListener.onAccessibilityDisconnected();
        }
        super.onDestroy();
    }

    /** Capture the current multi-window observation while honoring lockscreen, FLAG_SECURE, and sensitive-node rules. */
    public CapturedObservation captureObservation(boolean includeNonInteractive, int maxNodes) {
        return captureObservation(includeNonInteractive, maxNodes, null, false, true);
    }

    /** Read the current screen for local display without replacing the observation's action handles. */
    public CapturedObservation peekObservation(boolean includeNonInteractive, int maxNodes) {
        return captureObservation(includeNonInteractive, maxNodes, null, false, false);
    }

    /** Capture only the current visible external application without replacing any native observation. */
    public PreparedObservation prepareOwnerObservation(int maxNodes) {
        OwnerCapture sample = sampleOwnerObservation(maxNodes, null);
        return sample instanceof ObservedOwnerWindow visible ? visible.prepared() : null;
    }

    private OwnerCapture sampleOwnerObservation(int maxNodes, PreparedObservation original) {
        if (maxNodes <= 0 || LIVE.get() != this || !interactiveOwner(this)) return UnavailableOwnerWindow.REFUSED;
        List<AccessibilityWindowInfo> windows = getWindows();
        AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
        if (primary == null || primary.getId() <= 0 || (!primary.isActive() && !primary.isFocused())
            || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && primary.getDisplayId() != Display.DEFAULT_DISPLAY
            || original != null && (!primary.isFocused() || primary.getId() != original.observation.primaryWindowId)) {
            return ownerObservationUnavailable("no_primary_window");
        }
        AccessibilityNodeInfo root = primary.getRoot();
        String pkg = root == null ? null : nodeText(root.getPackageName());
        if (pkg == null || !AlphaControlPolicy.isValidPackageName(pkg) || pkg.startsWith("ai.alphacompute.")
            || root.getWindowId() != primary.getId() || isProtectedOrBlocked(windows, primary, root)
            || original != null && (!pkg.equals(original.observation.packageName) || !root.equals(original.primaryRoot))) {
            return ownerObservationUnavailable("blocked_or_unavailable_root");
        }
        List<SerializedNode> visible = new ArrayList<>();
        Map<String, CachedNode> nodes = new HashMap<>();
        Rect bounds = new Rect();
        primary.getBoundsInScreen(bounds);
        if (bounds.isEmpty()) return ownerObservationUnavailable("empty_window");
        collectNodes(root, primary.getId(), false, Math.min(maxNodes, AlphaControlPolicy.MAX_OBSERVED_NODES),
            visible, nodes, pkg, bounds);
        if (LIVE.get() != this) return UnavailableOwnerWindow.REFUSED;
        String activity = pkg.equals(activePackage) ? activityOnWindow(pkg, activeActivity, restrictedWindow, primary.getId()) : "";
        if (AlphaControlPolicy.isBlockedObservation(pkg, activity)
            || original != null && !AlphaControlPolicy.matchesObservedActivity(original.observation.activityName, activity)) {
            return UnavailableOwnerWindow.REFUSED;
        }
        if (visible.isEmpty()) {
            if (original != null) return UnavailableOwnerWindow.EMPTY_TREE;
            if (!clearImageTree(root, primary)) return UnavailableOwnerWindow.REFUSED;
        }
        var observation = new CapturedObservation(0, pkg, activity, null, AlphaControlPolicy.ScreenProtection.ScreenClear,
            windows.size(), primary.getId(), List.copyOf(visible));
        Log.d(TAG_SERVICE, "event=owner_screen_capture status=available");
        return new ObservedOwnerWindow(new PreparedObservation(this, observation, root, nodes));
    }

    private static UnavailableOwnerWindow ownerObservationUnavailable(String status) {
        Log.d(TAG_SERVICE, "event=owner_screen_capture status=" + status);
        return UnavailableOwnerWindow.REFUSED;
    }

    boolean matchesActivity(String owner, String expected) {
        return AlphaControlPolicy.matchesObservedActivity(expected, owner.equals(activePackage) ? activeActivity : "");
    }

    boolean preparedOwnerCurrent(PreparedObservation prepared) {
        if (prepared.service != this || LIVE.get() != this) return false;
        var captured = prepared.observation;
        if (!matchesActivity(captured.packageName, captured.activityName)) return false;
        List<AccessibilityWindowInfo> windows = getWindows();
        AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
        if (primary == null) return captured.packageName.equals(activePackage) && !isProtectedOrBlocked(windows, null, null);
        ActionWindow observed = currentActionWindow(captured.packageName, captured.primaryWindowId, windows, primary);
        return observed != null && prepared.primaryRoot.equals(observed.root());
    }

    CapturedObservation adoptPreparedObservation(PreparedObservation prepared) {
        if (!preparedOwnerCurrent(prepared)) return null;
        var captured = prepared.observation;
        int revision = localRevision.incrementAndGet();
        recordCapture(revision, prepared.primaryRoot, prepared.nodes, captured.packageName, captured.nodes.size());
        return new CapturedObservation(revision, captured.packageName, captured.activityName, null, captured.protection,
            captured.windowCount, captured.primaryWindowId, captured.nodes);
    }

    /** Reads the target visible now without substituting the last known foreground package. */
    public CapturedObservation captureScreenTarget() {
        return captureObservation(false, 1, null, true, false);
    }

    CapturedObservation captureControlTarget() {
        return captureObservation(false, 1, null, true, true);
    }

    public static void interruptForScreenOff() {
        clearAssistWebUri();
        AlphaAccessibilityService service = LIVE.get();
        if (service != null) {
            service.restrictedWindow = null;
            service.replaceNodeCache(service.localRevision.incrementAndGet(), null, Collections.emptyMap());
        }
        ControlListener listener = LISTENER.get();
        if (listener != null) listener.onScreenOff();
    }

    static boolean interactiveOwner(Context context) {
        if (context == null) return false;
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            KeyguardManager lock = context.getSystemService(KeyguardManager.class);
            UserManager users = context.getSystemService(UserManager.class);
            return power != null && power.isInteractive()
                && lock != null && !lock.isKeyguardLocked() && !lock.isDeviceLocked()
                && users != null && users.isSystemUser() && users.isUserUnlocked()
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || users.isUserForeground());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private CapturedObservation captureObservation(
        boolean includeNonInteractive,
        int maxNodes,
        AccessibilityNodeInfo eventSource,
        boolean captureTargetOnly,
        boolean cacheForActuation
    ) {
        int limit = Math.max(1, Math.min(maxNodes, AlphaControlPolicy.MAX_OBSERVED_NODES));
        if (!interactiveOwner(this)) {
            clearAssistWebUri();
            int revision = cacheForActuation || captureTargetOnly ? localRevision.incrementAndGet() : 0;
            if (revision != 0) replaceNodeCache(revision, null, Collections.emptyMap());
            return new CapturedObservation(revision, "", "", null, AlphaControlPolicy.ScreenProtection.ScreenLocked,
                0, -1, Collections.emptyList());
        }

        List<AccessibilityWindowInfo> windows = getWindows();
        int windowCount = windows == null ? 0 : windows.size();
        AccessibilityWindowInfo primaryAppWindow = findPrimaryAppWindow(windows);
        int primaryWindowId = primaryAppWindow != null ? primaryAppWindow.getId() : -1;
        AccessibilityNodeInfo activeWindowRoot = getRootInActiveWindow();
        AccessibilityNodeInfo sourceRoot = rootOf(eventSource);
        String pkg = captureTargetOnly ? "" : activePackage;
        String windowTitle = "";
        boolean flagSecure = activeWindowFlagSecure;

        AccessibilityNodeInfo actionRoot = primaryAppWindow != null ? primaryAppWindow.getRoot() : null;
        AccessibilityNodeInfo primaryRoot = actionRoot;
        if (primaryRoot == null && !isSelfNode(activeWindowRoot)) {
            primaryRoot = activeWindowRoot;
        }
        if (primaryRoot == null && !isSelfNode(sourceRoot)) {
            primaryRoot = sourceRoot;
        }
        if (primaryAppWindow != null) {
            CharSequence title = primaryAppWindow.getTitle();
            if (title != null) windowTitle = title.toString();
        }
        if (primaryRoot != null && primaryRoot.getPackageName() != null && !isSelfNode(primaryRoot)) {
            pkg = primaryRoot.getPackageName().toString();
        }
        String securityOverlayPkg = findSystemSecurityOverlayPackage(windows);
        if (securityOverlayPkg != null) {
            pkg = securityOverlayPkg;
        }
        boolean privateTab = AlphaControlPolicy.isPrivateBrowserWindow(pkg, windowTitle, flagSecure);
        boolean sensitiveFocused = isSensitiveViewActive(windows, primaryRoot);
        AlphaControlPolicy.ScreenProtection protection = AlphaControlPolicy.classifyUnlockedScreen(
            flagSecure, privateTab, sensitiveFocused
        );

        String activity = pkg.equals(activePackage) ? activityOnWindow(pkg, activeActivity, restrictedWindow, primaryWindowId) : "";
        boolean blocked = !pkg.isEmpty() && AlphaControlPolicy.isBlockedObservation(pkg, activity);
        if (protection != AlphaControlPolicy.ScreenProtection.ScreenClear || blocked) clearAssistWebUri();
        if (captureTargetOnly) {
            int revision = localRevision.get();
            if (cacheForActuation || protection != AlphaControlPolicy.ScreenProtection.ScreenClear || blocked) {
                revision = localRevision.incrementAndGet();
                replaceNodeCache(revision, null, Collections.emptyMap());
            }
            return new CapturedObservation(revision, pkg, activity, null, protection, windowCount, primaryWindowId, Collections.emptyList());
        }
        int revision = cacheForActuation ? localRevision.incrementAndGet() : 0;
        String targetKind = pkg.isEmpty() ? "NoTarget" : (blocked ? "BlockedApp" : "AllowedApp");
        if (protection != AlphaControlPolicy.ScreenProtection.ScreenClear || blocked) {
            if (cacheForActuation) {
                recordCapture(revision, null, Collections.emptyMap(), pkg, 0);
                Log.i(TAG_POLICY, "event=refuse pkg=" + pkg + " targetKind=" + targetKind + " protection=" + protection.name());
                Log.i(TAG_SERVICE, "event=observe pkg=" + pkg + " targetKind=" + targetKind + " protection=" + protection.name() + " nodes=0 snapId=" + revision);
            }
            return new CapturedObservation(revision, pkg, activity, null, protection, windowCount, primaryWindowId, Collections.emptyList());
        }
        if (cacheForActuation && securityOverlayPkg == null
            && primaryAppWindow != null
            && primaryRoot != null
            && primaryRoot.getPackageName() != null
            && !isSelfNode(primaryRoot)
            && !pkg.isEmpty()
            && !pkg.equals(activePackage)) {
            activePackage = pkg;
            activeActivity = "";
        }

        List<SerializedNode> serialized = new ArrayList<>();
        Map<String, CachedNode> nextCache = cacheForActuation ? new HashMap<>() : null;
        AssistWebUri assist = ASSIST_WEB_URI.getAndSet(null);
        String detectedUrl = null;
        if (primaryRoot != null && isAllowedRootPackage(primaryRoot, pkg, activity)) {
            int windowId = primaryRoot.getWindowId();
            if (primaryWindowId < 0 || primaryWindowId == windowId) {
                if (assist != null) detectedUrl = assist.forObservation(pkg, SystemClock.elapsedRealtime());
                String candidateUrl = collectNodes(primaryRoot, windowId, includeNonInteractive, limit, serialized, nextCache, pkg);
                if (detectedUrl == null) detectedUrl = candidateUrl;
            }
        }

        if (nextCache != null) {
            recordCapture(revision, actionRoot, nextCache, pkg, serialized.size());
            targetKind = pkg.isEmpty() ? "NoTarget" : "AllowedApp";
            Log.i(TAG_SERVICE, "event=observe pkg=" + pkg + " targetKind=" + targetKind + " protection=" + protection.name() + " nodes=" + serialized.size() + " snapId=" + revision);
        }
        return new CapturedObservation(
            revision,
            pkg,
            activity,
            AlphaControlPolicy.isValidHttpsUrl(detectedUrl) ? detectedUrl : null,
            protection,
            windowCount,
            primaryWindowId,
            Collections.unmodifiableList(serialized)
        );
    }

    enum NamedPressOutcome { ACCEPTED, REFUSED, UNCONFIRMED }

    NamedPressOutcome clickNode(
        String nodeId, boolean longClick, String expectedPackage, int expectedRevision, BooleanSupplier interrupted
    ) {
        ActionTarget target = lookupActionTarget(nodeId, expectedRevision);
        NamedControlIdentity observed = target == null ? null : target.cached().namedControl();
        if (observed == null || !(longClick ? observed.longClick() : observed.click())
            || !expectedPackage.equals(observed.packageName())) return NamedPressOutcome.REFUSED;
        BooleanSupplier stale = () -> interrupted.getAsBoolean() || lookupActionTarget(nodeId, expectedRevision) == null;
        AccessibilityNodeInfo node = target.cached().node();
        AccessibilityNodeInfo root = target.root();
        try {
            if (!awaitActionFocus(root, expectedPackage, stale, false)) return NamedPressOutcome.REFUSED;
        } catch (InterruptedException canceled) {
            Thread.currentThread().interrupt();
            return NamedPressOutcome.REFUSED;
        }
        var words = currentWords(target.cached(), node);
        if (!observed.equals(namedControlIdentity(node, words, isEditableNode(node)))) return NamedPressOutcome.REFUSED;
        ActionWindow current = focusedActionWindow(root, expectedPackage);
        if (current == null || node.getWindowId() != current.window().getId()
            || !intersectsWindow(observed.bounds(), current.window()) || stale.getAsBoolean()) {
            return NamedPressOutcome.REFUSED;
        }
        int action = longClick ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
        try {
            return node.performAction(action) ? NamedPressOutcome.ACCEPTED : NamedPressOutcome.REFUSED;
        } catch (RuntimeException unavailable) {
            return NamedPressOutcome.UNCONFIRMED;
        }
    }

    enum TextFillOutcome { VERIFIED, REFUSED, UNCONFIRMED }

    private record CachedNode(AccessibilityNodeInfo node, NamedControlIdentity namedControl, AccessibilityNodeInfo root) {}
    private record ActionTarget(CachedNode cached, AccessibilityNodeInfo root) {}

    TextFillOutcome setNodeText(
        String nodeId, String text, String expectedPackage, int expectedRevision, BooleanSupplier interrupted
    ) {
        ActionTarget target = lookupActionTarget(nodeId, expectedRevision);
        if (target == null || interrupted.getAsBoolean()) return TextFillOutcome.REFUSED;
        BooleanSupplier stale = () -> interrupted.getAsBoolean() || lookupActionTarget(nodeId, expectedRevision) == null;
        AccessibilityNodeInfo node = target.cached().node();
        AccessibilityNodeInfo root = target.root();
        try {
            if (!awaitActionFocus(root, expectedPackage, stale, false)) return TextFillOutcome.REFUSED;
        } catch (InterruptedException canceled) {
            Thread.currentThread().interrupt();
            return TextFillOutcome.REFUSED;
        }
        if (!samePreparedField(target.cached(), node) || !nodeBelongsTo(node, expectedPackage)
            || !sameFocusedActionRoot(root, expectedPackage) || stale.getAsBoolean()) {
            return TextFillOutcome.REFUSED;
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        try {
            if (!node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT.getId(), args)) {
                return TextFillOutcome.REFUSED;
            }
            return awaitEditedText(target.cached(), expectedPackage, text, interrupted)
                ? TextFillOutcome.VERIFIED : TextFillOutcome.UNCONFIRMED;
        } catch (InterruptedException canceled) {
            Thread.currentThread().interrupt();
            return TextFillOutcome.UNCONFIRMED;
        } catch (RuntimeException unavailable) {
            return TextFillOutcome.UNCONFIRMED;
        }
    }

    private static boolean samePreparedField(CachedNode captured, AccessibilityNodeInfo node) {
        NamedControlIdentity observed = captured.namedControl();
        return observed != null && observed.setText()
            && observed.equals(namedControlIdentity(node, currentWords(captured, node), true));
    }

    private static ScreenNodeWords currentWords(CachedNode captured, AccessibilityNodeInfo node) {
        var root = captured.root();
        if (!node.equals(captured.node())) return null;
        var window = WindowLabels.read(root, MAX_WINDOW_NODES, node);
        return window == null || !window.nodes.containsKey(node) || window.sensitive(root, false) ? null : window.words(node);
    }

    private boolean awaitEditedText(
        CachedNode captured, String expectedPackage, String text, BooleanSupplier interrupted
    ) throws InterruptedException {
        var node = captured.node();
        var root = captured.root();
        long deadline = SystemClock.elapsedRealtime() + TEXT_READBACK_LIMIT_MS;
        do {
            if (interrupted.getAsBoolean() || !refreshTextField(node, root, expectedPackage)) return false;
            if (matchesEditedText(text, node.getText(), node.isShowingHintText())) {
                var words = currentWords(captured, node);
                var before = captured.namedControl().words();
                return words != null && !words.sensitive() && before.related().equals(words.related())
                    && (before.related().isEmpty() || before.equals(words))
                    && sameFocusedActionRoot(root, expectedPackage) && refreshTextField(node, root, expectedPackage)
                    && matchesEditedText(text, node.getText(), node.isShowingHintText()) && !interrupted.getAsBoolean();
            }
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0) return false;
            Thread.sleep(Math.min(remaining, ACTION_SAMPLE_INTERVAL_MS));
        } while (SystemClock.elapsedRealtime() <= deadline);
        return false;
    }

    private record ActionWindow(AccessibilityNodeInfo root, AccessibilityWindowInfo window) {}

    private boolean awaitActionFocus(AccessibilityNodeInfo root, String expectedPackage, BooleanSupplier interrupted,
        boolean revealingWindow) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + ACTION_FOCUS_LIMIT_MS;
        while (!interrupted.getAsBoolean() && LIVE.get() == this) {
            List<AccessibilityWindowInfo> windows = getWindows();
            AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
            if (primary != null) {
                ActionWindow current = currentActionWindow(expectedPackage, root.getWindowId(), windows, primary);
                if (current == null || !root.equals(current.root())) return false;
                if (current.window().isFocused()) return !interrupted.getAsBoolean();
            } else if (!revealingWindow && (!expectedPackage.equals(activePackage) || isProtectedOrBlocked(windows, null, null))) {
                return false;
            }
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0) return false;
            Thread.sleep(Math.min(remaining, ACTION_SAMPLE_INTERVAL_MS));
        }
        return false;
    }

    private boolean sameFocusedActionRoot(AccessibilityNodeInfo root, String expectedPackage) {
        return focusedActionWindow(root, expectedPackage) != null;
    }

    private ActionWindow focusedActionWindow(AccessibilityNodeInfo root, String expectedPackage) {
        if (LIVE.get() != this) return null;
        List<AccessibilityWindowInfo> windows = getWindows();
        ActionWindow current = currentActionWindow(expectedPackage, root.getWindowId(), windows, findPrimaryAppWindow(windows));
        return current != null && current.window().isFocused() && root.equals(current.root()) ? current : null;
    }

    private ActionWindow currentActionWindow(
        String expectedPackage, int windowId, List<AccessibilityWindowInfo> windows, AccessibilityWindowInfo primary
    ) {
        if (primary == null || primary.getId() != windowId) return null;
        AccessibilityNodeInfo root = primary.getRoot();
        if (root == null || !nodeBelongsTo(root, expectedPackage) || isProtectedOrBlocked(windows, primary, root)) {
            return null;
        }
        return new ActionWindow(root, primary);
    }

    private static boolean intersectsWindow(Rect bounds, AccessibilityWindowInfo window) {
        Rect windowBounds = new Rect();
        window.getBoundsInScreen(windowBounds);
        return !windowBounds.isEmpty() && Rect.intersects(bounds, windowBounds);
    }

    private static boolean refreshTextField(AccessibilityNodeInfo node, AccessibilityNodeInfo root, String expectedPackage) {
        if (!node.refresh() || !node.isVisibleToUser() || !node.isEnabled() || !node.isEditable()
            || node.getWindowId() != root.getWindowId() || !nodeBelongsTo(node, expectedPackage)) {
            return false;
        }
        if (isNodeSensitive(node)) return false;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return !bounds.isEmpty();
    }

    private static boolean nodeBelongsTo(AccessibilityNodeInfo node, String expectedPackage) {
        CharSequence packageName = node.getPackageName();
        return packageName != null && expectedPackage.contentEquals(packageName);
    }

    static boolean matchesEditedText(String requestedText, CharSequence observedText, boolean showingHintText) {
        if (showingHintText) return requestedText.isEmpty();
        return observedText != null && requestedText.contentEquals(observedText);
    }

    /** Outcome of executing a named screen_press or screen_fill control action. */
    public enum NamedControlOutcome {
        APPLIED,
        NOT_FOUND,
        AMBIGUOUS,
        DISABLED,
        PROTECTED,
        UNCONFIRMED,
        UNAVAILABLE
    }

    /** Result of resolving a unique foreground control node by visible label. */
    public static final class ControlMatchResult {
        public final NamedControlOutcome outcome;
        public final String nodeId;

        ControlMatchResult(NamedControlOutcome outcome, String nodeId) {
            this.outcome = outcome;
            this.nodeId = nodeId;
        }
    }

    /** Resolves a unique visible non-sensitive control node matching {@code rawLabel}. */
    public static ControlMatchResult matchControlByLabel(
        List<SerializedNode> nodes,
        String rawLabel,
        boolean requireEditable
    ) {
        String target = normalizeControlLabel(rawLabel);
        if (target.isEmpty() || nodes == null || nodes.isEmpty()) {
            return new ControlMatchResult(NamedControlOutcome.NOT_FOUND, null);
        }
        String eligibleNodeId = null;
        int eligibleCount = 0;
        int ineligibleCount = 0;
        for (SerializedNode node : nodes) {
            if (node == null || node.sensitive || node.nodeId == null || node.nodeId.isEmpty()) {
                continue;
            }
            if (!matchesNodeLabel(node, target, requireEditable)) {
                continue;
            }
            boolean eligible = requireEditable ? node.editable : node.clickable;
            if (eligible) {
                eligibleCount++;
                eligibleNodeId = node.nodeId;
            } else {
                ineligibleCount++;
            }
        }
        if (eligibleCount == 1) {
            return new ControlMatchResult(NamedControlOutcome.APPLIED, eligibleNodeId);
        }
        if (eligibleCount > 1) {
            return new ControlMatchResult(NamedControlOutcome.AMBIGUOUS, null);
        }
        if (ineligibleCount > 0) {
            return new ControlMatchResult(NamedControlOutcome.DISABLED, null);
        }
        return new ControlMatchResult(NamedControlOutcome.NOT_FOUND, null);
    }

    private static boolean matchesNodeLabel(SerializedNode node, String normalizedTarget, boolean requireEditable) {
        if (normalizedTarget.equals(normalizeControlLabel(node.text))) {
            return true;
        }
        if (normalizedTarget.equals(normalizeControlLabel(node.contentDescription))) {
            return true;
        }
        if (requireEditable || (normalizeControlLabel(node.text).isEmpty() && normalizeControlLabel(node.contentDescription).isEmpty())) {
            return normalizedTarget.equals(normalizeControlLabel(node.hintText));
        }
        return false;
    }

    private static String normalizeControlLabel(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(trimmed.length());
        boolean prevSpace = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else {
                sb.append(Character.toLowerCase(c));
                prevSpace = false;
            }
        }
        return sb.toString();
    }

    /** Presses one unique visible clickable control matching {@code label} on a clear foreground screen. */
    public NamedControlOutcome pressControlByLabel(String label) {
        CapturedObservation obs = captureObservation(false, 80);
        if (obs == null || obs.packageName == null || obs.packageName.isEmpty()) {
            return NamedControlOutcome.UNAVAILABLE;
        }
        if (obs.protection != AlphaControlPolicy.ScreenProtection.ScreenClear
            || AlphaControlPolicy.isBlockedObservation(obs.packageName, obs.activityName)) {
            return NamedControlOutcome.PROTECTED;
        }
        ControlMatchResult match = matchControlByLabel(obs.nodes, label, false);
        if (match.nodeId == null) {
            return match.outcome;
        }
        NamedPressOutcome outcome = clickNode(match.nodeId, false, obs.packageName, obs.localRevision, () -> false);
        return switch (outcome) {
            case ACCEPTED -> NamedControlOutcome.APPLIED;
            case REFUSED -> NamedControlOutcome.DISABLED;
            case UNCONFIRMED -> NamedControlOutcome.UNCONFIRMED;
        };
    }

    /** Fills one unique visible editable field matching {@code label} on a clear foreground screen. */
    public NamedControlOutcome fillControlByLabel(String label, String value) {
        if (value == null) {
            return NamedControlOutcome.DISABLED;
        }
        CapturedObservation obs = captureObservation(false, 80);
        if (obs == null || obs.packageName == null || obs.packageName.isEmpty()) {
            return NamedControlOutcome.UNAVAILABLE;
        }
        if (obs.protection != AlphaControlPolicy.ScreenProtection.ScreenClear
            || AlphaControlPolicy.isBlockedObservation(obs.packageName, obs.activityName)) {
            return NamedControlOutcome.PROTECTED;
        }
        ControlMatchResult match = matchControlByLabel(obs.nodes, label, true);
        if (match.nodeId == null) {
            return match.outcome;
        }
        TextFillOutcome outcome = setNodeText(match.nodeId, value, obs.packageName, obs.localRevision, () -> false);
        return switch (outcome) {
            case VERIFIED -> NamedControlOutcome.APPLIED;
            case REFUSED -> NamedControlOutcome.DISABLED;
            case UNCONFIRMED -> NamedControlOutcome.UNCONFIRMED;
        };
    }

    /** Scroll a cached container node or the active viewport along the requested direction. */
    boolean scrollNode(
        String nodeId, String direction, String owner, int windowId, int revision, BooleanSupplier current
    ) {
        int action = ("up".equals(direction) || "left".equals(direction))
            ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
        if (nodeId != null) {
            ActionTarget target = lookupActionTarget(nodeId, revision);
            if (target == null) return false;
            AccessibilityNodeInfo node = target.cached().node();
            return node.refresh() && node.getWindowId() == windowId && nodeBelongsTo(node, owner)
                && !isNodeSensitive(node) && current.getAsBoolean() && node.performAction(action);
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getWindowId() != windowId || !nodeBelongsTo(root, owner)
            || isSelfNode(root) || isNodeSensitive(root)) return false;
        if (root.isScrollable()) {
            if (!current.getAsBoolean()) return false;
            if (root.performAction(action)) return true;
        }
        AccessibilityNodeInfo scrollable = findScrollableDescendant(root, 128);
        return scrollable != null && scrollable.getWindowId() == windowId && nodeBelongsTo(scrollable, owner)
            && current.getAsBoolean() && scrollable.performAction(action);
    }

    private static AccessibilityNodeInfo findScrollableDescendant(AccessibilityNodeInfo root, int maxVisited) {
        List<AccessibilityNodeInfo> stack = new ArrayList<>();
        stack.add(root);
        int visited = 0;
        while (!stack.isEmpty() && visited < maxVisited) {
            AccessibilityNodeInfo current = stack.remove(stack.size() - 1);
            if (current == null) continue;
            visited++;
            if (current != root && current.isVisibleToUser() && current.isScrollable() && !isNodeSensitive(current)) {
                return current;
            }
            int childCount = current.getChildCount();
            for (int c = childCount - 1; c >= 0; c--) {
                AccessibilityNodeInfo child = current.getChild(c);
                if (child != null) stack.add(child);
            }
        }
        return null;
    }

    /** Dispatch a single-stroke tap or long-press gesture at screen coordinates. */
    boolean dispatchPointGesture(float x, float y, long durationMs, BooleanSupplier current) {
        Path path = new Path();
        path.moveTo(x, y);
        return dispatchStroke(path, Math.max(50L, Math.min(2_000L, durationMs)), current);
    }

    /** Dispatch a single-stroke swipe gesture between two screen coordinates. */
    boolean dispatchSwipeGesture(float startX, float startY, float endX, float endY, long durationMs, BooleanSupplier current) {
        Path path = new Path();
        path.moveTo(startX, startY);
        path.lineTo(endX, endY);
        return dispatchStroke(path, Math.max(50L, Math.min(2_000L, durationMs)), current);
    }

    /** Perform an allowlisted global system action. */
    public boolean runGlobalAction(String action) {
        return runGlobalAction(action, () -> interactiveOwner(this) && !isForegroundProtectedOrBlockedForCapture());
    }

    boolean runGlobalAction(String action, BooleanSupplier current) {
        if (!current.getAsBoolean()) return false;
        if ("back".equals(action)) return performGlobalAction(GLOBAL_ACTION_BACK);
        if ("home".equals(action)) return performGlobalAction(GLOBAL_ACTION_HOME);
        if ("recents".equals(action)) return performGlobalAction(GLOBAL_ACTION_RECENTS);
        if ("notifications".equals(action)) return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
        if ("dismiss_shade".equals(action) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
        }
        return false;
    }

    private record CaptureTarget(String owner, int id) {}

    boolean canActOnWindow(String owner, int id, int revision) {
        return revision > 0 && new CaptureTarget(owner, id).equals(captureTarget(false, true)) && localRevision.get() == revision;
    }

    private CaptureTarget captureTarget(boolean wholeDisplay) {
        return captureTarget(wholeDisplay, false);
    }

    private CaptureTarget captureTarget(boolean wholeDisplay, boolean requireFocus) {
        List<AccessibilityWindowInfo> windows = getWindows();
        AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
        if (primary == null || (requireFocus && !primary.isFocused())
            || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && primary.getDisplayId() != Display.DEFAULT_DISPLAY)) {
            return null;
        }
        AccessibilityNodeInfo root = primary.getRoot();
        if (root == null || root.getWindowId() != primary.getId() || isProtectedOrBlocked(windows, primary, root)) return null;
        String owner = nodeText(root.getPackageName());
        if (owner.isBlank() || isOverlayPackage(owner)) return null;
        if (wholeDisplay) {
            for (AccessibilityWindowInfo window : windows) {
                if (window == null) return null;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && window.getDisplayId() != Display.DEFAULT_DISPLAY) continue;
                if (window.getId() != primary.getId() && !isSystemBar(window.getType(), window.getRoot())) return null;
            }
        }
        return new CaptureTarget(owner, primary.getId());
    }

    private static boolean isSystemBar(int type, AccessibilityNodeInfo root) {
        return type == AccessibilityWindowInfo.TYPE_SYSTEM && root != null
            && SYSTEM_UI_PACKAGE.equals(nodeText(root.getPackageName()))
            && ("com.android.systemui:id/status_bar".equals(root.getViewIdResourceName())
                || "com.android.systemui:id/navigation_bar_view".equals(root.getViewIdResourceName()));
    }

    public boolean canCaptureTarget(String owner, int id, boolean wholeDisplay) {
        return new CaptureTarget(owner, id).equals(captureTarget(wholeDisplay));
    }

    /** Captures only the requested foreground window, refusing any broader fallback on a window denial. */
    public ScreenshotCapture captureTier1Screenshot(int maxWidth, int jpegQuality, String owner, int windowId) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return new ScreenshotCapture(null, 0, 0, "SCREENSHOT_API_UNSUPPORTED");
        }
        boolean wholeDisplay = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE;
        CaptureTarget target = captureTarget(wholeDisplay);
        if (target == null) return new ScreenshotCapture(null, 0, 0, "SCREEN_PROTECTED");
        if (!target.equals(new CaptureTarget(owner, windowId))) {
            return new ScreenshotCapture(null, 0, 0, "SCREEN_CHANGED");
        }
        long now = SystemClock.elapsedRealtime();
        if (!AlphaControlPolicy.isScreenshotAllowed(lastScreenshotElapsedMs.get(), now, false)) {
            return new ScreenshotCapture(null, 0, 0, "SCREENSHOT_THROTTLED");
        }
        CompletableFuture<ScreenshotCapture> future = new CompletableFuture<>();
        TakeScreenshotCallback received = new TakeScreenshotCallback() {
            @Override
            public void onSuccess(ScreenshotResult result) {
                lastScreenshotElapsedMs.set(SystemClock.elapsedRealtime());
                Bitmap hardware = null;
                Bitmap soft = null;
                Bitmap scaled = null;
                try {
                    android.hardware.HardwareBuffer buffer = result.getHardwareBuffer();
                    if (buffer == null) {
                        future.complete(new ScreenshotCapture(null, 0, 0, "SCREENSHOT_DECODE_FAILED"));
                        return;
                    }
                    try {
                        hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                    } finally {
                        buffer.close();
                    }
                    if (hardware == null) {
                        future.complete(new ScreenshotCapture(null, 0, 0, "SCREENSHOT_DECODE_FAILED"));
                        return;
                    }
                    soft = hardware.copy(Bitmap.Config.ARGB_8888, false);
                    hardware.recycle();
                    hardware = null;
                    if (soft == null) {
                        future.complete(new ScreenshotCapture(null, 0, 0, "SCREENSHOT_COPY_FAILED"));
                        return;
                    }
                    scaled = scaleBitmap(soft, maxWidth);
                    if (scaled != soft) {
                        soft.recycle();
                        soft = null;
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    if (!scaled.compress(Bitmap.CompressFormat.JPEG, Math.max(40, Math.min(85, jpegQuality)), out) || out.size() == 0) {
                        future.complete(new ScreenshotCapture(null, 0, 0, "SCREENSHOT_ENCODE_FAILED"));
                        return;
                    }
                    int width = scaled.getWidth();
                    int height = scaled.getHeight();
                    future.complete(new ScreenshotCapture(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), width, height, null));
                } catch (RuntimeException failed) {
                    future.complete(new ScreenshotCapture(null, 0, 0, "SCREENSHOT_DECODE_FAILED"));
                } finally {
                    if (scaled != null && !scaled.isRecycled()) scaled.recycle();
                    if (soft != null && !soft.isRecycled()) soft.recycle();
                    if (hardware != null && !hardware.isRecycled()) hardware.recycle();
                }
            }

            @Override
            public void onFailure(int errorCode) {
                if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                    lastScreenshotElapsedMs.set(SystemClock.elapsedRealtime());
                }
                future.complete(new ScreenshotCapture(null, 0, 0, "SCREENSHOT_ERROR_" + errorCode));
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                takeScreenshotOfWindow(target.id(), SCREENSHOT_EXECUTOR, received);
            } else {
                takeScreenshot(Display.DEFAULT_DISPLAY, SCREENSHOT_EXECUTOR, received);
            }
            ScreenshotCapture shot = future.get(3, TimeUnit.SECONDS);
            return shot.errorCode != null || target.equals(captureTarget(wholeDisplay))
                ? shot : new ScreenshotCapture(null, 0, 0, "SCREEN_CHANGED");
        } catch (SecurityException denied) {
            return new ScreenshotCapture(null, 0, 0, "SCREEN_PROTECTED");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new ScreenshotCapture(null, 0, 0, "SCREENSHOT_INTERRUPTED");
        } catch (Exception failed) {
            return new ScreenshotCapture(null, 0, 0, "SCREENSHOT_TIMEOUT");
        }
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    public int clearAskSheetWindow(String underlyingPackage) {
        if (Looper.myLooper() == Looper.getMainLooper() || LIVE.get() != this || !interactiveOwner(this)
            || !AlphaControlPolicy.isValidPackageName(underlyingPackage) || !underlyingPackage.equals(activePackage)) return -1;
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows == null) return -1;
        for (AccessibilityWindowInfo sheet : windows) {
            if (sheet.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !sheet.isFocused()) continue;
            if (sheet.getId() <= 0 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && sheet.getDisplayId() != Display.DEFAULT_DISPLAY) return -1;
            var root = sheet.getRoot();
            if (root == null || root.getWindowId() != sheet.getId() || !SHEET_PACKAGE.equals(nodeText(root.getPackageName()))) return -1;
            var underlay = findPrimaryAppWindow(windows);
            var app = underlay == null ? null : underlay.getRoot();
            if (app == null || !underlyingPackage.equals(nodeText(app.getPackageName()))
                || isProtectedOrBlocked(windows, underlay, app)) return -1;
            return LIVE.get() == this && underlyingPackage.equals(activePackage) ? sheet.getId() : -1;
        }
        return -1;
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    public int clearResidentCalendarWindow(String eventPackage, String surfacePackage, String surfaceActivity) {
        String activity = activeActivity;
        if (Looper.myLooper() == Looper.getMainLooper() || LIVE.get() != this || !interactiveOwner(this)
            || !activePackage.equals(eventPackage) || !AlphaControlPolicy.isValidPackageName(surfacePackage)) return -1;
        var windows = getWindows();
        var primary = findPrimaryAppWindow(windows);
        if (primary == null || primary.getId() <= 0
            || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && primary.getDisplayId() != Display.DEFAULT_DISPLAY) return -1;
        var root = primary.getRoot();
        if (root == null || root.getWindowId() != primary.getId() || !root.isVisibleToUser()
            || !surfacePackage.equals(nodeText(root.getPackageName()))) return -1;
        if (CALENDAR_PACKAGE.equals(surfacePackage)) {
            for (var other : windows) {
                if (other.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && other.getId() != primary.getId()) return -1;
            }
            String inputMethod = CALENDAR_PACKAGE.equals(eventPackage) ? null : android.provider.Settings.Secure.getString(
                getContentResolver(), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            if (!calendarEventCompatible(eventPackage, activity, inputMethod) ||
                !visibleOwnerCalendar(surfacePackage, surfaceActivity, protectedWindow(windows, primary, root, surfacePackage),
                    this::signedOwnerCalendar)) return -1;
        } else {
            String inputMethod = surfacePackage.equals(eventPackage) ? null : android.provider.Settings.Secure.getString(
                getContentResolver(), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            if (!surfaceEventCompatible(surfacePackage, eventPackage, activity, inputMethod)
                || isProtectedOrBlocked(windows, primary, root)) return -1;
            for (var other : windows) {
                if (other.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && other.getId() != primary.getId()
                    && !isSelfOverlayWindow(other)) return -1;
            }
        }
        return LIVE.get() == this && eventPackage.equals(activePackage) && activity.equals(activeActivity)
            && interactiveOwner(this) ? primary.getId() : -1;
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    static boolean calendarEventCompatible(String eventPackage, String activity, String inputMethod) {
        if (CALENDAR_PACKAGE.equals(eventPackage)) return calendarActivity(activity);
        return isDefaultInputMethodEvent(eventPackage, activity, inputMethod);
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    static boolean surfaceEventCompatible(String surfacePackage, String eventPackage, String activity, String inputMethod) {
        if (surfacePackage == null || surfacePackage.isBlank()) return false;
        if (CALENDAR_PACKAGE.equals(surfacePackage)) return calendarEventCompatible(eventPackage, activity, inputMethod);
        if (surfacePackage.equals(eventPackage)) {
            return !isRecentsOrSystemUiActivity(eventPackage, activity) && !AlphaControlPolicy.isBlockedObservation(eventPackage, activity);
        }
        return isDefaultInputMethodEvent(eventPackage, activity, inputMethod);
    }

    private static boolean isDefaultInputMethodEvent(String eventPackage, String activity, String inputMethod) {
        return inputMethod != null && AlphaControlPolicy.isValidPackageName(eventPackage)
            && inputMethod.startsWith(eventPackage + "/") && inputMethod.length() > eventPackage.length() + 1
            && !isRecentsOrSystemUiActivity(eventPackage, activity) && !AlphaControlPolicy.isBlockedObservation(eventPackage, activity);
    }

    private static boolean calendarActivity(String activity) {
        return activity != null && (activity.isEmpty() || activity.equals("ai.alphacompute.nativeapp.calendar.CalendarActivity"));
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    static boolean visibleOwnerCalendar(String pkg, String activity, boolean protectedWindow, BooleanSupplier signedOwner) {
        if (protectedWindow || !CALENDAR_PACKAGE.equals(pkg) || !calendarActivity(activity)) return false;
        try {
            return signedOwner.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean signedOwnerCalendar() {
        UserManager users = getSystemService(UserManager.class);
        return SELF_PACKAGE.equals(getPackageName()) && users != null
            && users.getUserProfiles().equals(List.of(android.os.Process.myUserHandle()))
            && getPackageManager().checkSignatures(SELF_PACKAGE, CALENDAR_PACKAGE) == PackageManager.SIGNATURE_MATCH;
    }

    boolean isForegroundProtectedOrBlockedForCapture() {
        List<AccessibilityWindowInfo> windows = getWindows();
        AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
        return isProtectedOrBlocked(windows, primary, primary != null ? primary.getRoot() : null);
    }

    private boolean isProtectedOrBlocked(
        List<AccessibilityWindowInfo> windows, AccessibilityWindowInfo primary, AccessibilityNodeInfo primaryRoot
    ) {
        if (!interactiveOwner(this)) return true;
        String pkg = activePackage;
        if (primaryRoot != null && primaryRoot.getPackageName() != null && !isSelfNode(primaryRoot)) {
            pkg = primaryRoot.getPackageName().toString();
        }
        if (protectedWindow(windows, primary, primaryRoot, pkg)) return true;
        String activity = pkg.equals(activePackage)
            ? activityOnWindow(pkg, activeActivity, restrictedWindow, primary == null ? -1 : primary.getId()) : "";
        return !pkg.isEmpty() && AlphaControlPolicy.isBlockedObservation(pkg, activity);
    }

    private boolean protectedWindow(List<AccessibilityWindowInfo> windows, AccessibilityWindowInfo primary,
        AccessibilityNodeInfo primaryRoot, String pkg) {
        if (findSystemSecurityOverlayPackage(windows) != null) return true;
        String title = primary != null && primary.getTitle() != null ? primary.getTitle().toString() : "";
        boolean privateTab = AlphaControlPolicy.isPrivateBrowserWindow(pkg, title, activeWindowFlagSecure);
        boolean sensitiveFocused = isSensitiveViewActive(windows, primaryRoot);
        AlphaControlPolicy.ScreenProtection protection = AlphaControlPolicy.classifyUnlockedScreen(
            activeWindowFlagSecure, privateTab, sensitiveFocused
        );
        return protection != AlphaControlPolicy.ScreenProtection.ScreenClear;
    }

    /** Record whether WindowManager reported FLAG_SECURE on the foreground window. */
    public void setActiveWindowFlagSecure(boolean secure) {
        this.activeWindowFlagSecure = secure;
    }

    private ActionTarget lookupActionTarget(String nodeId, int expectedRevision) {
        if (nodeId == null || nodeId.isBlank() || expectedRevision <= 0) return null;
        synchronized (nodeCacheLock) {
            CachedNode cached = expectedRevision == nodeCacheRevision ? liveNodes.get(nodeId) : null;
            return cached != null && nodeCachePrimaryRoot != null && cached.node().getWindowId() == nodeCachePrimaryRoot.getWindowId()
                ? new ActionTarget(cached, nodeCachePrimaryRoot) : null;
        }
    }

    private void recordCapture(
        int revision, AccessibilityNodeInfo primaryRoot, Map<String, CachedNode> nodes, String packageName, int nodeCount
    ) {
        replaceNodeCache(revision, primaryRoot, nodes);
        lastObservedPackage = packageName;
        lastObservedNodes.set(nodeCount);
        lastRetryObserveElapsedMs.set(SystemClock.elapsedRealtime());
    }

    private void replaceNodeCache(int revision, AccessibilityNodeInfo primaryRoot, Map<String, CachedNode> nodes) {
        synchronized (nodeCacheLock) {
            if (revision <= nodeCacheRevision) return;
            nodeCacheRevision = revision;
            nodeCachePrimaryRoot = primaryRoot;
            liveNodes.clear();
            liveNodes.putAll(nodes);
        }
    }

    private boolean dispatchStroke(Path path, long durationMs, BooleanSupplier current) {
        GestureDescription.Builder builder = new GestureDescription.Builder();
        builder.addStroke(new GestureDescription.StrokeDescription(path, 0L, durationMs));
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        if (!current.getAsBoolean()) return false;
        boolean accepted = dispatchGesture(builder.build(), new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                done.complete(true);
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                done.complete(false);
            }
        }, null);
        if (!accepted) return false;
        try {
            return done.get(durationMs + 1_500L, TimeUnit.MILLISECONDS);
        } catch (Exception failed) {
            return false;
        }
    }

    /** Recheck the visible window after connecting or waking without trusting a cached app alone. */
    public void refreshOverlayForeground() {
        notifyOverlayForeground(true);
    }

    private void notifyOverlayForeground(boolean requireWindow) {
        if (LIVE.get() != this || OVERLAY_LISTENER.get() == null || serviceDestroyed.get()) return;
        latestForegroundCheck.set(new ForegroundCheck(activePackage, activeActivity, requireWindow));
        ensureOverlayRunners();
        CoalescingRunner runner;
        synchronized (overlayEnvExecutorLock) {
            runner = overlayForegroundRunner;
        }
        if (runner != null) {
            runner.request();
        }
    }

    private void runOverlayForegroundCheckOffMain() {
        if (serviceDestroyed.get()) return;
        OverlayLifecycleListener overlayListener = OVERLAY_LISTENER.get();
        if (overlayListener == null) return;
        ForegroundCheck check = latestForegroundCheck.get();
        if (check == null) return;
        String pkg = check.packageName();
        String activity = check.activityName();
        try {
            if (!check.requireWindow() && SYSTEM_UI_PACKAGE.equals(pkg) && !systemUiOwnsForeground()) {
                return;
            }
            boolean locked = !interactiveOwner(this);
            List<AccessibilityWindowInfo> windows = getWindows();
            AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
            AccessibilityNodeInfo primaryRoot = primary != null ? primary.getRoot() : null;
            boolean sensitive = isSensitiveViewActive(windows, primaryRoot);
            String securityOverlayPkg = findSystemSecurityOverlayPackage(windows);
            boolean securityOverlay = securityOverlayPkg != null;
            String primaryPkg = (primaryRoot != null && primaryRoot.getPackageName() != null && !isSelfNode(primaryRoot))
                ? primaryRoot.getPackageName().toString()
                : null;
            if (check.requireWindow() && !securityOverlay && (primaryPkg == null || primaryPkg.isBlank())) return;
            ForegroundTarget target = resolveLiveForegroundTarget(securityOverlayPkg, primaryPkg, pkg, activity);
            String effectivePkg = target.packageName;
            String effectiveActivity = activityOnWindow(effectivePkg, target.activityName, restrictedWindow,
                primary == null ? -1 : primary.getId());
            if (activePackage.isEmpty() && !effectivePkg.isEmpty() && !securityOverlay && !SYSTEM_UI_PACKAGE.equals(effectivePkg)) {
                activePackage = effectivePkg;
            }
            boolean privateTab = AlphaControlPolicy.isPrivateBrowserWindow(
                effectivePkg,
                primary != null && primary.getTitle() != null ? primary.getTitle().toString() : "",
                activeWindowFlagSecure
            );
            boolean protectedScreen = locked || activeWindowFlagSecure || privateTab || sensitive || securityOverlay
                || AlphaControlPolicy.isEmergencySurface(effectivePkg, effectiveActivity);
            boolean blockedTarget = !effectivePkg.isEmpty() && AlphaControlPolicy.isBlockedObservation(effectivePkg, effectiveActivity);
            overlayEnvHandler.post(() -> {
                if (serviceDestroyed.get() || LIVE.get() != this || OVERLAY_LISTENER.get() != overlayListener
                    || (!protectedScreen && !blockedTarget && latestForegroundCheck.get() != check)) return;
                overlayListener.onForegroundWindowChanged(effectivePkg, effectiveActivity, protectedScreen, blockedTarget);
            });
            notifyOverlayEnvironment(overlayListener, windows, primaryRoot, effectivePkg, effectiveActivity, true);
        } catch (RuntimeException ignored) {
        }
    }

    private void refreshOverlayEnvironmentIfNeeded(boolean force) {
        if (OVERLAY_LISTENER.get() == null || serviceDestroyed.get()) return;
        long nowMs = SystemClock.elapsedRealtime();
        long lastMs = lastOverlayEnvCheckElapsedMs.get();
        if (!force && lastMs > 0L && (nowMs - lastMs) < OVERLAY_ENV_POLL_INTERVAL_MS) {
            return;
        }
        lastOverlayEnvCheckElapsedMs.set(nowMs);
        if (force) {
            pendingOverlayEnvForce.set(true);
        }
        ensureOverlayRunners();
        CoalescingRunner runner;
        synchronized (overlayEnvExecutorLock) {
            runner = overlayEnvRunner;
        }
        if (runner != null) {
            runner.request();
        }
    }

    private void runOverlayEnvironmentCheckOffMain() {
        if (serviceDestroyed.get()) return;
        OverlayLifecycleListener overlayListener = OVERLAY_LISTENER.get();
        if (overlayListener == null) return;
        boolean force = pendingOverlayEnvForce.getAndSet(false);
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            AccessibilityWindowInfo primary = findPrimaryAppWindow(windows);
            AccessibilityNodeInfo primaryRoot = primary != null ? primary.getRoot() : null;
            String pkg = activePackage;
            if (primaryRoot != null && primaryRoot.getPackageName() != null && !isSelfNode(primaryRoot)) {
                pkg = primaryRoot.getPackageName().toString();
            }
            String securityOverlayPkg = findSystemSecurityOverlayPackage(windows);
            if (securityOverlayPkg != null) {
                pkg = securityOverlayPkg;
            }
            notifyOverlayEnvironment(overlayListener, windows, primaryRoot, pkg, activeActivity, force);
        } catch (RuntimeException ignored) {
        }
    }

    private void notifyOverlayEnvironment(
        OverlayLifecycleListener overlayListener,
        List<AccessibilityWindowInfo> windows,
        AccessibilityNodeInfo primaryRoot,
        String pkg,
        String activity,
        boolean force
    ) {
        DisplayMetrics dm = getResources() != null ? getResources().getDisplayMetrics() : null;
        int screenWidth = dm != null && dm.widthPixels > 0 ? dm.widthPixels : 1080;
        int screenHeight = dm != null && dm.heightPixels > 0 ? dm.heightPixels : 2400;
        float density = dm != null && dm.density > 0f ? dm.density : 2.75f;
        boolean systemOverlayHidden = isRecentsOrSystemOverlayVisible(
            windows,
            primaryRoot,
            pkg,
            activity,
            screenWidth,
            screenHeight
        );
        VolumeRail rail = systemOverlayHidden ? null : findVolumeRail(windows, screenWidth, screenHeight);
        boolean externalImeVisible = isExternalImeWindowVisible(windows);
        BottomControls controls = systemOverlayHidden || externalImeVisible || primaryRoot == null ? null
            : bottomControls(new AccessibilityBottomControlNode(primaryRoot), pkg, screenHeight, density);
        if (!force
            && lastEnvInitialized
            && lastEnvSystemOverlayHidden == systemOverlayHidden
            && java.util.Objects.equals(lastEnvVolumeRail, rail)
            && lastEnvExternalImeVisible == externalImeVisible
            && java.util.Objects.equals(lastEnvBottomControls, controls)) {
            return;
        }
        lastEnvInitialized = true;
        lastEnvSystemOverlayHidden = systemOverlayHidden;
        lastEnvVolumeRail = rail;
        lastEnvExternalImeVisible = externalImeVisible;
        lastEnvBottomControls = controls;
        final boolean finalSystemHidden = systemOverlayHidden;
        final boolean finalImeVisible = externalImeVisible;
        overlayEnvHandler.post(() -> {
            if (serviceDestroyed.get() || LIVE.get() != this || OVERLAY_LISTENER.get() != overlayListener) return;
            overlayListener.onOverlayEnvironmentChanged(finalSystemHidden, finalImeVisible, controls, rail);
        });
    }

    public static boolean isRecentsOrSystemUiActivity(String packageName, String activityName) {
        String pkg = packageName == null ? "" : packageName.trim().toLowerCase(Locale.ROOT);
        String act = activityName == null ? "" : activityName.trim().toLowerCase(Locale.ROOT);
        if (SYSTEM_UI_PACKAGE.equals(pkg)) return true;
        if (!isLauncherPackageName(pkg)) return false;
        if (act.contains("recents")
            || act.contains("overview")
            || act.contains("appswitcher")
            || act.contains("app_switcher")) {
            return true;
        }
        return false;
    }

    public static boolean isLauncherOverviewMarker(String resourceId, String text, String contentDescription) {
        if (resourceId != null && !resourceId.isEmpty()) {
            String id = resourceId.toLowerCase(Locale.ROOT);
            if (id.endsWith(":id/overview_panel")
                || id.endsWith(":id/recents_view")
                || id.endsWith(":id/action_buttons")
                || id.endsWith(":id/action_screenshot")
                || id.endsWith(":id/action_select")
                || id.endsWith(":id/task_view_single")
                || id.endsWith(":id/snapshot")
                || id.endsWith(":id/clear_all")
                || id.endsWith(":id/clear_all_button")) {
                return true;
            }
        }
        if (text != null && "clear all".equalsIgnoreCase(text.trim())) {
            return true;
        }
        if (contentDescription != null && "clear all".equalsIgnoreCase(contentDescription.trim())) {
            return true;
        }
        return false;
    }

    /** Snapshot the SystemUI touch shape without retaining a window, node or mutable Region. */
    public record VolumeRail(boolean left, int availableWidth, List<VolumeRail.Piece> pieces) {
        public record Piece(int x1, int y1, int x2, int y2) {}

        public VolumeRail {
            pieces = List.copyOf(pieces);
        }

        public VolumeRail(boolean left, int availableWidth, int x1, int y1, int x2, int y2) {
            this(left, availableWidth, List.of(new Piece(x1, y1, x2, y2)));
        }

        public VolumeRail withShape(Region shape) {
            var parts = new ArrayList<Piece>();
            var iterator = new RegionIterator(shape);
            Rect box = new Rect();
            while (iterator.next(box)) parts.add(new Piece(box.left, box.top, box.right, box.bottom));
            return new VolumeRail(left, availableWidth, parts);
        }

        public Region localRegion(int x, int y, int width, int height) {
            Region local = new Region();
            for (Piece piece : pieces) {
                local.op(piece.x1() - x, piece.y1() - y, piece.x2() - x, piece.y2() - y, Region.Op.UNION);
            }
            local.op(0, 0, width, height, Region.Op.INTERSECT);
            return local;
        }
    }

    static VolumeRail volumeRail(String pkg, CharSequence title, int left, int top, int right, int bottom,
        int screenWidth, int screenHeight, SystemSheetNode root) {
        if (!SYSTEM_UI_PACKAGE.equals(pkg) || screenWidth <= 0 || screenHeight <= 0
            || left < 0 || right > screenWidth || top < 0 || bottom > screenHeight
            || right <= left || right - left > screenWidth / 3 || bottom - top <= right - left
            || bottom - top < screenHeight / 8 || bottom - top > screenHeight * 3 / 4) return null;
        boolean atLeft = left <= screenWidth / 10;
        if (!atLeft && right < screenWidth - screenWidth / 10) return null;
        if ((title == null || !title.toString().toLowerCase(Locale.ROOT).contains("volume"))
            && !hasVolumeControl(root)) return null;
        return new VolumeRail(atLeft, atLeft ? screenWidth - right : left, left, top, right, bottom);
    }

    private static boolean hasVolumeControl(SystemSheetNode root) {
        if (root == null) return false;
        var queue = new java.util.ArrayDeque<SystemSheetNode>();
        queue.add(root);
        int remaining = MAX_SYSTEM_SHEET_SCAN_NODES;
        while (!queue.isEmpty() && remaining-- > 0) {
            var node = queue.removeFirst();
            String id = node.getViewIdResourceName();
            if (node.isVisibleToUser() && ("com.android.systemui:id/volume_dialog".equals(id)
                || "com.android.systemui:id/volume_row_slider".equals(id))) return true;
            int children = Math.min(node.getChildCount(), remaining - queue.size());
            for (int i = 0; i < children; i++) {
                var child = node.getChild(i);
                if (child != null) queue.addLast(child);
            }
        }
        return false;
    }

    static VolumeRail findVolumeRail(List<AccessibilityWindowInfo> windows, int width, int height) {
        if (windows == null) return null;
        for (var window : windows) {
            if (window == null || window.getType() != AccessibilityWindowInfo.TYPE_SYSTEM
                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && window.getDisplayId() != Display.DEFAULT_DISPLAY)) continue;
            Rect bounds = new Rect();
            window.getBoundsInScreen(bounds);
            if (bounds.width() > width / 3 || bounds.height() <= bounds.width()) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) continue;
            VolumeRail rail = volumeRail(nodeText(root.getPackageName()), window.getTitle(),
                bounds.left, bounds.top, bounds.right, bounds.bottom, width, height, new AccessibilitySystemSheetNode(root));
            if (rail == null) continue;
            if (Build.VERSION.SDK_INT < 33) return rail;
            Region shape = new Region();
            window.getRegionInScreen(shape);
            if (!shape.isEmpty()) return shape.isRect() ? rail : rail.withShape(shape);
        }
        return null;
    }

    public static boolean isSystemUiShadeBounds(Rect bounds, int screenWidth, int screenHeight) {
        if (bounds == null || bounds.isEmpty() || screenHeight <= 0) return false;
        int shadeHeightThreshold = Math.max(240, screenHeight / 3);
        if (bounds.height() < shadeHeightThreshold) return false;
        if (screenWidth > 0 && bounds.width() < screenWidth / 2) return false;
        return true;
    }

    public static boolean isLauncherHomeWorkspaceMarker(String resourceId) {
        if (resourceId == null || resourceId.isEmpty()) return false;
        return resourceId.toLowerCase(Locale.ROOT).endsWith(":id/workspace");
    }

    public static boolean isExplicitRecentsActionMarker(String resourceId, String text, String contentDescription) {
        if (resourceId != null && !resourceId.isEmpty()) {
            String id = resourceId.toLowerCase(Locale.ROOT);
            if (id.endsWith(":id/action_screenshot")
                || id.endsWith(":id/action_select")
                || id.endsWith(":id/task_view_single")
                || id.endsWith(":id/snapshot")
                || id.endsWith(":id/clear_all")
                || id.endsWith(":id/clear_all_button")) {
                return true;
            }
        }
        if (text != null && "clear all".equalsIgnoreCase(text.trim())) {
            return true;
        }
        if (contentDescription != null && "clear all".equalsIgnoreCase(contentDescription.trim())) {
            return true;
        }
        return false;
    }

    public static boolean isOverviewMarkerInViewport(
        String resourceId,
        Rect bounds,
        int screenWidth,
        int screenHeight
    ) {
        if (bounds == null || bounds.isEmpty() || screenHeight <= 0) return false;
        int visibleTop = Math.max(0, bounds.top);
        int visibleBottom = Math.min(screenHeight, bounds.bottom);
        int visibleHeight = visibleBottom - visibleTop;
        if (visibleHeight <= 0) return false;
        if (screenWidth > 0) {
            int visibleLeft = Math.max(0, bounds.left);
            int visibleRight = Math.min(screenWidth, bounds.right);
            if (visibleRight - visibleLeft <= 0) return false;
        }
        if (resourceId != null && !resourceId.isEmpty()) {
            String id = resourceId.toLowerCase(Locale.ROOT);
            if (id.endsWith(":id/overview_panel")
                || id.endsWith(":id/recents_view")
                || id.endsWith(":id/action_buttons")) {
                return visibleHeight >= Math.max(48, screenHeight / 10);
            }
        }
        return true;
    }

    public static boolean isBottomInteractiveBounds(Rect bounds, int screenHeight, float density) {
        if (bounds == null) return false;
        return isBottomInteractiveBounds(bounds.left, bounds.top, bounds.right, bounds.bottom, screenHeight, density);
    }

    static boolean isBottomInteractiveBounds(
        int left,
        int top,
        int right,
        int bottom,
        int screenHeight,
        float density
    ) {
        int width = right - left;
        int height = bottom - top;
        if (width <= 0 || height <= 0 || screenHeight <= 0) return false;
        float d = Float.isFinite(density) && density > 0f ? density : 1f;
        int bottomZoneTop = screenHeight - Math.round(136f * d);
        int maxControlHeight = Math.max(Math.round(112f * d), screenHeight / 3);
        return bottom > bottomZoneTop
            && top < screenHeight
            && height < maxControlHeight;
    }

    private static boolean isLauncherPackageName(String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        String clean = packageName.trim().toLowerCase(Locale.ROOT);
        return clean.equals("ai.alphacompute.launcher")
            || clean.equals("com.android.launcher3")
            || clean.equals("com.android.launcher")
            || clean.equals("com.google.android.apps.nexuslauncher")
            || clean.equals("com.google.android.googlequicksearchbox")
            || clean.endsWith(".launcher")
            || clean.contains("launcher3")
            || clean.contains("nexuslauncher");
    }

    private static boolean isBrowserPackageName(String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        String clean = packageName.trim().toLowerCase(Locale.ROOT);
        return clean.equals("ai.alphacompute.native.browser")
            || clean.equals("ai.alphacompute.browser")
            || clean.endsWith(".browser")
            || clean.startsWith("com.android.chrome")
            || clean.startsWith("com.chrome.")
            || clean.startsWith("org.mozilla.firefox")
            || clean.equals("org.mozilla.fenix")
            || clean.equals("com.brave.browser")
            || clean.equals("com.microsoft.emmx")
            || clean.equals("com.duckduckgo.mobile.android")
            || clean.equals("com.opera.browser")
            || clean.equals("com.vivaldi.browser")
            || clean.equals("com.sec.android.app.sbrowser");
    }

    public static boolean isSystemBottomSheetMarker(String resourceId) {
        if (resourceId == null || resourceId.isEmpty()) return false;
        String id = resourceId.trim().toLowerCase(Locale.ROOT);
        return id.equals("android:id/autofill_save")
            || id.equals("android:id/autofill_save_button_bar")
            || id.equals("android:id/autofill_save_yes")
            || id.equals("android:id/autofill_save_no")
            || id.equals("android:id/autofill_sheet_scroll_view")
            || id.equals("android:id/autofill_dialog_container")
            || id.equals("android:id/autofill_dialog_list")
            || id.equals("android:id/autofill_dialog_yes")
            || id.equals("android:id/autofill_dialog_no")
            || id.equals("android:id/autofill_dialog_picker")
            || id.equals("android:id/resolver_list")
            || id.equals("android:id/chooser_row");
    }

    static boolean isSystemBottomSheetPackage(String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        return ANDROID_SYSTEM_PACKAGE.equals(packageName.trim().toLowerCase(Locale.ROOT));
    }

    /** Android 14+ unbundled Sharesheet and Intent Resolver system packages. */
    public static boolean isIntentResolverPackage(String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        String clean = packageName.trim().toLowerCase(Locale.ROOT);
        return INTENT_RESOLVER_PACKAGE.equals(clean) || GOOGLE_INTENT_RESOLVER_PACKAGE.equals(clean);
    }

    interface SystemSheetNode {
        boolean isVisibleToUser();
        String getViewIdResourceName();
        void fillBoundsInScreen(int[] outLtrb);
        int getChildCount();
        SystemSheetNode getChild(int index);
    }

    private static final class AccessibilitySystemSheetNode implements SystemSheetNode {
        private final AccessibilityNodeInfo delegate;
        private final Rect scratchBounds = new Rect();

        AccessibilitySystemSheetNode(AccessibilityNodeInfo delegate) {
            this.delegate = delegate;
        }

        @Override public boolean isVisibleToUser() {
            return delegate.isVisibleToUser();
        }

        @Override public String getViewIdResourceName() {
            return delegate.getViewIdResourceName();
        }

        @Override public void fillBoundsInScreen(int[] outLtrb) {
            delegate.getBoundsInScreen(scratchBounds);
            outLtrb[0] = scratchBounds.left;
            outLtrb[1] = scratchBounds.top;
            outLtrb[2] = scratchBounds.right;
            outLtrb[3] = scratchBounds.bottom;
        }

        @Override public int getChildCount() {
            return delegate.getChildCount();
        }

        @Override public SystemSheetNode getChild(int index) {
            AccessibilityNodeInfo child = delegate.getChild(index);
            return child == null ? null : new AccessibilitySystemSheetNode(child);
        }
    }

    private static boolean isNodeBoundsVisibleInViewport(int[] ltrb, int screenWidth, int screenHeight) {
        int left = ltrb[0];
        int top = ltrb[1];
        int right = ltrb[2];
        int bottom = ltrb[3];
        if (right <= left || bottom <= top) return false;
        if (screenHeight > 0) {
            int visibleTop = Math.max(0, top);
            int visibleBottom = Math.min(screenHeight, bottom);
            if (visibleBottom <= visibleTop) return false;
        }
        if (screenWidth > 0) {
            int visibleLeft = Math.max(0, left);
            int visibleRight = Math.min(screenWidth, right);
            if (visibleRight <= visibleLeft) return false;
        }
        return true;
    }

    static boolean isSystemBottomSheetWindowActive(
        String packageName,
        SystemSheetNode root,
        int screenWidth,
        int screenHeight
    ) {
        boolean intentResolver = isIntentResolverPackage(packageName);
        if ((!intentResolver && !isSystemBottomSheetPackage(packageName)) || root == null) return false;
        java.util.ArrayDeque<SystemSheetNode> queue = new java.util.ArrayDeque<>();
        queue.addLast(root);
        int visited = 0;
        int[] ltrb = new int[4];
        while (!queue.isEmpty() && visited < MAX_SYSTEM_SHEET_SCAN_NODES) {
            SystemSheetNode current = queue.pollFirst();
            if (current == null) continue;
            visited++;
            if (current.isVisibleToUser()
                && (intentResolver || isSystemBottomSheetMarker(current.getViewIdResourceName()))) {
                current.fillBoundsInScreen(ltrb);
                if (isNodeBoundsVisibleInViewport(ltrb, screenWidth, screenHeight)) {
                    return true;
                }
            }
            int childCount = current.getChildCount();
            for (int c = 0; c < childCount; c++) {
                SystemSheetNode child = current.getChild(c);
                if (child != null) queue.addLast(child);
            }
        }
        return false;
    }

    private static boolean isSystemBottomSheetWindowActive(
        String packageName,
        AccessibilityNodeInfo root,
        int screenWidth,
        int screenHeight
    ) {
        if ((!isIntentResolverPackage(packageName) && !isSystemBottomSheetPackage(packageName)) || root == null) {
            return false;
        }
        return isSystemBottomSheetWindowActive(
            packageName,
            new AccessibilitySystemSheetNode(root),
            screenWidth,
            screenHeight
        );
    }

    private static boolean isRecentsOrSystemOverlayVisible(
        List<AccessibilityWindowInfo> windows,
        AccessibilityNodeInfo primaryRoot,
        String pkg,
        String activity,
        int screenWidth,
        int screenHeight
    ) {
        if (isRecentsOrSystemUiActivity(pkg, activity) || isIntentResolverPackage(pkg)) {
            return true;
        }
        if (windows != null) {
            for (AccessibilityWindowInfo window : windows) {
                if (window == null || shouldSkipWindowRoot(window)) continue;
                AccessibilityNodeInfo root = window.getRoot();
                String wPkg = root != null && root.getPackageName() != null ? root.getPackageName().toString() : "";
                if (isOverlayPackage(wPkg)) continue;
                if (SYSTEM_UI_PACKAGE.equals(wPkg)) {
                    Rect bounds = new Rect();
                    window.getBoundsInScreen(bounds);
                    if (isSystemUiShadeBounds(bounds, screenWidth, screenHeight)) {
                        return true;
                    }
                }
                if (isLauncherPackageName(wPkg) && scanLauncherOverviewActive(root, 96, screenWidth, screenHeight)) {
                    return true;
                }
                if ((Build.VERSION.SDK_INT < Build.VERSION_CODES.R || window.getDisplayId() == Display.DEFAULT_DISPLAY)
                    && isSystemBottomSheetWindowActive(wPkg, root, screenWidth, screenHeight)) {
                    return true;
                }
            }
        }
        if (isLauncherPackageName(pkg) && scanLauncherOverviewActive(primaryRoot, 96, screenWidth, screenHeight)) {
            return true;
        }
        if (isSystemBottomSheetWindowActive(pkg, primaryRoot, screenWidth, screenHeight)) {
            return true;
        }
        return false;
    }

    public static boolean scanLauncherOverviewActive(
        AccessibilityNodeInfo root,
        int maxVisited,
        int screenWidth,
        int screenHeight
    ) {
        if (root == null || maxVisited <= 0) return false;
        java.util.ArrayDeque<AccessibilityNodeInfo> queue = new java.util.ArrayDeque<>();
        queue.addLast(root);
        int visited = 0;
        boolean sawScreenshot = false;
        boolean sawSelect = false;
        boolean sawOverviewContainer = false;
        boolean sawHomeWorkspace = false;
        Rect bounds = new Rect();
        int workspaceHeightThreshold = Math.max(96, screenHeight / 4);
        while (!queue.isEmpty() && visited < maxVisited) {
            AccessibilityNodeInfo current = queue.pollFirst();
            if (current == null) continue;
            visited++;
            if (current.isVisibleToUser()) {
                current.getBoundsInScreen(bounds);
                if (!bounds.isEmpty()) {
                    String resId = current.getViewIdResourceName();
                    String text = current.getText() == null ? null : current.getText().toString();
                    String desc = current.getContentDescription() == null ? null : current.getContentDescription().toString();
                    if (isLauncherHomeWorkspaceMarker(resId)) {
                        int visibleTop = Math.max(0, bounds.top);
                        int visibleBottom = screenHeight > 0 ? Math.min(screenHeight, bounds.bottom) : bounds.bottom;
                        if (visibleBottom - visibleTop >= workspaceHeightThreshold) {
                            sawHomeWorkspace = true;
                        }
                    }
                    if (isLauncherOverviewMarker(resId, text, desc)
                        && isOverviewMarkerInViewport(resId, bounds, screenWidth, screenHeight)) {
                        if (isExplicitRecentsActionMarker(resId, text, desc)) {
                            return true;
                        }
                        sawOverviewContainer = true;
                    }
                    if (isOverviewMarkerInViewport(null, bounds, screenWidth, screenHeight)) {
                        if ("screenshot".equalsIgnoreCase(text == null ? "" : text.trim())
                            || "screenshot".equalsIgnoreCase(desc == null ? "" : desc.trim())) {
                            sawScreenshot = true;
                        }
                        if ("select".equalsIgnoreCase(text == null ? "" : text.trim())
                            || "select".equalsIgnoreCase(desc == null ? "" : desc.trim())) {
                            sawSelect = true;
                        }
                        if (sawScreenshot && sawSelect) {
                            return true;
                        }
                    }
                }
            }
            int childCount = current.getChildCount();
            for (int c = 0; c < childCount; c++) {
                AccessibilityNodeInfo child = current.getChild(c);
                if (child != null) queue.addLast(child);
            }
        }
        return sawOverviewContainer && !sawHomeWorkspace;
    }

    private static boolean isExternalImeWindowVisible(List<AccessibilityWindowInfo> windows) {
        if (windows == null) return false;
        Rect bounds = new Rect();
        for (AccessibilityWindowInfo window : windows) {
            if (window == null) continue;
            if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                window.getBoundsInScreen(bounds);
                if (!bounds.isEmpty() && bounds.height() > 0 && bounds.width() > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    interface BottomControlNode {
        boolean isVisibleToUser();
        boolean isScrollable();
        boolean isClickable();
        boolean isEditable();
        boolean isCheckable();
        boolean isSelected();
        void fillBoundsInScreen(int[] outLtrb);
        int getChildCount();
        BottomControlNode getChild(int index);
    }

    private static final class AccessibilityBottomControlNode implements BottomControlNode {
        private final AccessibilityNodeInfo delegate;
        private final Rect scratchBounds = new Rect();

        AccessibilityBottomControlNode(AccessibilityNodeInfo delegate) {
            this.delegate = delegate;
        }

        @Override public boolean isVisibleToUser() {
            return delegate.isVisibleToUser();
        }

        @Override public boolean isScrollable() {
            return delegate.isScrollable();
        }

        @Override public boolean isClickable() {
            return delegate.isClickable();
        }

        @Override public boolean isEditable() {
            return delegate.isEditable();
        }

        @Override public boolean isCheckable() {
            return delegate.isCheckable();
        }

        @Override public boolean isSelected() {
            return delegate.isSelected();
        }

        @Override public void fillBoundsInScreen(int[] outLtrb) {
            delegate.getBoundsInScreen(scratchBounds);
            outLtrb[0] = scratchBounds.left;
            outLtrb[1] = scratchBounds.top;
            outLtrb[2] = scratchBounds.right;
            outLtrb[3] = scratchBounds.bottom;
        }

        @Override public int getChildCount() {
            return delegate.getChildCount();
        }

        @Override public BottomControlNode getChild(int index) {
            AccessibilityNodeInfo child = delegate.getChild(index);
            return child == null ? null : new AccessibilityBottomControlNode(child);
        }
    }

    /** Distances above the display bottom. Never retain an app's node or its text. */
    public record BottomControls(String owner, int topDepthPx, int bottomDepthPx) {}

    static boolean hasBottomInteractiveControls(BottomControlNode root, String pkg, int height, float density) {
        return bottomControls(root, pkg, height, density) != null;
    }

    static BottomControls bottomControls(BottomControlNode primaryRoot, String pkg, int screenHeight, float density) {
        if (primaryRoot == null || pkg == null || pkg.isBlank() || isLauncherPackageName(pkg) || isBrowserPackageName(pkg)) {
            return null;
        }
        List<BottomControlNode> stack = new ArrayList<>();
        stack.add(primaryRoot);
        int topEdge = screenHeight;
        int bottomEdge = 0;
        int visited = 0;
        int maxVisited = 120;
        int[] ltrb = new int[4];
        while (!stack.isEmpty() && visited < maxVisited) {
            int top = stack.size() - 1;
            BottomControlNode current = stack.remove(top);
            if (current == null) continue;
            visited++;
            if (current.isScrollable()) {
                continue;
            }
            if (current.isVisibleToUser()
                && (current.isClickable() || current.isEditable() || current.isCheckable() || current.isSelected())) {
                current.fillBoundsInScreen(ltrb);
                if (isBottomInteractiveBounds(ltrb[0], ltrb[1], ltrb[2], ltrb[3], screenHeight, density)) {
                    topEdge = Math.min(topEdge, ltrb[1]);
                    bottomEdge = Math.max(bottomEdge, ltrb[3]);
                }
            }
            int childCount = Math.min(current.getChildCount(), maxVisited - visited - stack.size());
            for (int c = childCount - 1; c >= 0; c--) {
                BottomControlNode child = current.getChild(c);
                if (child != null) stack.add(child);
            }
        }
        return bottomEdge <= topEdge ? null : new BottomControls(pkg, screenHeight - topEdge, screenHeight - bottomEdge);
    }

    static boolean isOverlayPackage(String pkg) {
        return SELF_PACKAGE.equals(pkg) || SHEET_PACKAGE.equals(pkg);
    }

    static boolean shouldSkipWindowRoot(int windowType, CharSequence windowTitle) {
        if (windowType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            || windowType == AccessibilityWindowInfo.TYPE_INPUT_METHOD
            || windowType == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER) {
            return true;
        }
        if (windowTitle != null) {
            String title = windowTitle.toString();
            if (title.startsWith("AskAlphaOverlay") || title.contains(SELF_PACKAGE)) {
                return true;
            }
        }
        return false;
    }

    private static boolean shouldSkipWindowRoot(AccessibilityWindowInfo window) {
        if (window == null) return true;
        return shouldSkipWindowRoot(window.getType(), window.getTitle());
    }

    private static boolean isSelfNode(AccessibilityNodeInfo node) {
        if (node == null || node.getPackageName() == null) return false;
        return isOverlayPackage(node.getPackageName().toString());
    }

    private static boolean isSelfOverlayWindow(AccessibilityWindowInfo window) {
        if (window == null) return true;
        if (shouldSkipWindowRoot(window)) return true;
        return isSelfNode(window.getRoot());
    }

    private static AccessibilityWindowInfo findPrimaryAppWindow(List<AccessibilityWindowInfo> windows) {
        if (windows == null) return null;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && window.isActive() && !isSelfOverlayWindow(window)) {
                return window;
            }
        }
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && !isSelfOverlayWindow(window)) {
                return window;
            }
        }
        return null;
    }

    private boolean systemUiOwnsForeground() {
        List<AccessibilityWindowInfo> windows = getWindows();
        if (findSystemSecurityOverlayPackage(windows) != null) return true;
        if (!interactiveOwner(this)) return true;
        if (windows == null) return false;
        for (AccessibilityWindowInfo window : windows) {
            if (shouldSkipWindowRoot(window)) continue;
            if (!window.isFocused() || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && window.getDisplayId() != Display.DEFAULT_DISPLAY) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && SYSTEM_UI_PACKAGE.equals(nodeText(root.getPackageName()))) return true;
        }
        return false;
    }

    private static String findSystemSecurityOverlayPackage(List<AccessibilityWindowInfo> windows) {
        if (windows == null) return null;
        for (AccessibilityWindowInfo window : windows) {
            if (shouldSkipWindowRoot(window)) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || root.getPackageName() == null) continue;
            String pkg = root.getPackageName().toString();
            if (AlphaControlPolicy.isSystemSecurityOverlayPackage(pkg)) {
                return pkg;
            }
        }
        return null;
    }

    record ActivityWindow(String pkg, String activity, int id) {}

    private boolean declaredActivity(String pkg, String cls) {
        try {
            var info = getPackageManager().getActivityInfo(new ComponentName(pkg, cls), 0);
            return info != null && !AlphaControlPolicy.isBlockedTarget(pkg, info.targetActivity);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    /** A widget or a window change cannot establish clearance for an activity-restricted app. */
    static ActivityWindow nextActivityWindow(ActivityWindow previous, int type, String pkg, String cls,
        int window, int changes, BiPredicate<String, String> declared) {
        boolean sameWindow = previous != null && previous.id() == window;
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            return sameWindow && (changes & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0 ? null : previous;
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return previous;
        if (pkg == null || pkg.isBlank()) return sameWindow ? null : previous;
        if (window < 0 || !AlphaControlPolicy.BLOCKED_ACTIVITY_SUBSTRINGS.containsKey(pkg)
            || AlphaControlPolicy.isBlockedObservation(pkg, cls)) return null;
        if (sameWindow && previous.pkg().equals(pkg) && previous.activity().equals(cls)) return previous;
        if (!AlphaControlPolicy.FILES_PACKAGE.equals(pkg) && !declared.test(pkg, cls)) return null;
        return new ActivityWindow(pkg, cls, window);
    }

    static String activityOnWindow(String pkg, String activity, ActivityWindow bound, int window) {
        if (!AlphaControlPolicy.BLOCKED_ACTIVITY_SUBSTRINGS.containsKey(pkg)) return activity;
        return bound != null && bound.id() == window && bound.pkg().equals(pkg) && bound.activity().equals(activity)
            ? activity : "";
    }

    static String resolveNextActivity(
        String previousPackage,
        String nextPackage,
        String currentActivity,
        String eventClass
    ) {
        String prev = previousPackage == null ? "" : previousPackage;
        String next = nextPackage == null ? "" : nextPackage;
        String curr = currentActivity == null ? "" : currentActivity;
        // A widget can arrive before the activity on a package switch. Naming it as
        // the activity would make the first real name look like a second transition.
        if (eventClass == null || eventClass.isEmpty() || isTransientWidgetClass(eventClass)) {
            return next.equals(prev) ? curr : "";
        }
        return eventClass;
    }

    private static boolean isTransientWidgetClass(String className) {
        return className.startsWith("android.widget.")
            || className.startsWith("android.view.")
            || className.endsWith(".DiscoveryBounce")
            || className.contains(".DiscoveryBounce$");
    }

    static boolean shouldRetryEmptyObservation(
        String activePkg,
        String activeAct,
        String lastObsPkg,
        int lastObsNodes,
        long lastRetryMs,
        long nowMs
    ) {
        if (activePkg == null || activePkg.isEmpty()) return false;
        if (AlphaControlPolicy.isBlockedObservation(activePkg, activeAct)) return false;
        boolean needsSnapshot = lastObsNodes <= 0 || !activePkg.equals(lastObsPkg == null ? "" : lastObsPkg);
        if (!needsSnapshot) return false;
        return lastRetryMs <= 0L || (nowMs - lastRetryMs) >= RETRY_OBSERVE_INTERVAL_MS;
    }

    static boolean shouldEmitNode(
        boolean visible,
        boolean includeNonInteractive,
        boolean interactive,
        boolean hasContent,
        boolean ownerPrepared
    ) {
        if (visible) {
            return includeNonInteractive || interactive || hasContent;
        }
        return !ownerPrepared && (interactive || hasContent);
    }

    private static AccessibilityNodeInfo rootOf(AccessibilityNodeInfo node) {
        if (node == null) return null;
        AccessibilityNodeInfo current = node;
        for (int depth = 0; depth < 32; depth++) {
            AccessibilityNodeInfo parent = current.getParent();
            if (parent == null || parent == current) break;
            current = parent;
        }
        return current;
    }

    private static boolean isAllowedRootPackage(AccessibilityNodeInfo root, String expectedPkg, String activity) {
        if (root == null) return false;
        CharSequence rawPkg = root.getPackageName();
        String rootPkg = rawPkg == null ? "" : rawPkg.toString();
        return acceptsRoot(rootPkg, expectedPkg, activity);
    }

    static boolean acceptsRoot(String rootPkg, String expectedPkg, String activity) {
        return rootPkg != null && !rootPkg.isBlank() && rootPkg.equals(expectedPkg) && !isOverlayPackage(rootPkg)
            && !AlphaControlPolicy.isBlockedObservation(rootPkg, activity);
    }

    private boolean isSensitiveViewActive(List<AccessibilityWindowInfo> windows, AccessibilityNodeInfo primaryRoot) {
        AccessibilityNodeInfo inputFocus = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (inputFocus != null && isNodeSensitive(inputFocus)) return true;
        AccessibilityNodeInfo a11yFocus = findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        if (a11yFocus != null && isNodeSensitive(a11yFocus)) return true;
        boolean scannedAnyWindow = false;
        if (windows != null && !windows.isEmpty()) {
            int remaining = MAX_WINDOW_NODES;
            for (AccessibilityWindowInfo window : windows) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || shouldSkipWindowRoot(window)) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) {
                    if (window.isFocused() || inputFocus != null && inputFocus.getWindowId() == window.getId()
                        || a11yFocus != null && a11yFocus.getWindowId() == window.getId()) return true;
                    continue;
                }
                scannedAnyWindow = true;
                int scanned = scanSensitiveNodes(root, remaining, false, inputFocus, a11yFocus);
                if (scanned < 0) return true;
                remaining -= scanned;
            }
        }
        if (scannedAnyWindow) return false;
        if (primaryRoot == null) return inputFocus != null || a11yFocus != null;
        return scanSensitiveNodes(primaryRoot, MAX_WINDOW_NODES, false, inputFocus, a11yFocus) < 0;
    }

    private static boolean clearImageTree(AccessibilityNodeInfo root, AccessibilityWindowInfo window) {
        Rect bounds = new Rect();
        root.getBoundsInScreen(bounds);
        return root.isVisibleToUser() && root.getWindowId() == window.getId() && intersectsWindow(bounds, window)
            && scanSensitiveNodes(root, AlphaControlPolicy.MAX_OBSERVED_NODES * 2, true) >= 0;
    }

    private static int scanSensitiveNodes(AccessibilityNodeInfo root, int maxVisited, boolean forImage,
        AccessibilityNodeInfo... focused) {
        var window = WindowLabels.read(root, maxVisited, null);
        return window == null || window.sensitive(root, forImage, focused) ? -1 : window.nodes.size();
    }

    private static boolean isNodeAccessibilityDataSensitive(AccessibilityNodeInfo node) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && node.isAccessibilityDataSensitive();
    }

    private static boolean isNodeSensitive(AccessibilityNodeInfo node) {
        if (isEditableNode(node)) return fieldWords(node, fieldLabels(node)).sensitive();
        var field = node.getLabelFor();
        return sensitiveMetadata(node, false, screenNodeHint(node, false), nodeText(node.getContentDescription()))
            || field != null && isEditableNode(field)
                && (fieldLabel(field, node) == null || fieldWords(field, fieldLabels(field)).sensitive());
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private static boolean sensitiveMetadata(AccessibilityNodeInfo node, boolean editable, String hint, String description) {
        return AlphaControlPolicy.isSensitiveField(
            node.isPassword(),
            isNodeAccessibilityDataSensitive(node),
            node.getInputType(),
            editable,
            node.getViewIdResourceName(),
            hint,
            description
        );
    }

    private record WindowNode(AccessibilityNodeInfo node, int depth) {}

    private static final class WindowLabels {
        final Map<AccessibilityNodeInfo, WindowNode> nodes = new LinkedHashMap<>();
        final Map<AccessibilityNodeInfo, List<AccessibilityNodeInfo>> labels = new HashMap<>();
        final Map<AccessibilityNodeInfo, AccessibilityNodeInfo> fields = new HashMap<>();
        final Set<AccessibilityNodeInfo> withheld = new HashSet<>();

        static WindowLabels read(AccessibilityNodeInfo root, int limit, AccessibilityNodeInfo target) {
            if (root == null || limit <= 0) return null;
            var service = target == null ? null : LIVE.get();
            boolean refreshPeers = target != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || service == null || !service.clearCachedSubtree(root));
            var window = new WindowLabels();
            var stack = new ArrayList<WindowNode>();
            stack.add(new WindowNode(root, 0));
            while (!stack.isEmpty()) {
                if (Thread.currentThread().isInterrupted()) return null;
                var entry = stack.remove(stack.size() - 1);
                var node = entry.node();
                if (target != null) {
                    if (node.equals(target)) {
                        node = target;
                        entry = new WindowNode(node, entry.depth());
                    }
                    if ((node == root || node == target || refreshPeers) && !node.refresh()) return null;
                }
                if (window.nodes.putIfAbsent(node, entry) != null) return null;
                int count = node.getChildCount();
                if (count > limit - window.nodes.size() - stack.size()) return null;
                for (int i = count - 1; i >= 0; i--) {
                    var child = node.getChild(i);
                    if (child == null || child.getWindowId() != root.getWindowId()) return null;
                    stack.add(new WindowNode(child, entry.depth() + 1));
                }
            }
            int remaining = limit;
            for (var node : window.nodes.keySet()) {
                if (!isEditableNode(node)) continue;
                var captions = fieldLabels(node);
                if (captions.isEmpty()) continue;
                remaining -= captions.size();
                if (remaining < 0) return null;
                for (var caption : captions) {
                    var linked = window.nodes.get(caption);
                    if (linked == null) {
                        window.withheld.add(node);
                        continue;
                    }
                    var label = linked.node();
                    if (isEditableNode(label)) window.withheld.add(label);
                    window.link(node, label);
                    window.labels.computeIfAbsent(node, ignored -> new ArrayList<>()).add(label);
                }
            }
            for (var node : window.nodes.keySet()) {
                if (isEditableNode(node)) continue;
                var reference = node.getLabelFor();
                if (reference == null) continue;
                var linked = window.nodes.get(reference);
                if (linked == null || !isEditableNode(linked.node())) {
                    if (isEditableNode(reference) || window.fields.containsKey(node)) window.withheld.add(node);
                    continue;
                }
                var field = linked.node();
                window.link(field, node);
                var forward = window.labels.putIfAbsent(field, List.of(node));
                if (forward != null && !forward.contains(node)) window.withheld.add(field);
            }
            return window;
        }

        boolean sensitive(AccessibilityNodeInfo root, boolean forImage, AccessibilityNodeInfo... focused) {
            for (var focus : focused) {
                if (focus == null || focus.getWindowId() != root.getWindowId()) continue;
                var entry = nodes.get(focus);
                if (entry == null || words(entry.node()).sensitive()) return true;
            }
            for (var node : nodes.keySet()) {
                if (isNodeAccessibilityDataSensitive(node)) return true;
                if ((forImage || node.equals(root) || node.isFocused() || node.isAccessibilityFocused())
                    && words(node).sensitive()) return true;
            }
            return false;
        }

        private void link(AccessibilityNodeInfo field, AccessibilityNodeInfo caption) {
            var previous = fields.putIfAbsent(caption, field);
            if (previous != null && !previous.equals(field)) {
                withheld.add(previous);
                withheld.add(field);
            }
        }

        private ScreenNodeWords wordsForField(AccessibilityNodeInfo node) {
            var captions = labels.getOrDefault(node, List.of());
            if (withheld.contains(node) || !Collections.disjoint(captions, withheld)) {
                return ScreenNodeWords.withheldField(screenNodeHint(node, true));
            }
            return fieldWords(node, captions);
        }

        ScreenNodeWords words(AccessibilityNodeInfo node) {
            if (isEditableNode(node)) return wordsForField(node);
            var hint = screenNodeHint(node, false);
            var description = nodeText(node.getContentDescription());
            var field = fields.get(node);
            boolean sensitive = withheld.contains(node) || sensitiveMetadata(node, false, hint, description)
                || field != null && wordsForField(field).sensitive();
            return new ScreenNodeWords(nodeText(node.getText()), description, hint, sensitive,
                field == null ? List.of() : List.of(field));
        }
    }

    private static String collectNodes(
        AccessibilityNodeInfo root,
        int windowId,
        boolean includeNonInteractive,
        int limit,
        List<SerializedNode> out,
        Map<String, CachedNode> cache,
        String packageName
    ) {
        return collectNodes(root, windowId, includeNonInteractive, limit, out, cache, packageName, null);
    }

    private static String collectNodes(
        AccessibilityNodeInfo root,
        int windowId,
        boolean includeNonInteractive,
        int limit,
        List<SerializedNode> out,
        Map<String, CachedNode> cache,
        String packageName,
        Rect ownerBounds
    ) {
        var window = WindowLabels.read(root, MAX_WINDOW_NODES, null);
        if (window == null) return null;
        String detectedUrl = null;
        int index = 0;
        boolean owner = ownerBounds != null;
        int skipBelow = Integer.MAX_VALUE;
        for (var entry : window.nodes.values()) {
            if (out.size() >= limit) break;
            if (owner && cache == null && Thread.currentThread().isInterrupted()) return null;
            if (entry.depth() > skipBelow) continue;
            var current = entry.node();
            skipBelow = entry.depth();
            if (current.getWindowId() != windowId || !nodeBelongsTo(current, packageName)) continue;
            boolean editable = isEditableNode(current);
            ScreenNodeWords words = window.words(current);
            boolean sensitive = words.sensitive();
            if (owner && sensitive) continue;
            if (!editable) skipBelow = Integer.MAX_VALUE;
            boolean visible = current.isVisibleToUser();
            String resId = current.getViewIdResourceName();
            String rawText = words.text();
            String rawDesc = words.description();
            String rawHint = words.hint();
            boolean clickable = current.isClickable() || current.isLongClickable();
            boolean scrollable = current.isScrollable();
            boolean interactive = clickable || editable || scrollable;
            boolean hasContent = (rawText != null && !rawText.isBlank()) || (rawDesc != null && !rawDesc.isBlank());
            if (shouldEmitNode(visible, includeNonInteractive, interactive, hasContent, owner)) {
                if (!owner && detectedUrl == null && !editable && !sensitive && nodeBelongsTo(current, packageName)
                    && AlphaControlPolicy.isFirefoxPackage(packageName)) {
                    detectedUrl = extractFirefoxUrl(resId, rawText, rawDesc);
                }
                Rect bounds = new Rect();
                current.getBoundsInScreen(bounds);
                if (!owner || !bounds.isEmpty() && Rect.intersects(bounds, ownerBounds)) {
                    String nodeId = "w" + windowId + "_n" + (index++);
                    boolean cacheable = !sensitive && cache != null;
                    NamedControlIdentity named = cacheable && (!owner || !words.label().isEmpty()) ? namedControlIdentity(current, words, editable) : null;
                    out.add(new SerializedNode(
                        nodeId,
                        simplifyClassName(current.getClassName()),
                        owner ? null : resId,
                        sensitive && rawText != null ? "[REDACTED]" : trimBounded(rawText, 256),
                        sensitive && rawDesc != null ? "[REDACTED]" : trimBounded(rawDesc, 256),
                        sensitive && rawHint != null ? "[REDACTED]" : trimBounded(rawHint, 128),
                        bounds,
                        owner ? named != null && named.click() : clickable,
                        owner ? named != null && named.setText() : editable,
                        scrollable,
                        sensitive
                    ));
                    if (cacheable && (!owner || named != null && (named.click() || named.setText()))) {
                        cache.put(nodeId, new CachedNode(current, named, root));
                    }
                }
            }
        }
        return detectedUrl;
    }

    private record ScreenNodeWords(String text, String description, String hint, boolean sensitive, List<AccessibilityNodeInfo> related) {
        static ScreenNodeWords withheldField(String hint) {
            return new ScreenNodeWords(null, null, hint, true, List.of());
        }

        String label() {
            if (text != null && !text.isBlank()) return text.strip();
            if (description != null && !description.isBlank()) return description.strip();
            return hint == null ? "" : hint.strip();
        }
    }

    private record NamedControlIdentity(
        String packageName, String className, String resourceId, String uniqueId, ScreenNodeWords words, ScreenNodeWords directField, Rect bounds,
        boolean editable, boolean click, boolean longClick, boolean setText
    ) {}

    private static NamedControlIdentity namedControlIdentity(
        AccessibilityNodeInfo node, ScreenNodeWords words, boolean editable
    ) {
        if (words == null || words.sensitive() || !node.isVisibleToUser() || !node.isEnabled()) return null;
        List<AccessibilityNodeInfo.AccessibilityAction> actions = node.getActionList();
        String label = words.label();
        boolean click = !label.isEmpty() && actions.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        boolean longClick = !label.isEmpty() && actions.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
        boolean setText = editable && node.isEditable() && actions.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        if (!click && !longClick && !setText) return null;
        var directField = editable && !words.related().isEmpty() ? fieldWords(node, List.of()) : null;
        if (directField != null && directField.sensitive()) return null;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (bounds.isEmpty()) return null;
        String uniqueId = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ? node.getUniqueId() : null;
        return new NamedControlIdentity(nodeText(node.getPackageName()), nodeText(node.getClassName()),
            node.getViewIdResourceName(), uniqueId, words, directField, bounds, editable, click, longClick, setText);
    }

    private static boolean isEditableNode(AccessibilityNodeInfo node) {
        return node.isEditable() || node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
    }

    /** The placeholder Android exposes for both privacy classification and screen descriptions. */
    private static String screenNodeHint(AccessibilityNodeInfo node, boolean editable) {
        CharSequence hint = node.getHintText();
        return nodeText(editable && hint == null && node.isShowingHintText() ? node.getText() : hint);
    }

    private static ScreenNodeWords fieldWords(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> labels) {
        String hint = screenNodeHint(node, true);
        String description = nodeText(node.getContentDescription());
        if (sensitiveMetadata(node, true, hint, description)) return ScreenNodeWords.withheldField(hint);
        if (labels.isEmpty()) {
            CharSequence value = node.getText();
            boolean empty = node.isShowingHintText() || value != null && value.length() == 0;
            return new ScreenNodeWords(null, empty ? description : null, hint, mirrorsValue(node, hint), List.of());
        }
        StringBuilder name = new StringBuilder();
        for (var label : labels) {
            String part = fieldLabel(node, label);
            if (part == null) return ScreenNodeWords.withheldField(hint);
            if (name.length() > 0) name.append(' ');
            if (name.length() + part.length() > 120) return ScreenNodeWords.withheldField(hint);
            name.append(part);
        }
        String linked = name.toString();
        return AlphaControlPolicy.isSensitiveFieldLabel(linked) || mirrorsValue(node, linked)
            ? ScreenNodeWords.withheldField(hint) : new ScreenNodeWords(null, linked, null, false, List.copyOf(labels));
    }

    private static List<AccessibilityNodeInfo> fieldLabels(AccessibilityNodeInfo node) {
        if (Build.VERSION.SDK_INT >= 36) {
            var labels = node.getLabeledByList();
            if (!labels.isEmpty()) return labels;
        }
        var label = node.getLabeledBy();
        return label == null ? List.of() : List.of(label);
    }

    private static String fieldLabel(AccessibilityNodeInfo field, AccessibilityNodeInfo label) {
        var owner = field.getPackageName();
        if (label == null || owner == null || label.getWindowId() != field.getWindowId()
            || !nodeBelongsTo(label, owner.toString()) || !label.isVisibleToUser() || isEditableNode(label)) return null;
        Rect bounds = new Rect();
        label.getBoundsInScreen(bounds);
        if (bounds.isEmpty()) return null;
        var text = nodeText(label.getText());
        var description = nodeText(label.getContentDescription());
        var hint = screenNodeHint(label, false);
        if (sensitiveMetadata(label, true, hint, description) || mirrorsValue(field, hint)
            || AlphaControlPolicy.isSensitiveFieldLabel(text) || mirrorsValue(field, text)
            || mirrorsValue(field, description)) return null;
        String name = text != null && !text.isBlank() ? text : description;
        return name == null || name.isBlank() ? null : name.strip();
    }

    private static boolean mirrorsValue(AccessibilityNodeInfo field, String words) {
        var value = field.getText();
        if (words == null || field.isShowingHintText() || value == null) return false;
        String draft = value.toString().strip();
        if (draft.isEmpty()) return false;
        String label = words.strip();
        if (label.equals(draft)) return true;
        for (int start = label.indexOf(draft); start >= 0; start = label.indexOf(draft, start + 1)) {
            int end = start + draft.length();
            if (start > 0 && Character.isLetterOrDigit(label.codePointBefore(start))
                || end < label.length() && Character.isLetterOrDigit(label.codePointAt(end))) continue;
            if (draft.codePointCount(0, draft.length()) > 1) return true;
            int left = start;
            while (left > 0 && Character.isWhitespace(label.charAt(left - 1))) left--;
            while (end < label.length() && Character.isWhitespace(label.charAt(end))) end++;
            if (left > 0 && !Character.isLetterOrDigit(label.codePointBefore(left))
                || end < label.length() && !Character.isLetterOrDigit(label.codePointAt(end))) return true;
        }
        return false;
    }

    private static String nodeText(CharSequence text) {
        return text != null ? text.toString() : null;
    }

    private static String extractFirefoxUrl(String resourceId, String text, String desc) {
        if (resourceId == null || !resourceId.endsWith(":id/mozac_browser_toolbar_url_view")) return null;
        String candidate = text != null ? text.trim() : desc != null ? desc.trim() : "";
        if (candidate.isEmpty()) return null;
        if (AlphaControlPolicy.isValidHttpsUrl(candidate)) return candidate;
        if (!candidate.contains(" ") && candidate.contains(".")) {
            String prefixed = "https://" + candidate;
            return AlphaControlPolicy.isValidHttpsUrl(prefixed) ? prefixed : null;
        }
        return null;
    }

    private static String simplifyClassName(CharSequence className) {
        if (className == null || className.length() == 0) return "View";
        String full = className.toString();
        int dot = full.lastIndexOf('.');
        return dot >= 0 && dot + 1 < full.length() ? full.substring(dot + 1) : full;
    }

    private static String trimBounded(String value, int maxLen) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }

    private static Bitmap scaleBitmap(Bitmap source, int maxWidth) {
        int clamped = Math.max(360, Math.min(1440, maxWidth));
        if (source.getWidth() <= clamped || source.getWidth() <= 0) return source;
        float ratio = (float) clamped / (float) source.getWidth();
        int targetHeight = Math.max(1, Math.round(source.getHeight() * ratio));
        return Bitmap.createScaledBitmap(source, clamped, targetHeight, true);
    }
}

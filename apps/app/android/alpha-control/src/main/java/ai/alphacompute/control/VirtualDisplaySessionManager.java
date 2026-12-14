// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
package ai.alphacompute.control;

import android.view.Display;
import android.view.MotionEvent;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Dual-mode execution coordinator managing visible {@link ExecutionMode#FOREGROUND} control sessions
 * (on {@link Display#DEFAULT_DISPLAY}) and headless {@link ExecutionMode#VIRTUAL_DISPLAY} Phone Use
 * sessions (on a trusted AOSP v2 VirtualDisplay), automatically surfacing and pausing to foreground
 * on human takeover triggers (sign-in, payment, permission, protected screen, or ambiguous target).
 */
public final class VirtualDisplaySessionManager {
    /** Where an active external-app control session renders and accepts input. */
    public enum ExecutionMode {
        FOREGROUND,
        VIRTUAL_DISPLAY
    }

    /** Lifecycle state of the managed dual-mode session. */
    public enum SessionState {
        IDLE,
        RUNNING,
        PAUSED_FOR_TAKEOVER,
        STOPPED
    }

    /** Structured reason requiring immediate human takeover. */
    public enum TakeoverReason {
        NONE,
        SIGN_IN,
        PAYMENT,
        PERMISSION,
        AMBIGUOUS_TARGET,
        PROTECTED_SCREEN,
        USER_STOP
    }

    /** Abstract bridge host seam allowing direct wiring to AlphaControlBridgeClient v2 or JVM test fakes. */
    public interface BridgeHost {
        boolean supportsVirtualDisplay();
        boolean supportsPerDisplayInput();
        boolean supportsCaptureDisplay();
        int createVirtualDisplay(String name, int width, int height, int densityDpi);
        boolean releaseVirtualDisplay(int displayId);
        boolean launchPackageOnDisplay(int displayId, String packageName, String activityName);
        byte[] captureDisplayBytes(int displayId, int maxWidth, int jpegQuality);
        boolean injectKeyEventOnDisplay(int displayId, int keyCode, int metaState, int action);
        boolean injectMotionEventOnDisplay(
            int displayId, int action, float x, float y, long downTime, long eventTime
        );
    }

    /** Callback notified whenever a session starts, pauses for takeover, surfaces, or stops. */
    public interface SessionListener {
        void onSessionStateChanged(SessionSnapshot snapshot);
    }

    /** Immutable snapshot of the active dual-mode session. */
    public static final class SessionSnapshot {
        public final int sessionId;
        public final String packageName;
        public final ExecutionMode mode;
        public final int displayId;
        public final SessionState state;
        public final TakeoverReason takeoverReason;
        public final String detail;
        public final boolean fellBackToForeground;
        public final boolean surfacedToForeground;

        public SessionSnapshot(
            int sessionId,
            String packageName,
            ExecutionMode mode,
            int displayId,
            SessionState state,
            TakeoverReason takeoverReason,
            String detail,
            boolean fellBackToForeground,
            boolean surfacedToForeground
        ) {
            this.sessionId = sessionId;
            this.packageName = packageName == null ? "" : packageName;
            this.mode = mode;
            this.displayId = displayId;
            this.state = state;
            this.takeoverReason = takeoverReason;
            this.detail = detail == null ? "" : detail;
            this.fellBackToForeground = fellBackToForeground;
            this.surfacedToForeground = surfacedToForeground;
        }
    }

    /** Result of starting a dual-mode session. */
    public static final class StartResult {
        public final boolean ok;
        public final String refusalCode;
        public final SessionSnapshot snapshot;

        private StartResult(boolean ok, String refusalCode, SessionSnapshot snapshot) {
            this.ok = ok;
            this.refusalCode = refusalCode;
            this.snapshot = snapshot;
        }

        static StartResult started(SessionSnapshot snapshot) {
            return new StartResult(true, null, snapshot);
        }

        static StartResult refused(String refusalCode, SessionSnapshot snapshot) {
            return new StartResult(false, refusalCode, snapshot);
        }
    }

    public static final int DEFAULT_VD_WIDTH = 1080;
    public static final int DEFAULT_VD_HEIGHT = 2400;
    public static final int DEFAULT_VD_DENSITY_DPI = 420;

    private static final String[] SIGN_IN_MARKERS = {
        "sign in", "log in", "login", "password", "passkey", "two-factor", "2fa",
        "verification code", "one-time code", "authenticate", "oauth", "verify identity"
    };
    private static final String[] PAYMENT_MARKERS = {
        "checkout", "pay now", "place order", "confirm purchase", "complete payment",
        "credit card", "debit card", "billing", "cvv", "wire transfer", "send money", "subscribe now"
    };
    private static final String[] PERMISSION_MARKERS = {
        "allow this app", "grant permission", "permission request", "allow access to",
        "install unknown apps", "accessibility permission", "device admin"
    };

    private final BridgeHost bridgeHost;
    private final SessionListener listener;
    private final AtomicInteger nextSessionId = new AtomicInteger(0);
    private final Object lock = new Object();
    private SessionSnapshot current = new SessionSnapshot(
        0, "", ExecutionMode.FOREGROUND, Display.DEFAULT_DISPLAY, SessionState.IDLE, TakeoverReason.NONE, "", false, false
    );

    /** Wrap an {@link AlphaControlBridgeClient} into a {@link BridgeHost}. */
    public static BridgeHost fromClient(AlphaControlBridgeClient client) {
        return new BridgeHost() {
            @Override
            public boolean supportsVirtualDisplay() {
                return client != null && client.supportsVirtualDisplay();
            }

            @Override
            public boolean supportsPerDisplayInput() {
                return client != null && client.supportsPerDisplayInput();
            }

            @Override
            public boolean supportsCaptureDisplay() {
                return client != null && client.supportsCaptureDisplay();
            }

            @Override
            public int createVirtualDisplay(String name, int width, int height, int densityDpi) {
                return client == null ? Display.INVALID_DISPLAY : client.createVirtualDisplay(name, width, height, densityDpi);
            }

            @Override
            public boolean releaseVirtualDisplay(int displayId) {
                return client != null && client.releaseVirtualDisplay(displayId);
            }

            @Override
            public boolean launchPackageOnDisplay(int displayId, String packageName, String activityName) {
                return client != null && client.launchPackageOnDisplay(displayId, packageName, activityName);
            }

            @Override
            public byte[] captureDisplayBytes(int displayId, int maxWidth, int jpegQuality) {
                return client == null ? null : client.captureDisplayBytes(displayId, maxWidth, jpegQuality);
            }

            @Override
            public boolean injectKeyEventOnDisplay(int displayId, int keyCode, int metaState, int action) {
                return client != null && client.injectKeyEventOnDisplay(displayId, keyCode, metaState, action);
            }

            @Override
            public boolean injectMotionEventOnDisplay(
                int displayId, int action, float x, float y, long downTime, long eventTime
            ) {
                return client != null && client.injectMotionEventOnDisplay(displayId, action, x, y, downTime, eventTime);
            }
        };
    }

    /** Create a session manager bound to the supplied bridge host and optional state listener. */
    public VirtualDisplaySessionManager(BridgeHost bridgeHost, SessionListener listener) {
        this.bridgeHost = bridgeHost;
        this.listener = listener;
    }

    /** Return the current immutable session snapshot. */
    public SessionSnapshot currentSnapshot() {
        synchronized (lock) {
            return current;
        }
    }

    /**
     * Start a foreground or background VirtualDisplay control session for an allowed package.
     * Falls back safely to foreground when {@code allowForegroundFallback} is true and Tier-2
     * VirtualDisplay support is unavailable.
     */
    public StartResult startSession(
        String packageName,
        String activityName,
        ExecutionMode requestedMode,
        int width,
        int height,
        int densityDpi,
        boolean allowForegroundFallback
    ) {
        return startSession(packageName, activityName, requestedMode, width, height, densityDpi, allowForegroundFallback, () -> true);
    }

    StartResult startSession(
        String packageName, String activityName, ExecutionMode requestedMode, int width, int height, int densityDpi,
        boolean allowForegroundFallback, BooleanSupplier authorized
    ) {
        String pkg = packageName == null ? "" : packageName.trim();
        String act = activityName == null ? "" : activityName.trim();
        if (!AlphaControlPolicy.isValidPackageName(pkg) || AlphaControlPolicy.isBlockedTarget(pkg, act)) {
            return StartResult.refused("BLOCKED_PACKAGE", currentSnapshot());
        }
        ExecutionMode targetMode = requestedMode == null ? ExecutionMode.FOREGROUND : requestedMode;
        int w = width > 0 ? width : DEFAULT_VD_WIDTH;
        int h = height > 0 ? height : DEFAULT_VD_HEIGHT;
        int dpi = densityDpi > 0 ? densityDpi : DEFAULT_VD_DENSITY_DPI;

        SessionSnapshot updated;
        synchronized (lock) {
            if (!authorized.getAsBoolean()) return StartResult.refused("SCREEN_CHANGED", current);
            int sessionId = nextSessionId.incrementAndGet();
            if (targetMode == ExecutionMode.VIRTUAL_DISPLAY) {
                if (bridgeHost != null && bridgeHost.supportsVirtualDisplay()) {
                    int displayId = bridgeHost.createVirtualDisplay("phone-use-" + sessionId, w, h, dpi);
                    if (displayId <= Display.DEFAULT_DISPLAY) {
                        if (!allowForegroundFallback) {
                            return StartResult.refused("VIRTUAL_DISPLAY_CREATE_FAILED", current);
                        }
                        updated = new SessionSnapshot(
                            sessionId, pkg, ExecutionMode.FOREGROUND, Display.DEFAULT_DISPLAY,
                            SessionState.RUNNING, TakeoverReason.NONE, "fallback_create_failed", true, false
                        );
                    } else {
                        boolean launched = false;
                        try {
                            if (!authorized.getAsBoolean()) return StartResult.refused("SCREEN_CHANGED", current);
                            launched = bridgeHost.launchPackageOnDisplay(displayId, pkg, act);
                        } finally {
                            if (!launched) bridgeHost.releaseVirtualDisplay(displayId);
                        }
                        if (!launched) {
                            if (!allowForegroundFallback) {
                                return StartResult.refused("VIRTUAL_DISPLAY_LAUNCH_FAILED", current);
                            }
                            updated = new SessionSnapshot(
                                sessionId, pkg, ExecutionMode.FOREGROUND, Display.DEFAULT_DISPLAY,
                                SessionState.RUNNING, TakeoverReason.NONE, "fallback_launch_failed", true, false
                            );
                        } else {
                            updated = new SessionSnapshot(
                                sessionId, pkg, ExecutionMode.VIRTUAL_DISPLAY, displayId,
                                SessionState.RUNNING, TakeoverReason.NONE, "", false, false
                            );
                        }
                    }
                } else if (allowForegroundFallback) {
                    updated = new SessionSnapshot(
                        sessionId, pkg, ExecutionMode.FOREGROUND, Display.DEFAULT_DISPLAY,
                        SessionState.RUNNING, TakeoverReason.NONE, "virtual_display_unavailable", true, false
                    );
                } else {
                    return StartResult.refused("VIRTUAL_DISPLAY_UNAVAILABLE", current);
                }
            } else {
                updated = new SessionSnapshot(
                    sessionId, pkg, ExecutionMode.FOREGROUND, Display.DEFAULT_DISPLAY,
                    SessionState.RUNNING, TakeoverReason.NONE, "", false, false
                );
            }
            if (updated.mode == ExecutionMode.FOREGROUND && !authorized.getAsBoolean()) {
                return StartResult.refused("SCREEN_CHANGED", current);
            }
            releaseOwnedVirtualDisplayLocked();
            current = updated;
        }
        notifyListener(updated);
        return StartResult.started(updated);
    }

    /**
     * Evaluate screen state and candidate matches to determine whether human takeover is mandatory.
     */
    public static TakeoverReason detectTakeoverTrigger(
        String packageName,
        String activityName,
        AlphaControlPolicy.ScreenProtection protection,
        List<String> visibleLabels,
        int candidateMatchCount
    ) {
        if (protection != null && protection != AlphaControlPolicy.ScreenProtection.ScreenClear) {
            return TakeoverReason.PROTECTED_SCREEN;
        }
        String pkg = packageName == null ? "" : packageName.trim().toLowerCase(Locale.ROOT);
        String act = activityName == null ? "" : activityName.trim().toLowerCase(Locale.ROOT);
        if (pkg.contains("permissioncontroller") || pkg.contains("packageinstaller") || act.contains("grantpermissions")) {
            return TakeoverReason.PERMISSION;
        }
        if (act.contains("billing") || act.contains("purchase") || act.contains("payment") || act.contains("checkout")) {
            return TakeoverReason.PAYMENT;
        }
        if (act.contains("login") || act.contains("signin") || act.contains("auth") || act.contains("credential")) {
            return TakeoverReason.SIGN_IN;
        }
        if (visibleLabels != null) {
            for (String raw : visibleLabels) {
                if (raw == null) continue;
                String lower = raw.toLowerCase(Locale.ROOT);
                if (containsAny(lower, PERMISSION_MARKERS)) return TakeoverReason.PERMISSION;
                if (containsAny(lower, PAYMENT_MARKERS)) return TakeoverReason.PAYMENT;
                if (containsAny(lower, SIGN_IN_MARKERS)) return TakeoverReason.SIGN_IN;
            }
        }
        if (candidateMatchCount > 1) {
            return TakeoverReason.AMBIGUOUS_TARGET;
        }
        return TakeoverReason.NONE;
    }

    /**
     * Pause the active session for human takeover, automatically surfacing any background
     * VirtualDisplay task onto {@link Display#DEFAULT_DISPLAY} and releasing the virtual display.
     */
    public SessionSnapshot pauseForTakeover(TakeoverReason reason, String detail, String activityName) {
        TakeoverReason resolvedReason = reason == null || reason == TakeoverReason.NONE
            ? TakeoverReason.AMBIGUOUS_TARGET
            : reason;
        SessionSnapshot updated;
        synchronized (lock) {
            boolean surfaced = false;
            int priorDisplayId = current.displayId;
            String pkg = current.packageName;
            if (current.mode == ExecutionMode.VIRTUAL_DISPLAY && priorDisplayId > Display.DEFAULT_DISPLAY) {
                if (bridgeHost != null && !pkg.isEmpty() && !AlphaControlPolicy.isBlockedTarget(pkg, activityName)) {
                    surfaced = bridgeHost.launchPackageOnDisplay(Display.DEFAULT_DISPLAY, pkg, activityName == null ? "" : activityName);
                }
                releaseOwnedVirtualDisplayLocked();
            }
            updated = new SessionSnapshot(
                current.sessionId,
                pkg,
                ExecutionMode.FOREGROUND,
                Display.DEFAULT_DISPLAY,
                SessionState.PAUSED_FOR_TAKEOVER,
                resolvedReason,
                detail == null ? "" : detail,
                current.fellBackToForeground,
                surfaced
            );
            current = updated;
        }
        notifyListener(updated);
        return updated;
    }

    /** Resume foreground execution after the owner completes human takeover. */
    public SessionSnapshot resumeAfterTakeover() {
        SessionSnapshot updated;
        synchronized (lock) {
            if (current.state != SessionState.PAUSED_FOR_TAKEOVER) {
                return current;
            }
            updated = new SessionSnapshot(
                current.sessionId,
                current.packageName,
                ExecutionMode.FOREGROUND,
                Display.DEFAULT_DISPLAY,
                SessionState.RUNNING,
                TakeoverReason.NONE,
                "takeover_resumed",
                current.fellBackToForeground,
                current.surfacedToForeground
            );
            current = updated;
        }
        notifyListener(updated);
        return updated;
    }

    /** Capture the active session's display (DEFAULT_DISPLAY or managed VirtualDisplay). */
    public byte[] captureActiveDisplay(int maxWidth, int jpegQuality) {
        SessionSnapshot snap = currentSnapshot();
        if (snap.state != SessionState.RUNNING || bridgeHost == null || !bridgeHost.supportsCaptureDisplay()) {
            return null;
        }
        return bridgeHost.captureDisplayBytes(snap.displayId, maxWidth, jpegQuality);
    }

    /** Inject an allowlisted key event onto the active session's display. */
    public boolean injectKeyOnActiveDisplay(int keyCode, int metaState, int action) {
        SessionSnapshot snap = currentSnapshot();
        if (snap.state != SessionState.RUNNING || bridgeHost == null) {
            return false;
        }
        if (snap.displayId != Display.DEFAULT_DISPLAY && !bridgeHost.supportsPerDisplayInput()) {
            return false;
        }
        return bridgeHost.injectKeyEventOnDisplay(snap.displayId, keyCode, metaState, action);
    }

    /** Inject a tap gesture onto the active session's display. */
    public boolean injectTapOnActiveDisplay(float x, float y, long downTimeMs) {
        SessionSnapshot snap = currentSnapshot();
        if (snap.state != SessionState.RUNNING || bridgeHost == null) {
            return false;
        }
        if (snap.displayId != Display.DEFAULT_DISPLAY && !bridgeHost.supportsPerDisplayInput()) {
            return false;
        }
        return bridgeHost.injectMotionEventOnDisplay(snap.displayId, MotionEvent.ACTION_DOWN, x, y, downTimeMs, downTimeMs)
            && bridgeHost.injectMotionEventOnDisplay(snap.displayId, MotionEvent.ACTION_UP, x, y, downTimeMs, downTimeMs + 40L);
    }

    /** Stop the active session and idempotently release any owned VirtualDisplay. */
    public SessionSnapshot stopSession(String detail) {
        SessionSnapshot updated;
        synchronized (lock) {
            releaseOwnedVirtualDisplayLocked();
            updated = new SessionSnapshot(
                current.sessionId,
                current.packageName,
                ExecutionMode.FOREGROUND,
                Display.DEFAULT_DISPLAY,
                SessionState.STOPPED,
                TakeoverReason.USER_STOP,
                detail == null ? "stopped" : detail,
                false,
                false
            );
            current = updated;
        }
        notifyListener(updated);
        return updated;
    }

    private void releaseOwnedVirtualDisplayLocked() {
        if (current.mode == ExecutionMode.VIRTUAL_DISPLAY
            && current.displayId > Display.DEFAULT_DISPLAY
            && bridgeHost != null) {
            bridgeHost.releaseVirtualDisplay(current.displayId);
        }
    }

    private void notifyListener(SessionSnapshot snapshot) {
        if (listener != null) {
            listener.onSessionStateChanged(snapshot);
        }
    }

    private static boolean containsAny(String haystack, String[] needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) return true;
        }
        return false;
    }
}

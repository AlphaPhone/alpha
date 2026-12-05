// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
package ai.alphacompute.control;

import android.view.Display;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

/** JUnit tests for dual-mode VirtualDisplay lifecycle, foreground fallback, per-display I/O, and human takeover surfacing. */
public final class VirtualDisplaySessionManagerTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeBridgeHost implements VirtualDisplaySessionManager.BridgeHost {
        boolean supportsVd = true;
        boolean supportsPerDisplayInput = true;
        boolean supportsCapture = true;
        boolean launchSucceeds = true;
        int nextDisplayId = 10;
        final Set<Integer> activeDisplays = new LinkedHashSet<>();
        final List<String> launches = new ArrayList<>();
        final List<Integer> keyDisplays = new ArrayList<>();
        final List<Integer> motionDisplays = new ArrayList<>();
        final List<Integer> captureDisplays = new ArrayList<>();

        @Override
        public boolean supportsVirtualDisplay() {
            return supportsVd;
        }

        @Override
        public boolean supportsPerDisplayInput() {
            return supportsPerDisplayInput;
        }

        @Override
        public boolean supportsCaptureDisplay() {
            return supportsCapture;
        }

        @Override
        public int createVirtualDisplay(String name, int width, int height, int densityDpi) {
            if (!supportsVd) return Display.INVALID_DISPLAY;
            int id = nextDisplayId++;
            activeDisplays.add(id);
            return id;
        }

        @Override
        public boolean releaseVirtualDisplay(int displayId) {
            return activeDisplays.remove(displayId);
        }

        @Override
        public boolean launchPackageOnDisplay(int displayId, String packageName, String activityName) {
            if (!launchSucceeds && displayId != Display.DEFAULT_DISPLAY) return false;
            launches.add(displayId + ":" + packageName + ":" + activityName);
            return true;
        }

        @Override
        public byte[] captureDisplayBytes(int displayId, int maxWidth, int jpegQuality) {
            captureDisplays.add(displayId);
            return new byte[] { 1, 2, 3 };
        }

        @Override
        public boolean injectKeyEventOnDisplay(int displayId, int keyCode, int metaState, int action) {
            keyDisplays.add(displayId);
            return true;
        }

        @Override
        public boolean injectMotionEventOnDisplay(int displayId, int action, float x, float y, long downTime, long eventTime) {
            motionDisplays.add(displayId);
            return true;
        }
    }

    @Test
    public void testVirtualDisplayLifecyclePerDisplayRoutingAndTakeoverSurfacing() {
        FakeBridgeHost host = new FakeBridgeHost();
        List<VirtualDisplaySessionManager.SessionSnapshot> events = new ArrayList<>();
        VirtualDisplaySessionManager manager = new VirtualDisplaySessionManager(host, events::add);

        VirtualDisplaySessionManager.StartResult blocked = manager.startSession(
            "com.android.settings", "", VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY, 1080, 2400, 420, true
        );
        check(!blocked.ok && "BLOCKED_PACKAGE".equals(blocked.refusalCode), "blocked packages refused on virtual display");
        check(host.activeDisplays.isEmpty(), "no virtual display created for blocked package");

        VirtualDisplaySessionManager.StartResult started = manager.startSession(
            "org.mozilla.firefox", ".HomeActivity", VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY, 1080, 2400, 420, true
        );
        check(started.ok, "virtual display session starts cleanly");
        check(started.snapshot.mode == VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY, "mode is VIRTUAL_DISPLAY");
        check(started.snapshot.displayId == 10, "assigned owned virtual display id");
        check(host.activeDisplays.contains(10), "display tracked as active");
        check(host.launches.contains("10:org.mozilla.firefox:.HomeActivity"), "launched target on virtual display");

        check(manager.captureActiveDisplay(720, 70) != null, "captures active virtual display");
        check(manager.injectKeyOnActiveDisplay(KeyEvent.KEYCODE_ENTER, 0, KeyEvent.ACTION_DOWN), "injects key on virtual display");
        check(manager.injectTapOnActiveDisplay(120f, 340f, 1000L), "injects tap on virtual display");
        check(host.captureDisplays.equals(List.of(10)), "capture targeted display 10");
        check(host.keyDisplays.equals(List.of(10)), "key injection targeted display 10");
        check(host.motionDisplays.equals(List.of(10, 10)), "tap down+up targeted display 10");

        VirtualDisplaySessionManager.SessionSnapshot paused = manager.pauseForTakeover(
            VirtualDisplaySessionManager.TakeoverReason.SIGN_IN, "OAuth sign-in required", ".AuthActivity"
        );
        check(paused.state == VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER, "session paused for takeover");
        check(paused.mode == VirtualDisplaySessionManager.ExecutionMode.FOREGROUND, "takeover shifts mode to foreground");
        check(paused.displayId == Display.DEFAULT_DISPLAY, "takeover targets DEFAULT_DISPLAY");
        check(paused.surfacedToForeground, "background app automatically surfaced to foreground");
        check(host.launches.contains("0:org.mozilla.firefox:.AuthActivity"), "foreground launch executed on display 0");
        check(host.activeDisplays.isEmpty(), "virtual display cleanly released upon takeover");

        check(manager.captureActiveDisplay(720, 70) == null, "capture refused while paused for takeover");
        check(!manager.injectTapOnActiveDisplay(10f, 20f, 2000L), "input refused while paused for takeover");

        VirtualDisplaySessionManager.SessionSnapshot stopped = manager.stopSession("owner_stop");
        check(stopped.state == VirtualDisplaySessionManager.SessionState.STOPPED, "stop transitions to STOPPED");
        check(events.size() == 3, "listener notified on start, takeover, and stop");
    }

    @Test
    public void testFallbackAndLaunchFailureCleanup() {
        FakeBridgeHost noVdHost = new FakeBridgeHost();
        noVdHost.supportsVd = false;
        VirtualDisplaySessionManager manager = new VirtualDisplaySessionManager(noVdHost, null);

        VirtualDisplaySessionManager.StartResult strictRefused = manager.startSession(
            "org.mozilla.firefox", "", VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY, 1080, 2400, 420, false
        );
        check(!strictRefused.ok && "VIRTUAL_DISPLAY_UNAVAILABLE".equals(strictRefused.refusalCode), "strict mode refuses when VD unavailable");

        VirtualDisplaySessionManager.StartResult fallbackOk = manager.startSession(
            "org.mozilla.firefox", "", VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY, 1080, 2400, 420, true
        );
        check(fallbackOk.ok && fallbackOk.snapshot.fellBackToForeground, "graceful fallback to foreground succeeds");
        check(fallbackOk.snapshot.mode == VirtualDisplaySessionManager.ExecutionMode.FOREGROUND, "fallback uses FOREGROUND");
        check(fallbackOk.snapshot.displayId == Display.DEFAULT_DISPLAY, "fallback uses DEFAULT_DISPLAY");

        FakeBridgeHost failingLaunchHost = new FakeBridgeHost();
        failingLaunchHost.launchSucceeds = false;
        VirtualDisplaySessionManager leakGuard = new VirtualDisplaySessionManager(failingLaunchHost, null);
        VirtualDisplaySessionManager.StartResult failedLaunch = leakGuard.startSession(
            "org.mozilla.firefox", "", VirtualDisplaySessionManager.ExecutionMode.VIRTUAL_DISPLAY, 1080, 2400, 420, false
        );
        check(!failedLaunch.ok && "VIRTUAL_DISPLAY_LAUNCH_FAILED".equals(failedLaunch.refusalCode), "launch failure refused");
        check(failingLaunchHost.activeDisplays.isEmpty(), "failed virtual display launch must release VD with zero leaks");
    }

    @Test
    public void testTakeoverTriggerClassification() {
        check(
            VirtualDisplaySessionManager.detectTakeoverTrigger(
                "org.mozilla.firefox", ".HomeActivity", AlphaControlPolicy.ScreenProtection.SecureFlag, List.of(), 1
            ) == VirtualDisplaySessionManager.TakeoverReason.PROTECTED_SCREEN,
            "SecureFlag triggers PROTECTED_SCREEN"
        );
        check(
            VirtualDisplaySessionManager.detectTakeoverTrigger(
                "org.mozilla.firefox", ".HomeActivity", AlphaControlPolicy.ScreenProtection.ScreenClear, List.of("Enter verification code"), 1
            ) == VirtualDisplaySessionManager.TakeoverReason.SIGN_IN,
            "2FA prompt triggers SIGN_IN takeover"
        );
        check(
            VirtualDisplaySessionManager.detectTakeoverTrigger(
                "com.example.shop", ".CheckoutActivity", AlphaControlPolicy.ScreenProtection.ScreenClear, List.of("Pay now"), 1
            ) == VirtualDisplaySessionManager.TakeoverReason.PAYMENT,
            "payment screen triggers PAYMENT takeover"
        );
        check(
            VirtualDisplaySessionManager.detectTakeoverTrigger(
                "com.android.permissioncontroller", ".GrantPermissionsActivity", AlphaControlPolicy.ScreenProtection.ScreenClear, List.of(), 1
            ) == VirtualDisplaySessionManager.TakeoverReason.PERMISSION,
            "permission prompt triggers PERMISSION takeover"
        );
        check(
            VirtualDisplaySessionManager.detectTakeoverTrigger(
                "org.mozilla.firefox", ".HomeActivity", AlphaControlPolicy.ScreenProtection.ScreenClear, List.of("Delete", "Delete"), 2
            ) == VirtualDisplaySessionManager.TakeoverReason.AMBIGUOUS_TARGET,
            "multiple candidate matches trigger AMBIGUOUS_TARGET takeover"
        );
        check(
            VirtualDisplaySessionManager.detectTakeoverTrigger(
                "org.mozilla.firefox", ".HomeActivity", AlphaControlPolicy.ScreenProtection.ScreenClear, List.of("Autoplay off"), 1
            ) == VirtualDisplaySessionManager.TakeoverReason.NONE,
            "normal clear screen triggers NONE"
        );
    }

    @Test
    public void testExecutorPauseSessionForTakeoverReleasesDisplayAndPostsTakeoverInterrupt() throws Exception {
        FakeBridgeHost host = new FakeBridgeHost();
        VirtualDisplaySessionManager manager = new VirtualDisplaySessionManager(host, null);
        List<String> postedBodies = new ArrayList<>();
        List<String> postedPaths = new ArrayList<>();
        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> {
                postedPaths.add(method + " " + path);
                postedBodies.add(body == null ? "" : new String(body, java.nio.charset.StandardCharsets.UTF_8));
                return java.util.concurrent.CompletableFuture.completedFuture(
                    new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                );
            },
            null,
            null,
            () -> true,
            0L,
            null,
            manager,
            null
        );

        AlphaUiControlExecutor.StepOutcome created = executor.executeOperation(
            new org.json.JSONObject()
                .put("type", "virtual_display_create")
                .put("packageName", "org.mozilla.firefox")
                .put("allowForegroundFallback", false),
            0,
            "org.mozilla.firefox"
        );
        check("done".equals(created.outcome), "executor created virtual display session");
        check(!host.activeDisplays.isEmpty(), "virtual display active before takeover");

        VirtualDisplaySessionManager.SessionSnapshot paused = executor.pauseSessionForTakeover(
            VirtualDisplaySessionManager.TakeoverReason.PAYMENT,
            "Checkout screen"
        );
        check(paused.state == VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER, "session paused for takeover");
        check(host.activeDisplays.isEmpty(), "virtual display released on takeover");
        check(postedPaths.contains("POST /api/alpha-control/interrupt"), "takeover posted to native interrupt route");
        org.json.JSONObject sent = new org.json.JSONObject(postedBodies.get(postedBodies.size() - 1));
        check("TakeoverPayment".equals(sent.optString("takeoverReason")), "wire takeoverReason matches TakeoverPayment");
        check("org.mozilla.firefox".equals(sent.optString("packageName")), "packageName preserved in takeover report");
    }
}

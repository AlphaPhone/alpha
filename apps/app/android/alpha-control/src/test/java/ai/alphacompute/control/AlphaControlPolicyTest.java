// spec/app/control/index.md, "Story: Enforce formal safety guarantees over external app control"
package ai.alphacompute.control;

import android.text.InputType;
import android.view.Display;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Test;

/** Pure JVM verification tests for AlphaControlPolicy and AlphaUiControlExecutor safety rules. */
public final class AlphaControlPolicyTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    // spec/app/control/index.md, "The agent dispatches one operation at a time only under an active reconciled lease on a clear unblocked screen with no takeover pause, binding the exact live snapshot for every UI operation"
    @Test
    public void steppingAsideCannotRetargetInputOrReviveAnInterruptedLaunch() throws Exception {
        String pkg = "org.mozilla.firefox";
        var executor = new AlphaUiControlExecutor(null, (method, path, body) -> CompletableFuture.completedFuture(
            new AlphaUiControlExecutor.TransportResponse(200, "{\"snapshotId\":9}".getBytes(StandardCharsets.UTF_8))));
        var window = new AtomicInteger(10);
        Runnable replace = () -> {
            int id = window.incrementAndGet();
            var screen = new AlphaAccessibilityService.CapturedObservation(id, pkg, "Browser", null,
                AlphaControlPolicy.ScreenProtection.ScreenClear, 1, id, List.of());
            check(executor.postObservation(null, screen, null, AlphaUiControlExecutor.ObservationBody.TARGET,
                null, () -> true, null) == 9, "the same package returned a new window");
        };
        var ended = new AtomicInteger();
        AlphaUiControlExecutor.setOverlayBridge(new AlphaUiControlExecutor.OverlayBridge() {
            public void onControlStep(String owner, String type, boolean active) {
                if (!active) ended.incrementAndGet();
                else if (!AlphaControlPolicy.requiresSnapshot(type)) executor.onScreenOff();
            }
            public boolean coversScreen() {
                replace.run();
                return false;
            }
            public void onDodgeCoordinates(float x, float y, long durationMs) {
                throw new AssertionError("cannot prepare input on the replacement");
            }
            public java.util.function.BooleanSupplier ambientScreenConsent() { return () -> false; }
        });
        try {
            replace.run();
            var actions = List.of(
                new JSONObject().put("type", "ui_click").put("x", 10).put("y", 20),
                new JSONObject().put("type", "ui_gesture").put("kind", "tap").put("startX", 10).put("startY", 20),
                new JSONObject().put("type", "ui_scroll").put("direction", "down"),
                new JSONObject().put("type", "ui_global_action").put("action", "back"),
                new JSONObject().put("type", "ui_key_event").put("keyCode", "ENTER"),
                new JSONObject().put("type", "app_launch_package").put("packageName", pkg),
                new JSONObject().put("type", "app_open_url").put("url", "https://example.org")
            );
            for (var op : actions) {
                var result = executor.executeOperation(op, 9, pkg);
                check("refused".equals(result.outcome) && "STALE_SNAPSHOT".equals(result.refusalCode),
                    "retired while stepping aside: " + op.getString("type"));
            }
            check(window.get() == 16 && ended.get() == actions.size(), "only UI steps awaited the sheet, all stepped back");
        } finally {
            AlphaUiControlExecutor.setOverlayBridge(null);
        }
    }

    @Test
    public void delayedLockStopsObservationAndControlWhileStillAllowingCleanup() {
        check(!AlphaAccessibilityService.interactiveOwner(null), "missing device state is protected");
        for (String operation : List.of("capture_screen", "app_launch_package", "ui_read_tree", "tap", "profile_apply")) {
            check(!AlphaUiControlExecutor.allowsScreenState(operation, false), "must refuse " + operation);
            check(AlphaUiControlExecutor.allowsScreenState(operation, true), "can check other gates for " + operation);
        }
        check(AlphaUiControlExecutor.allowsScreenState("virtual_display_release", false), "can release");
        check(AlphaUiControlExecutor.allowsScreenState("profile_restore", false), "can restore");
        check(AlphaControlPolicy.isBlockedTarget("com.android.phone", "com.android.phone.EmergencyDialer"), "emergency dialer");
        check(AlphaControlPolicy.isBlockedTarget("com.example.phone", ".emergency.EmergencyInfo"), "OEM emergency info");
        check(AlphaControlPolicy.isSystemSecurityOverlayPackage("com.android.emergency"), "emergency dialog");
        check(!AlphaControlPolicy.isBlockedTarget("com.android.dialer", ".DialtactsActivity"), "ordinary dialer");
    }

    // spec/app/control/index.md, "The agent dispatches one operation at a time only under an active reconciled lease on a clear unblocked screen with no takeover pause, binding the exact live snapshot for every UI operation"
    @Test
    public void ambientReportsKeepTheTargetWithoutPublishingContentOrBlockingLeasedReads() throws Exception {
        var wire = new ArrayList<String>();
        var leasedRead = new AtomicReference<AlphaUiControlExecutor.ObservationAccess>();
        var sharing = new AtomicBoolean();
        var executor = new AlphaUiControlExecutor(null, (method, path, body) -> {
            check("POST".equals(method) && "/api/alpha-control/observe".equals(path), "observation route");
            wire.add(new String(body, StandardCharsets.UTF_8));
            sharing.set(false);
            return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(
                200, "{\"snapshotId\":9}".getBytes(StandardCharsets.UTF_8)));
        }, null, (includeNonInteractive, maxNodes, readback, access) -> {
            leasedRead.set(access);
            return 10;
        }, () -> true, 0L);
        var node = new AlphaAccessibilityService.SerializedNode("secret-id", "Button", null, "secret-text",
            null, null, new android.graphics.Rect(), true, false, false, false);
        var screen = new AlphaAccessibilityService.CapturedObservation(7, "org.mozilla.firefox", "Browser",
            "https://secret.invalid/", AlphaControlPolicy.ScreenProtection.ScreenClear, 2, 4, List.of(node));
        var target = AlphaUiControlExecutor.ObservationBody.TARGET;
        var full = AlphaUiControlExecutor.ObservationBody.SCREEN;
        check(executor.postObservation(null, screen, null, target, null, () -> true, null) == 9, "target acknowledged");
        var sent = new JSONObject(wire.get(0));
        check(screen.packageName.equals(sent.getString("packageName")) && "Browser".equals(sent.getString("activityName"))
            && "ScreenClear".equals(sent.getString("protection")) && sent.getInt("windowCount") == 2, "safety state");
        check(!sent.has("webUri") && sent.getJSONArray("nodes").length() == 0 && !wire.get(0).contains("secret"), "no content");
        var background = executor.executeOperation(new JSONObject().put("type", "ui_read_tree").put("displayId", 3), 9, screen.packageName);
        check("refused".equals(background.outcome) && leasedRead.get() == null, "the phone cannot stand in for a virtual display");
        var outcome = executor.executeOperation(new JSONObject().put("type", "ui_read_tree"), 9, screen.packageName);
        var access = leasedRead.get();
        check("done".equals(outcome.outcome) && access.current().getAsBoolean(), "explicit leased read still uses the fresh target");
        var other = new AlphaAccessibilityService.CapturedObservation(8, "other", "Other", screen.webUri,
            AlphaControlPolicy.ScreenProtection.ScreenClear, 2, 4, List.of(node));
        var replaced = new AlphaAccessibilityService.CapturedObservation(9, screen.packageName, "Other", screen.webUri,
            AlphaControlPolicy.ScreenProtection.ScreenClear, 2, 5, List.of(node));
        check(executor.postLeasedTree(null, other, access, () -> true) == 0, "changed app refused");
        check(executor.postLeasedTree(null, replaced, access, () -> true) == 0, "changed window refused");
        for (String next : List.of("AnotherActivity", "")) {
            var swapped = new AlphaAccessibilityService.CapturedObservation(10, screen.packageName, next, screen.webUri,
                AlphaControlPolicy.ScreenProtection.ScreenClear, 2, screen.primaryWindowId, List.of(node));
            check(executor.postLeasedTree(null, swapped, access, () -> true) == 0 && wire.size() == 1,
                "a changed or missing activity cannot inherit a lease in the same window");
        }
        check(executor.postLeasedTree(null, screen, access, () -> false) == 0 && wire.size() == 1,
            "no content sent after leaving the window");
        check(executor.postObservation(null, screen, null, full, null, () -> false, null) == 0 && wire.size() == 1,
            "revocation during capture cancels the post");
        check(executor.postLeasedTree(null, screen, access, () -> true) == 9, "permitted screen");
        var allowed = new JSONObject(wire.get(1));
        check(screen.webUri.equals(allowed.getString("webUri"))
            && node.text.equals(allowed.getJSONArray("nodes").getJSONObject(0).getString("text")), "permitted details");
        sharing.set(true);
        check(executor.postObservation(null, screen, null, full, null, sharing::get, null) == 0 && wire.size() == 3,
            "revocation during transmission rejects the late acknowledgment");
        check(executor.postLeasedTree(null, screen, access, () -> true) == 0 && wire.size() == 3,
            "a different acknowledgment retires the queued read even when the window is unchanged");
        executor.executeOperation(new JSONObject().put("type", "ui_read_tree"), 9, screen.packageName);
        var protectedView = new AlphaAccessibilityService.CapturedObservation(10, screen.packageName, "Browser", screen.webUri,
            AlphaControlPolicy.ScreenProtection.SensitiveView, 2, 4, List.of(node));
        check(executor.postLeasedTree(null, protectedView, leasedRead.get(), () -> false) == 0 && wire.size() == 4,
            "protection reconciled without a successful read");
        check("SensitiveView".equals(new JSONObject(wire.get(3)).getString("protection")) && !wire.get(3).contains("secret"),
            "only protection information is sent");
        check(executor.postObservation(null, screen, null, AlphaUiControlExecutor.ObservationBody.PRIVATE_READBACK, null, () -> true, null) == 9,
            "a filled field is read back without its content");
        executor.executeOperation(new JSONObject().put("type", "ui_read_tree"), 9, screen.packageName);
        check(executor.postLeasedTree(null, other, leasedRead.get(), () -> true) == 0
            && executor.postLeasedTree(null, replaced, leasedRead.get(), () -> true) == 0, "another window is still refused after a fill");
        check(executor.postLeasedTree(null, screen, leasedRead.get(), () -> true) == 9 && wire.get(5).contains("secret-text"),
            "the next leased read works right after a fill");
    }

    @Test
    public void captureCannotFollowAnAppSwitchOrWindowReplacement() {
        var clear = new AlphaAccessibilityService.CapturedObservation(3, "reader", "Book", null,
            AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 4, List.of());
        var locked = new AlphaAccessibilityService.CapturedObservation(4, "reader", "Book", null,
            AlphaControlPolicy.ScreenProtection.ScreenLocked, 1, 4, List.of());
        check(AlphaUiControlExecutor.matchesCaptureWindow(clear, "reader", 4), "same window can publish");
        check(!AlphaUiControlExecutor.matchesCaptureWindow(clear, "other", 4), "changed package");
        check(!AlphaUiControlExecutor.matchesCaptureWindow(clear, "reader", 5), "same app changed windows");
        check(!AlphaUiControlExecutor.matchesCaptureWindow(locked, "reader", 4), "locked before publish");
    }

    @Test
    public void filesWindowNeedsFreshActivityEvidenceAfterDriveOrAnUnknownState() {
        String pkg = "ai.alphacompute.native.files";
        String files = "ai.alphacompute.nativeapp.files.FilesActivity";
        String drive = "ai.alphacompute.nativeapp.files.drive.DriveActivity";
        int state = android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
        int windows = android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED;
        check(!AlphaControlPolicy.isBlockedTarget(pkg, null), "package discovery stays available");
        check(AlphaControlPolicy.isBlockedObservation(pkg, null), "a missing activity is not Files");
        var bound = AlphaAccessibilityService.nextActivityWindow(null, state, pkg, files, 42, 0, (p, a) -> false);
        check(bound != null && bound.id() == 42, "Files named the window");
        check(AlphaAccessibilityService.nextActivityWindow(bound, windows, null, null, 55, 0, (p, a) -> false) == bound, "overlay churn");
        check(AlphaAccessibilityService.nextActivityWindow(bound, state, null, null, 42, 0, (p, a) -> false) == null, "owner disappeared");
        check(files.equals(AlphaAccessibilityService.activityOnWindow(pkg, files, bound, 42)), "current Files");
        check(AlphaAccessibilityService.activityOnWindow(pkg, files, bound, 43).isEmpty(), "different window");
        check(AlphaAccessibilityService.nextActivityWindow(bound, windows, "", "", 42,
            android.view.accessibility.AccessibilityEvent.WINDOWS_CHANGE_REMOVED, (p, a) -> false) == null, "removed window");
        for (String next : List.of("", "android.view.View", drive, "other.Unknown")) {
            var retired = AlphaAccessibilityService.nextActivityWindow(bound, state, pkg, next, 42, 0, (p, a) -> true);
            check(retired == null, "same-window change revokes Files identity");
            String cached = AlphaAccessibilityService.resolveNextActivity(pkg, pkg, files, next);
            String actual = AlphaAccessibilityService.activityOnWindow(pkg, cached, retired, 42);
            check(AlphaControlPolicy.isBlockedObservation(pkg, actual), "unconfirmed or secure Files activity");
            check("BLOCKED_PACKAGE".equals(AlphaUiControlExecutor.checkLiveForegroundForOp(
                "ui_read_tree", Display.DEFAULT_DISPLAY, pkg, pkg, actual, false)), "tree denied");
            var sample = new AlphaAccessibilityService.CapturedObservation(1, pkg, actual, null,
                AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 42, List.of());
            check(!AlphaUiControlExecutor.matchesCaptureWindow(sample, pkg, 42), "unconfirmed screenshot refused");
        }
    }

    // spec/app/control/index.md, "No operation is ever active over a blocked package, and snapshot-bound operations only run over an allowed foreground app"
    @Test
    public void restrictedAppsNeedTheirOwnCurrentActivityAfterAProtectedWindow() {
        int state = android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
        for (String pkg : List.of("com.android.vending", "com.google.android.gms")) {
            String browse = pkg + ".BrowseActivity";
            String blocked = pkg + ".AuthActivity";
            check(!AlphaControlPolicy.isBlockedTarget(pkg, null), "package discovery");
            var visit = AlphaAccessibilityService.nextActivityWindow(null, state, pkg, browse, 42, 0, (p, a) -> true);
            check(browse.equals(AlphaAccessibilityService.activityOnWindow(pkg, browse, visit, 42)), "declared activity");
            check(AlphaAccessibilityService.activityOnWindow(pkg, browse, visit, 43).isEmpty(), "new window");
            check(AlphaAccessibilityService.activityOnWindow(pkg, blocked, visit, 42).isEmpty(), "changed activity");
            check(AlphaAccessibilityService.activityOnWindow(AlphaControlPolicy.FILES_PACKAGE,
                AlphaControlPolicy.FILES_ACTIVITY, visit, 42).isEmpty(), "changed package");
            check(AlphaAccessibilityService.nextActivityWindow(visit, state, pkg, pkg + ".Panel", 42, 0,
                (p, a) -> false) == null, "undeclared class");
            for (String cls : List.of("", "android.view.View", "android.app.Dialog", blocked)) {
                var retired = AlphaAccessibilityService.nextActivityWindow(visit, state, pkg, cls, 42, 0, (p, a) -> true);
                check(retired == null, "identity withdrawn");
                String actual = AlphaAccessibilityService.activityOnWindow(pkg, browse, retired, 42);
                check("BLOCKED_PACKAGE".equals(AlphaUiControlExecutor.checkLiveForegroundForOp(
                    "ui_click", Display.DEFAULT_DISPLAY, pkg, pkg, actual, false)), "no cached activity after protection");
                check(!AlphaUiControlExecutor.matchesCaptureWindow(new AlphaAccessibilityService.CapturedObservation(
                    2, pkg, actual, null, AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 42, List.of()), pkg, 42),
                    "no capture without activity evidence");
            }
        }
    }

    /** Verify blocked packages, Play Store billing activities, HTTPS URLs, screen protection, and keycode allowlists. */
    @Test
    public void testPolicyRules() {
        check(AlphaControlPolicy.isBlockedTarget("com.android.permissioncontroller", null), "permissioncontroller must be blocked");
        check(AlphaControlPolicy.isBlockedTarget("com.android.packageinstaller", null), "packageinstaller must be blocked");
        check(AlphaControlPolicy.isBlockedTarget("com.android.settings", null), "settings must be blocked");
        check(AlphaControlPolicy.isBlockedTarget("ai.alphacompute.native.files", "ai.alphacompute.nativeapp.files.drive.DriveActivity"), "Drive must be blocked before sign-in");
        check(AlphaControlPolicy.isBlockedTarget("ai.alphacompute.native.files", ".drive.driveactivity"), "short Drive name");
        check(!AlphaControlPolicy.isBlockedTarget("ai.alphacompute.native.files", "ai.alphacompute.nativeapp.files.FilesActivity"), "Files has independent permission checks");
        for (String target : List.of("ai.alphacompute.native.assistant", "ai.alphacompute.native.calendar", "ai.alphacompute.os.overlay", "ai.alphacompute.os.settings")) {
            check(AlphaControlPolicy.isBlockedTarget(target, null), target + " must be blocked");
        }
        check(AlphaControlPolicy.isBlockedTarget("proton.android.pass", null), "password managers must be blocked");
        check(AlphaControlPolicy.isBlockedTarget("ai.alphacompute.alphaphone", null), "Alpha approval host must be blocked");
        check(AlphaControlPolicy.isBlockedTarget("ai.alphacompute.wallet", null), "Alpha wallet must be blocked");
        check(AlphaControlPolicy.isBlockedTarget("ai.alphacompute.calendar", null), "Alpha apps that reach approvals must be blocked");
        check(AlphaControlPolicy.isBlockedTarget("ai.alphacompute.workflows", null), "Alpha apps that reach approvals must be blocked");
        check(!AlphaControlPolicy.isBlockedTarget("ai.alphacompute.notes", null), "Alpha apps without approvals allowed");
        check(AlphaControlPolicy.isBlockedTarget("com.android.vending", "com.google.android.finsky.billing.PurchaseActivity"), "Play billing must be blocked");
        check(!AlphaControlPolicy.isBlockedTarget("com.android.vending", "com.google.android.finsky.activities.MainActivity"), "Play browse allowed");
        check(!AlphaControlPolicy.isBlockedTarget("org.mozilla.firefox", "org.mozilla.fenix.HomeActivity"), "Firefox allowed");

        check(AlphaControlPolicy.isValidHttpsUrl("https://example.org/docs"), "HTTPS URL allowed");
        check(!AlphaControlPolicy.isValidHttpsUrl("http://example.org"), "HTTP URL refused");
        check(!AlphaControlPolicy.isValidHttpsUrl("javascript:alert(1)"), "javascript scheme refused");
        check(!AlphaControlPolicy.isValidHttpsUrl("https://user:pass@example.org"), "userinfo URL refused");

        check(AlphaControlPolicy.isFirefoxPackage("org.mozilla.firefox"), "Firefox detected");
        check(AlphaControlPolicy.isPrivateBrowserWindow("org.mozilla.firefox", "Private Browsing", false), "Firefox private title detected");
        check(AlphaControlPolicy.isPrivateBrowserWindow("org.mozilla.firefox", "Firefox", true), "Firefox FLAG_SECURE private detected");

        check(
            AlphaControlPolicy.classifyScreenProtection(true, false, true, false, false, false)
                == AlphaControlPolicy.ScreenProtection.ScreenLocked,
            "keyguard lock must classify ScreenLocked"
        );
        check(
            AlphaControlPolicy.classifyScreenProtection(false, false, true, true, false, false)
                == AlphaControlPolicy.ScreenProtection.SecureFlag,
            "FLAG_SECURE must classify SecureFlag"
        );
        check(
            AlphaControlPolicy.classifyScreenProtection(false, false, true, false, true, false)
                == AlphaControlPolicy.ScreenProtection.PrivateTab,
            "private tab must classify PrivateTab"
        );
        check(
            AlphaControlPolicy.classifyScreenProtection(false, false, true, false, false, true)
                == AlphaControlPolicy.ScreenProtection.SensitiveView,
            "sensitive focused input must classify SensitiveView"
        );
        check(
            AlphaControlPolicy.classifyScreenProtection(false, false, true, false, false, false)
                == AlphaControlPolicy.ScreenProtection.ScreenClear,
            "clear unlocked screen must classify ScreenClear"
        );
        check(
            "".equals(AlphaAccessibilityService.resolveNextActivity("com.android.vending", "org.mozilla.firefox", "PurchaseActivity", null)),
            "package transition without class name must clear stale activeActivity"
        );
        String clock = "com.google.android.deskclock";
        String activity = AlphaAccessibilityService.resolveNextActivity(
            "com.android.vending", clock, "PurchaseActivity", "android.widget.FrameLayout"
        );
        check(activity.isEmpty(), "a widget in the new package cannot name the activity or inherit the old one");
        activity = AlphaAccessibilityService.resolveNextActivity(clock, clock, activity, "android.view.View");
        check(activity.isEmpty(), "a second widget must keep the activity unknown");
        activity = AlphaAccessibilityService.resolveNextActivity(clock, clock, activity, "com.android.deskclock.DeskClock");
        check("com.android.deskclock.DeskClock".equals(activity), "the first concrete activity supplies the missing name");
        check(
            "HomeActivity".equals(AlphaAccessibilityService.resolveNextActivity("org.mozilla.firefox", "org.mozilla.firefox", "HomeActivity", null)),
            "same-package event without class name preserves activeActivity"
        );
        check(
            "SettingsActivity".equals(AlphaAccessibilityService.resolveNextActivity("org.mozilla.firefox", "com.android.settings", "HomeActivity", "SettingsActivity")),
            "explicit class name updates activeActivity"
        );
        check(
            AlphaAccessibilityService.shouldEmitNode(false, false, true, false, false),
            "interactive descendants must emit even if visibility lags during window transition"
        );
        check(
            AlphaAccessibilityService.shouldEmitNode(false, false, false, true, false),
            "text descendants must emit even if visibility lags during window transition"
        );
        check(
            !AlphaAccessibilityService.shouldEmitNode(false, true, false, false, false),
            "invisible empty containers must not emit noise while remaining traversable"
        );
        check(
            !AlphaAccessibilityService.shouldEmitNode(false, false, true, true, true)
                && AlphaAccessibilityService.shouldEmitNode(true, false, true, true, true),
            "a prepared owner screen publishes its visible labeled controls only"
        );
        check(
            AlphaAccessibilityService.shouldRetryEmptyObservation("com.android.chrome", "FirstRunActivity", "com.android.chrome", 0, 1_000L, 1_450L),
            "empty observation for AllowedApp must retry after 400ms"
        );
        check(
            !AlphaAccessibilityService.shouldRetryEmptyObservation("com.android.chrome", "FirstRunActivity", "com.android.chrome", 0, 1_000L, 1_200L),
            "empty observation retry must stay rate-limited under 400ms"
        );
        check(
            !AlphaAccessibilityService.shouldRetryEmptyObservation("com.android.chrome", "FirstRunActivity", "com.android.chrome", 8, 1_000L, 2_000L),
            "populated observation for current package must not retry"
        );
        check(
            AlphaAccessibilityService.shouldRetryEmptyObservation("com.android.chrome", "FirstRunActivity", "com.google.android.apps.nexuslauncher", 12, 1_000L, 1_500L),
            "stale package observation must retry once activePackage switches to AllowedApp"
        );
        check(
            !AlphaAccessibilityService.shouldRetryEmptyObservation("com.android.settings", "Settings", "com.android.settings", 0, 1_000L, 2_000L),
            "blocked packages must not trigger content-change retry captures"
        );

        check(!AlphaControlPolicy.isScreenshotAllowed(1_000L, 1_500L, false), "Tier-1 screenshot must throttle under 1100ms");
        check(AlphaControlPolicy.isScreenshotAllowed(1_000L, 2_200L, false), "Tier-1 screenshot allowed after 1100ms");
        check(AlphaControlPolicy.isScreenshotAllowed(1_000L, 1_050L, true), "Tier-2 screenshot unthrottled");

        check(AlphaControlPolicy.resolveAllowlistedKeyCode("ENTER") > 0, "ENTER allowlisted");
        check(AlphaControlPolicy.resolveAllowlistedKeyCode("POWER") < 0, "POWER refused");
        check(!AlphaControlPolicy.requiresSnapshot("app_open_url"), "app_open_url needs no prior snapshot");
        check(AlphaControlPolicy.requiresSnapshot("ui_click"), "ui_click requires live snapshot");

        check(AlphaAccessibilityService.matchesEditedText("hello", "hello", false), "exact field readback confirms the write");
        check(!AlphaAccessibilityService.matchesEditedText("hello", "stale", false), "mismatched readback does not confirm the write");
        check(!AlphaAccessibilityService.matchesEditedText("hello", "hello", true), "a matching hint is not the edited value");
        check(AlphaAccessibilityService.matchesEditedText("", "Enter a name", true), "a displayed hint confirms the field was cleared");
        check(AlphaAccessibilityService.matchesEditedText("", "", false), "literal empty text confirms the field was cleared");
        check(!AlphaAccessibilityService.matchesEditedText("", null, false), "an unreadable field does not confirm the clear");

        check(AlphaUiControlExecutor.shouldRefreshPostActuation("ui_click"), "ui_click triggers post-actuation observation");
        check(!AlphaUiControlExecutor.shouldRefreshPostActuation("ui_set_text"), "a general observation cannot confirm a text entry");
        check(AlphaUiControlExecutor.shouldRefreshPostActuation("app_open_url"), "app_open_url triggers post-actuation observation");
        check(AlphaUiControlExecutor.shouldRefreshPostActuation("app_launch_package"), "app_launch_package triggers post-actuation observation");
        check(!AlphaUiControlExecutor.shouldRefreshPostActuation("ui_read_tree"), "ui_read_tree already observes and skips duplicate refresh");
        check(!AlphaUiControlExecutor.shouldRefreshPostActuation("ui_capture_screen"), "ui_capture_screen already observes and skips duplicate refresh");
        check(!AlphaUiControlExecutor.shouldRefreshPostActuation("app_functions_discover"), "app_functions_discover skips UI refresh");
    }

    /** Verify executor refuses blocked packages, stale snapshots, and non-privileged key injection cleanly. */
    @Test
    public void testExecutorRefusals() throws Exception {
        List<String> postedPaths = new ArrayList<>();
        AlphaUiControlExecutor.NativeAgentTransport transport = (method, path, body) -> {
            postedPaths.add(method + " " + path);
            if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                String json = "{\"op\":{\"opId\":7,\"boundSnapId\":1,\"expectedPackage\":\"org.mozilla.firefox\",\"op\":{\"type\":\"ui_click\",\"snapshotId\":1,\"expectedPackage\":\"org.mozilla.firefox\",\"nodeId\":\"n1\"}}}";
                return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, json.getBytes(StandardCharsets.UTF_8)));
            }
            return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8)));
        };
        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(null, transport);
        check(executor.currentTier() == AlphaControlPolicy.ControlTier.TierNone, "disconnected service is TierNone");

        AlphaUiControlExecutor.StepOutcome blocked = executor.executeOperation(
            new JSONObject().put("type", "app_launch_package").put("packageName", "com.android.settings"),
            0,
            "com.android.settings"
        );
        check("refused".equals(blocked.outcome) && "BLOCKED_PACKAGE".equals(blocked.refusalCode), "blocked package refused");

        AlphaUiControlExecutor.StepOutcome stale = executor.executeOperation(
            new JSONObject().put("type", "ui_click").put("snapshotId", 1).put("expectedPackage", "org.mozilla.firefox").put("nodeId", "n1"),
            1,
            "org.mozilla.firefox"
        );
        check("refused".equals(stale.outcome) && "STALE_SNAPSHOT".equals(stale.refusalCode), "stale snapshot refused");

        AlphaUiControlExecutor.StepOutcome openUrlUnleased = executor.executeOperation(
            new JSONObject().put("type", "app_open_url").put("url", "https://example.org"),
            0,
            ""
        );
        check("refused".equals(openUrlUnleased.outcome) && "BLOCKED_PACKAGE".equals(openUrlUnleased.refusalCode), "open_url without leased package refused");

        AlphaUiControlExecutor.StepOutcome openUrlMismatch = executor.executeOperation(
            new JSONObject().put("type", "app_open_url").put("url", "https://example.org").put("packageName", "com.android.chrome"),
            0,
            "org.mozilla.firefox"
        );
        check("refused".equals(openUrlMismatch.outcome) && "PACKAGE_MISMATCH".equals(openUrlMismatch.refusalCode), "open_url mismatched package refused");

        AlphaUiControlExecutor.StepOutcome openUrlDefaultedNoContext = executor.executeOperation(
            new JSONObject().put("type", "app_open_url").put("url", "https://example.org"),
            0,
            "org.mozilla.firefox"
        );
        check("refused".equals(openUrlDefaultedNoContext.outcome) && "CONTEXT_UNAVAILABLE".equals(openUrlDefaultedNoContext.refusalCode), "open_url defaults targetPkg to expectedPackage");

        executor.pollOnce();
        check(postedPaths.contains("GET /api/alpha-control/next"), "executor polled next route");
        check(postedPaths.contains("POST /api/alpha-control/receipt"), "executor posted refusal receipt");
    }

    /** Verify runtime exceptions always emit a refused receipt, opIds never execute twice, and worker shuts down cleanly. */
    @Test
    public void testExecutorExceptionReceiptDeduplicationAndLifecycle() throws Exception {
        List<JSONObject> receipts = new ArrayList<>();
        AtomicInteger receiptAttempts = new AtomicInteger(0);
        AtomicInteger execCount = new AtomicInteger(0);

        AlphaUiControlExecutor.NativeAgentTransport retryTransport = (method, path, body) -> {
            if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                String json = "{\"op\":{\"opId\":99,\"boundSnapId\":0,\"expectedPackage\":\"org.mozilla.firefox\",\"op\":{\"type\":\"app_open_url\",\"url\":\"https://example.org\"}}}";
                return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, json.getBytes(StandardCharsets.UTF_8)));
            }
            if ("POST".equals(method) && "/api/alpha-control/receipt".equals(path)) {
                int attempt = receiptAttempts.incrementAndGet();
                try {
                    receipts.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                } catch (Exception failed) {
                    throw new RuntimeException(failed);
                }
                int status = attempt == 1 ? 503 : 200;
                return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(status, "{}".getBytes(StandardCharsets.UTF_8)));
            }
            return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8)));
        };

        AlphaUiControlExecutor dedupExecutor = new AlphaUiControlExecutor(null, retryTransport, (op, snapId, expectedPkg) -> {
            execCount.incrementAndGet();
            return new AlphaUiControlExecutor.StepOutcome("done", null, null);
        });
        dedupExecutor.pollOnce();
        dedupExecutor.pollOnce();
        check(execCount.get() == 1, "transient receipt failure must not execute the same opId twice");
        check(receipts.size() == 2, "second poll must retry posting the cached receipt");
        check(receipts.get(0).getInt("opId") == 99 && "done".equals(receipts.get(0).getString("outcome")), "first receipt carries opId and outcome");
        check(receipts.get(1).getInt("opId") == 99 && "done".equals(receipts.get(1).getString("outcome")), "retried receipt matches cached outcome");

        List<JSONObject> errorReceipts = new ArrayList<>();
        AlphaUiControlExecutor.NativeAgentTransport crashTransport = (method, path, body) -> {
            if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                String json = "{\"op\":{\"opId\":100,\"boundSnapId\":0,\"expectedPackage\":\"org.mozilla.firefox\",\"op\":{\"type\":\"app_launch_package\",\"packageName\":\"org.mozilla.firefox\"}}}";
                return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, json.getBytes(StandardCharsets.UTF_8)));
            }
            if ("POST".equals(method) && "/api/alpha-control/receipt".equals(path)) {
                try {
                    errorReceipts.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                } catch (Exception failed) {
                    throw new RuntimeException(failed);
                }
            }
            return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8)));
        };

        AlphaUiControlExecutor crashExecutor = new AlphaUiControlExecutor(null, crashTransport, (op, snapId, expectedPkg) -> {
            throw new SecurityException("denied");
        });
        crashExecutor.pollOnce();
        check(errorReceipts.size() == 1, "uncaught RuntimeException must still emit a refused receipt");
        check("refused".equals(errorReceipts.get(0).getString("outcome")), "exception receipt outcome must be refused");
        check("SECURITY_EXCEPTION".equals(errorReceipts.get(0).getString("refusalCode")), "SecurityException maps to SECURITY_EXCEPTION refusalCode");

        List<JSONObject> genericErrorReceipts = new ArrayList<>();
        AlphaUiControlExecutor.NativeAgentTransport genericCrashTransport = (method, path, body) -> {
            if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                String json = "{\"op\":{\"opId\":101,\"boundSnapId\":0,\"expectedPackage\":\"org.mozilla.firefox\",\"op\":{\"type\":\"app_launch_package\",\"packageName\":\"org.mozilla.firefox\"}}}";
                return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, json.getBytes(StandardCharsets.UTF_8)));
            }
            if ("POST".equals(method) && "/api/alpha-control/receipt".equals(path)) {
                try {
                    genericErrorReceipts.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                } catch (Exception failed) {
                    throw new RuntimeException(failed);
                }
            }
            return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8)));
        };
        AlphaUiControlExecutor genericCrashExecutor = new AlphaUiControlExecutor(null, genericCrashTransport, (op, snapId, expectedPkg) -> {
            throw new IllegalStateException("boom");
        });
        genericCrashExecutor.pollOnce();
        check(genericErrorReceipts.size() == 1, "generic RuntimeException emits refused receipt");
        check("EXECUTION_FAILED".equals(genericErrorReceipts.get(0).getString("refusalCode")), "generic RuntimeException maps to EXECUTION_FAILED");

        dedupExecutor.start();
        dedupExecutor.stop();
        dedupExecutor.pollOnce();
        check(execCount.get() == 2, "stopping executor clears opId dedup cache for a fresh session");
        dedupExecutor.start();
        dedupExecutor.shutdown();
    }

    /** Verify startup observation push, post-actuation snapshot receipts, and non-blocking interrupt dispatch. */
    @Test
    public void testStartupPushPostActuationSnapshotAndDedicatedInterruptWorker() throws Exception {
        CountDownLatch startupObserved = new CountDownLatch(1);
        CountDownLatch withdrawn = new CountDownLatch(1);
        AlphaUiControlExecutor startupExecutor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> CompletableFuture.completedFuture(
                new AlphaUiControlExecutor.TransportResponse(200, "{\"op\":null}".getBytes(StandardCharsets.UTF_8))
            ),
            (op, snapId, expectedPkg) -> new AlphaUiControlExecutor.StepOutcome("done", null, null),
            (includeNonInteractive, maxNodes, readback, share) -> {
                check(!share.current().getAsBoolean(), "startup without a sharing decision sends only safety state");
                if (startupObserved.getCount() == 0) withdrawn.countDown();
                startupObserved.countDown();
                return 1;
            },
            () -> true,
            0L
        );
        try {
            startupExecutor.start();
            check(startupObserved.await(2, TimeUnit.SECONDS), "start() must immediately push an observation when accessibility is already live");
            startupExecutor.withdrawScreenContent();
            check(withdrawn.await(2, TimeUnit.SECONDS), "withdrawal replaces a previous screen without waiting for a new event");
        } finally {
            startupExecutor.stop();
        }

        List<JSONObject> postSnapReceipts = new ArrayList<>();
        List<AlphaUiControlExecutor.Readback> readbacks = new ArrayList<>();
        AtomicInteger pushCount = new AtomicInteger(0);
        AtomicInteger nextSnap = new AtomicInteger(10);
        AlphaUiControlExecutor.NativeAgentTransport clickTransport = (method, path, body) -> {
            if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                String json = "{\"op\":{\"opId\":201,\"boundSnapId\":10,\"expectedPackage\":\"org.mozilla.firefox\",\"op\":{\"type\":\"ui_click\",\"snapshotId\":10,\"expectedPackage\":\"org.mozilla.firefox\",\"x\":120,\"y\":240}}}";
                return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, json.getBytes(StandardCharsets.UTF_8)));
            }
            if ("POST".equals(method) && "/api/alpha-control/receipt".equals(path)) {
                try {
                    postSnapReceipts.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                } catch (Exception failed) {
                    throw new RuntimeException(failed);
                }
            }
            return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8)));
        };
        AlphaUiControlExecutor postSnapExecutor = new AlphaUiControlExecutor(
            null,
            clickTransport,
            (op, snapId, expectedPkg) -> new AlphaUiControlExecutor.StepOutcome("done", null, null),
            (includeNonInteractive, maxNodes, readback, share) -> {
                pushCount.incrementAndGet();
                readbacks.add(readback);
                return nextSnap.incrementAndGet();
            },
            () -> true,
            0L
        );
        postSnapExecutor.pollOnce();
        check(pushCount.get() == 1, "completed coordinate click must trigger one post-actuation observation");
        check(readbacks.size() == 1 && readbacks.get(0) != null && readbacks.get(0).opId() == 201,
            "the post-actuation observation reads back op 201, so the agent completes it on that screen even in another app");
        check(postSnapReceipts.isEmpty(), "an operation completed by its readback posts no second receipt");

        List<JSONObject> refusedReceipts = new ArrayList<>();
        AtomicInteger refusedPushCount = new AtomicInteger(0);
        AlphaUiControlExecutor refusedExecutor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> {
                if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                    String json = "{\"op\":{\"opId\":202,\"boundSnapId\":10,\"expectedPackage\":\"org.mozilla.firefox\",\"op\":{\"type\":\"ui_click\",\"snapshotId\":10,\"expectedPackage\":\"org.mozilla.firefox\",\"nodeId\":\"w1_n0\"}}}";
                    return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, json.getBytes(StandardCharsets.UTF_8)));
                }
                if ("POST".equals(method) && "/api/alpha-control/receipt".equals(path)) {
                    try {
                        refusedReceipts.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                    } catch (Exception failed) {
                        throw new RuntimeException(failed);
                    }
                }
                return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8)));
            },
            (op, snapId, expectedPkg) -> new AlphaUiControlExecutor.StepOutcome("refused", "NODE_CLICK_FAILED", null),
            (includeNonInteractive, maxNodes, readback, share) -> {
                refusedPushCount.incrementAndGet();
                return 99;
            },
            () -> true,
            0L
        );
        refusedExecutor.pollOnce();
        check(refusedPushCount.get() == 0, "refused ui_click must not run post-actuation observation");
        check(refusedReceipts.size() == 1 && !refusedReceipts.get(0).has("postSnapshotId"), "refused receipt omits postSnapshotId");

        List<JSONObject> targetReceipts = new ArrayList<>();
        AtomicInteger targetDispatches = new AtomicInteger();
        AtomicInteger offeredTargetId = new AtomicInteger(301);
        AlphaUiControlExecutor targetExecutor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> {
                try {
                    if ("/api/alpha-control/next".equals(path)) {
                        boolean text = offeredTargetId.get() <= 302;
                        JSONObject operation = new JSONObject()
                            .put("type", text ? "ui_set_text" : "ui_click").put("nodeId", "w1_n4");
                        if (text) operation.put("text", "private fixture input");
                        JSONObject next = new JSONObject().put("opId", offeredTargetId.get())
                            .put("boundSnapId", 10).put("expectedPackage", "org.mozilla.firefox").put("op", operation);
                        byte[] envelope = new JSONObject().put("op", next).toString().getBytes(StandardCharsets.UTF_8);
                        return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, envelope));
                    }
                    if ("/api/alpha-control/receipt".equals(path)) {
                        targetReceipts.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                    }
                    return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, null));
                } catch (Exception failed) {
                    throw new IllegalStateException(failed);
                }
            },
            (op, snapId, expectedPkg) -> {
                targetDispatches.incrementAndGet();
                return switch (offeredTargetId.get()) {
                    case 302 -> new AlphaUiControlExecutor.StepOutcome(
                        "done", null, null, 12, AlphaUiControlExecutor.ReadbackEvidence.TEXT_VERIFIED
                    );
                    case 304 -> new AlphaUiControlExecutor.StepOutcome(
                        "done", null, null, 14, AlphaUiControlExecutor.ReadbackEvidence.NAMED_PRESS_ACCEPTED
                    );
                    default -> new AlphaUiControlExecutor.StepOutcome("done", null, null, 11);
                };
            },
            (includeNonInteractive, maxNodes, readback, share) -> {
                throw new AssertionError("a named target must not fall back to an unrelated screen observation");
            },
            () -> true,
            0L
        );
        targetExecutor.pollOnce();
        targetExecutor.pollOnce();
        offeredTargetId.incrementAndGet();
        targetExecutor.pollOnce();
        offeredTargetId.incrementAndGet();
        targetExecutor.pollOnce();
        offeredTargetId.incrementAndGet();
        targetExecutor.pollOnce();
        check(targetDispatches.get() == 4, "each named action runs only once even if its receipt is requested again");
        check(targetReceipts.size() == 5, "all named operations and the repeated receipt get an answer");
        check("TEXT_FILL_UNCONFIRMED".equals(targetReceipts.get(0).getString("refusalCode"))
            && !targetReceipts.get(0).has("postSnapshotId") && !targetReceipts.get(0).has("textVerified"),
            "a newer observation alone cannot report a successful fill");
        check(targetReceipts.get(0).toString().equals(targetReceipts.get(1).toString()), "repeated offers resend the same outcome");
        JSONObject verifiedFill = targetReceipts.get(2);
        check(verifiedFill.length() == 4 && verifiedFill.getInt("opId") == 302
            && "done".equals(verifiedFill.getString("outcome")) && verifiedFill.getInt("postSnapshotId") == 12
            && verifiedFill.getBoolean("textVerified"), "only operation, outcome, snapshot, and exact readback attestation are sent");
        check("NAMED_PRESS_UNCONFIRMED".equals(targetReceipts.get(3).getString("refusalCode"))
            && !targetReceipts.get(3).has("postSnapshotId") && !targetReceipts.get(3).has("pressAccepted"),
            "a newer observation alone cannot report a successful named press");
        JSONObject acceptedPress = targetReceipts.get(4);
        check(acceptedPress.length() == 4 && acceptedPress.getInt("opId") == 304
            && "done".equals(acceptedPress.getString("outcome")) && acceptedPress.getInt("postSnapshotId") == 14
            && acceptedPress.getBoolean("pressAccepted"), "named press reports Android acceptance and current screen");

        CountDownLatch workerBlocked = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch interruptPosted = new CountDownLatch(1);
        CountDownLatch locked = new CountDownLatch(1);
        AlphaUiControlExecutor interruptExecutor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> {
                if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                    workerBlocked.countDown();
                    return CompletableFuture.supplyAsync(() -> {
                        try {
                            releaseWorker.await(3, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        return new AlphaUiControlExecutor.TransportResponse(200, "{\"op\":null}".getBytes(StandardCharsets.UTF_8));
                    });
                }
                if ("POST".equals(method) && "/api/alpha-control/interrupt".equals(path)) {
                    interruptPosted.countDown();
                    if (new String(body, StandardCharsets.UTF_8).contains("screen_locked")) locked.countDown();
                }
                return CompletableFuture.completedFuture(new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8)));
            },
            null,
            (includeNonInteractive, maxNodes, readback, share) -> 0,
            () -> true,
            0L
        );
        try {
            interruptExecutor.start();
            check(workerBlocked.await(2, TimeUnit.SECONDS), "poll worker entered blocked transport request");
            interruptExecutor.onPhysicalPreemption("org.mozilla.firefox");
            check(interruptPosted.await(500, TimeUnit.MILLISECONDS), "interrupt must fire immediately on dedicated thread while poll worker is blocked");
            AlphaAccessibilityService.interruptForScreenOff();
            check(locked.await(1, TimeUnit.SECONDS), "screen-off must interrupt while worker is blocked");
        } finally {
            releaseWorker.countDown();
            interruptExecutor.stop();
        }
    }

    // spec/app/control/index.md, "The phone reports its native control tier, and losing access or privilege revokes any incompatible active lease, releases any virtual display, and halts pending work"
    @Test
    public void reconnectWaitsForThePreviousServiceToWithdrawItsScreen() throws Exception {
        var live = new AtomicBoolean(true);
        var first = new CountDownLatch(1);
        var disabled = new CountDownLatch(1);
        var reconnect = new CountDownLatch(1);
        var pending = new CompletableFuture<AlphaUiControlExecutor.TransportResponse>();
        var ok = new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8));
        var executor = new AlphaUiControlExecutor(null, (method, path, body) -> {
            if ("/api/alpha-control/interrupt".equals(path)) {
                disabled.countDown();
                return pending;
            }
            return CompletableFuture.completedFuture(ok);
        }, null, (includeNonInteractive, maxNodes, readback, share) -> {
            check(!share.current().getAsBoolean(), "a new service without consent publishes only the target");
            if (first.getCount() > 0) first.countDown();
            else reconnect.countDown();
            return 1;
        }, live::get, 0L);
        try {
            executor.start();
            check(first.await(2, TimeUnit.SECONDS), "first service ready");
            live.set(false);
            executor.onServiceStateChanged(false);
            check(disabled.await(2, TimeUnit.SECONDS), "tier withdrawal started");
            live.set(true);
            executor.onServiceStateChanged(true);
            executor.onForegroundChanged("org.mozilla.firefox", "Browser");
            check(!reconnect.await(300, TimeUnit.MILLISECONDS), "a late withdrawal must not clear a fresh target");
            pending.complete(ok);
            check(reconnect.await(2, TimeUnit.SECONDS), "reconnect publishes without another screen event");
        } finally {
            pending.complete(ok);
            executor.stop();
        }
    }

    // spec/app/control/index.md, "Each phone observation advances the snapshot id, reconciles post-interrupt state once clear, preempts in-flight work if the screen turns protected, blocked, or leaves the bound app, and revokes any lease on screen lock"
    @Test
    public void returningFromABlockedActivityWaitsForOneWithdrawal() throws Exception {
        var started = new CountDownLatch(1);
        var retiring = new CountDownLatch(1);
        var returned = new CountDownLatch(1);
        var drained = new CountDownLatch(1);
        var interrupts = new AtomicInteger();
        var observations = new AtomicInteger();
        var pending = new CompletableFuture<AlphaUiControlExecutor.TransportResponse>();
        var ok = new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8));
        var executor = new AlphaUiControlExecutor(null, (method, path, body) -> {
            check(!"/api/alpha-control/observe".equals(path), "a retired capture never reaches the wire");
            if ("/api/alpha-control/interrupt".equals(path)) {
                if (new String(body, StandardCharsets.UTF_8).contains("blocked_package")) {
                    interrupts.incrementAndGet();
                    retiring.countDown();
                    return pending;
                }
                drained.countDown();
            }
            return CompletableFuture.completedFuture(ok);
        }, null, (includeNonInteractive, maxNodes, readback, share) -> {
            int count = observations.incrementAndGet();
            if (count == 1) started.countDown();
            else if (pending.isDone()) returned.countDown();
            return count;
        }, () -> true, 0L);
        try {
            executor.start();
            check(started.await(2, TimeUnit.SECONDS), "initial screen");
            String pkg = "com.android.vending";
            var before = executor.captureGuard();
            check(before.getAsBoolean(), "capture can begin");
            executor.onForegroundChanged(pkg, "AuthActivity");
            check(retiring.await(2, TimeUnit.SECONDS), "blocked activity withdraws immediately");
            executor.onForegroundChanged(pkg, "AuthActivity");
            check(!executor.captureGuard().getAsBoolean(), "no capture during withdrawal");
            executor.onForegroundChanged(pkg, "BrowseActivity");
            pending.complete(ok);
            check(returned.await(2, TimeUnit.SECONDS), "the current screen is published after withdrawal");
            var old = new AlphaAccessibilityService.CapturedObservation(1, pkg, "BrowseActivity", null,
                AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 4, List.of());
            for (var body : List.of(AlphaUiControlExecutor.ObservationBody.SCREEN, AlphaUiControlExecutor.ObservationBody.TARGET)) {
                check(executor.postObservation(null, old, null, body, null, before, null) == 0,
                    "return to the same activity cannot revive a pre-interrupt capture");
            }
            check(executor.captureGuard().getAsBoolean(), "new captures are available");
            executor.onServiceStateChanged(false);
            check(drained.await(2, TimeUnit.SECONDS), "all earlier interruptions have finished");
            check(interrupts.get() == 1 && observations.get() == 2, "one withdrawal and one current screen");
        } finally {
            pending.complete(ok);
            executor.stop();
        }
    }

    /** Verify disconnected TierNone does not poll `/api/alpha-control/next` until a control service connects, and halts polling on disconnect. */
    @Test
    public void testIdleTierNoneSkipsPollingUntilConnected() throws Exception {
        AtomicBoolean live = new AtomicBoolean(false);
        AtomicInteger pollCount = new AtomicInteger(0);
        CountDownLatch connectedPoll = new CountDownLatch(1);
        CountDownLatch connectedPush = new CountDownLatch(1);
        CountDownLatch disableInterrupt = new CountDownLatch(1);
        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> {
                if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                    pollCount.incrementAndGet();
                    connectedPoll.countDown();
                }
                if ("POST".equals(method) && "/api/alpha-control/interrupt".equals(path)) {
                    disableInterrupt.countDown();
                }
                return CompletableFuture.completedFuture(
                    new AlphaUiControlExecutor.TransportResponse(200, "{\"op\":null}".getBytes(StandardCharsets.UTF_8))
                );
            },
            null,
            (includeNonInteractive, maxNodes, readback, share) -> {
                check(!share.current().getAsBoolean(), "reconnect cannot assume screen access");
                connectedPush.countDown();
                return 1;
            },
            live::get,
            0L
        );
        try {
            executor.start();
            check(!connectedPoll.await(650, TimeUnit.MILLISECONDS), "disconnected TierNone must not poll /api/alpha-control/next");
            check(pollCount.get() == 0, "idle poll count must remain zero while disconnected");

            live.set(true);
            executor.onServiceStateChanged(true);
            check(connectedPush.await(2, TimeUnit.SECONDS), "connecting service must push an observation");
            check(connectedPoll.await(2, TimeUnit.SECONDS), "connecting service must wake polling");

            executor.onForegroundChanged("com.android.systemui", "com.android.systemui.recents.RecentsActivity");
            check(!disableInterrupt.await(300, TimeUnit.MILLISECONDS),
                "System UI in front holds actuation through its observation and never interrupts or ends the lease");

            live.set(false);
            executor.onServiceStateChanged(false);
            check(disableInterrupt.await(2, TimeUnit.SECONDS), "disconnecting service must emit service_disabled interrupt");
            int pollsAfterDisconnect = pollCount.get();
            Thread.sleep(650);
            check(pollCount.get() == pollsAfterDisconnect, "polling must stay stopped after service disconnects");
        } finally {
            executor.stop();
        }
    }

    @Test
    public void testSensitiveFieldRedactionPrivateBrowsersAndActivityRetention() {
        for (String securityPkg : List.of(
            "com.android.credentialmanager",
            "com.android.vpndialogs",
            "com.android.certinstaller",
            "com.android.keychain",
            "com.android.managedprovisioning",
            "com.azure.authenticator",
            "com.yubico.yubioath",
            "com.beemdevelopment.aegis",
            "com.lastpass.lpandroid",
            "com.dashlane",
            "com.nordpass.android.app.password.manager",
            "org.keepassxc.android"
        )) {
            check(AlphaControlPolicy.isBlockedTarget(securityPkg, null), securityPkg + " must be hard-blocked");
        }
        check(
            AlphaControlPolicy.isSystemSecurityOverlayPackage("com.android.credentialmanager"),
            "credentialmanager must register as a system security overlay"
        );
        check(
            AlphaControlPolicy.isBlockedTarget("com.android.vending", "com.google.android.finsky.billing.purchaseactivity"),
            "Play billing activity check must be case-insensitive"
        );
        check(
            AlphaControlPolicy.isBlockedTarget("com.google.android.gms", "com.google.android.gms.auth.uiflows.ConsentActivity"),
            "GMS auth activity check must be case-insensitive"
        );

        check(AlphaControlPolicy.isPrivateBrowserWindow("com.android.chrome", "New Incognito tab", false), "Chrome Incognito detected");
        check(AlphaControlPolicy.isPrivateBrowserWindow("com.android.chrome", "Chrome", true), "Chrome FLAG_SECURE detected");
        check(AlphaControlPolicy.isPrivateBrowserWindow("com.microsoft.emmx", "InPrivate browsing", false), "Edge InPrivate detected");
        check(AlphaControlPolicy.isPrivateBrowserWindow("com.sec.android.app.sbrowser", "Secret mode", false), "Samsung Secret mode detected");
        check(AlphaControlPolicy.isPrivateBrowserWindow("com.brave.browser", "Private tab", false), "Brave Private tab detected");
        check(!AlphaControlPolicy.isPrivateBrowserWindow("com.android.chrome", "Example Domain", false), "Regular Chrome tab remains clear");
        check(!AlphaControlPolicy.isPrivateBrowserWindow("com.example.reader", "Incognito novel", false), "Non-browser title does not trigger private browser");

        int visiblePassword = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        int webPassword = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        int numericPin = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        int plainText = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_NORMAL;
        check(AlphaControlPolicy.isSensitiveInputType(visiblePassword), "visible password inputType is sensitive");
        check(AlphaControlPolicy.isSensitiveInputType(webPassword), "web password inputType is sensitive");
        check(AlphaControlPolicy.isSensitiveInputType(numericPin), "numeric PIN inputType is sensitive");
        check(!AlphaControlPolicy.isSensitiveInputType(plainText), "plain text inputType is not sensitive");

        check(AlphaControlPolicy.isSensitiveField(false, false, visiblePassword, true, null, null, null), "revealed password redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.bank:id/otpInput", null, null), "camelCase OTP resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.shop:id/card_cvv", null, null), "CVV resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.bank:id/pin", null, null), "PIN resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, null, "Enter 6-digit verification code", null), "OTP hint redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, null, "Card number", null), "card number hint redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, null, null, "Recovery phrase"), "recovery phrase description redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, null, "Enter 2FA code", null), "uppercase 2FA hint redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, null, null, "2FA token"), "uppercase 2FA description redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.auth:id/2FA_code", null, null), "uppercase 2FA resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, false, "com.auth:id/2FA_code", null, null), "read-only uppercase 2FA resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.auth:id/2FAInput", null, null), "2FAInput camelCase resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.auth:id/user2FAInput", null, null), "user2FAInput camelCase resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.bank:id/userOTPField", null, null), "userOTPField acronym camelCase resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.shop:id/cardCVVInput", null, null), "cardCVVInput acronym camelCase resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.bank:id/enterPINCode", null, null), "enterPINCode acronym camelCase resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, false, "com.wallet:id/seed_phrase_value", null, null), "read-only seed phrase resourceId redacted");
        check(AlphaControlPolicy.isSensitiveField(false, false, plainText, false, "com.auth:id/totp_code", null, null), "read-only TOTP resourceId redacted");

        check(!AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.shop:id/shipping_address", "Shipping address", null), "shipping must not match pin");
        check(!AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.app:id/pinned_search", "Search pinned notes", null), "pinned must not match pin");
        check(!AlphaControlPolicy.isSensitiveField(false, false, plainText, true, "com.app:id/footprint_note", "Carbon footprint", null), "footprint must not match otp");
        check(!AlphaControlPolicy.isSensitiveField(false, false, plainText, false, "com.app:id/forgot_link", null, "Forgot password?"), "non-editable auth prompt label stays readable for takeover detection");

        check(
            "com.google.android.finsky.billing.PurchaseActivity".equals(
                AlphaAccessibilityService.resolveNextActivity(
                    "com.android.vending",
                    "com.android.vending",
                    "com.google.android.finsky.billing.PurchaseActivity",
                    "android.widget.FrameLayout"
                )
            ),
            "transient FrameLayout window event must not clear blocked billing activity"
        );
        check(
            "com.google.android.gms.auth.AuthActivity".equals(
                AlphaAccessibilityService.resolveNextActivity(
                    "com.google.android.gms",
                    "com.google.android.gms",
                    "com.google.android.gms.auth.AuthActivity",
                    "android.view.View"
                )
            ),
            "transient View window event must not clear blocked auth activity"
        );
        check(
            "com.google.android.finsky.activities.MainActivity".equals(
                AlphaAccessibilityService.resolveNextActivity(
                    "com.android.vending",
                    "com.android.vending",
                    "com.google.android.finsky.billing.PurchaseActivity",
                    "com.google.android.finsky.activities.MainActivity"
                )
            ),
            "real same-package activity transition still updates activeActivity"
        );

        AlphaAccessibilityService.ForegroundTarget recoveredFromSystemUi = AlphaAccessibilityService.resolveLiveForegroundTarget(
            null,
            "org.mozilla.firefox",
            "com.android.systemui",
            "com.android.systemui.clipboardoverlay.ClipboardOverlay"
        );
        check(
            "org.mozilla.firefox".equals(recoveredFromSystemUi.packageName) && recoveredFromSystemUi.activityName.isEmpty(),
            "primary app window overrides stale SystemUI clipboard activePackage"
        );
        AlphaAccessibilityService.ForegroundTarget recoveredFromIme = AlphaAccessibilityService.resolveLiveForegroundTarget(
            null,
            "org.mozilla.firefox",
            "com.google.android.inputmethod.latin",
            "android.inputmethodservice.SoftInputWindow"
        );
        check(
            "org.mozilla.firefox".equals(recoveredFromIme.packageName) && recoveredFromIme.activityName.isEmpty(),
            "primary app window overrides stale IME activePackage"
        );
        AlphaAccessibilityService.ForegroundTarget securityOverlayWins = AlphaAccessibilityService.resolveLiveForegroundTarget(
            "com.android.credentialmanager",
            "org.mozilla.firefox",
            "org.mozilla.firefox",
            ".HomeActivity"
        );
        check(
            "com.android.credentialmanager".equals(securityOverlayWins.packageName),
            "live security overlay window overrides primary app window"
        );
        AlphaAccessibilityService.ForegroundTarget samePkgKeepsActivity = AlphaAccessibilityService.resolveLiveForegroundTarget(
            null,
            "com.android.vending",
            "com.android.vending",
            "com.google.android.finsky.billing.PurchaseActivity"
        );
        check(
            "com.android.vending".equals(samePkgKeepsActivity.packageName)
                && "com.google.android.finsky.billing.PurchaseActivity".equals(samePkgKeepsActivity.activityName),
            "same-package primary window preserves tracked activity"
        );
        AlphaAccessibilityService.ForegroundTarget fallbackTracked = AlphaAccessibilityService.resolveLiveForegroundTarget(
            null,
            null,
            "org.mozilla.firefox",
            ".HomeActivity"
        );
        check(
            "org.mozilla.firefox".equals(fallbackTracked.packageName) && ".HomeActivity".equals(fallbackTracked.activityName),
            "missing window list falls back to tracked foreground package and activity"
        );
    }

    @Test
    public void splitOverlayKeepsHostAndOnlyItsWindowCanContributeContent() {
        String host = "org.mozilla.firefox";
        String sheet = "ai.alphacompute.os.overlay";
        var target = AlphaAccessibilityService.resolveLiveForegroundTarget(null, sheet, host, ".Browser");
        check(host.equals(target.packageName) && ".Browser".equals(target.activityName), "split overlay preserves the host");
        check(!AlphaAccessibilityService.acceptsRoot(sheet, sheet, ""), "never read the assistant as the host");
        check(!AlphaAccessibilityService.acceptsRoot("org.example.mail", host, ""), "another app cannot supply browser nodes");
        check(!AlphaAccessibilityService.acceptsRoot("", "", ""), "untargeted observations have no contents");
        check(!AlphaAccessibilityService.acceptsRoot("com.android.settings", "com.android.settings", ""), "blocked target");
        check(AlphaAccessibilityService.acceptsRoot(host, host, ".Browser"), "host content stays available");
        var uri = new AlphaAccessibilityService.AssistWebUri(host, "https://example.org", 100);
        check(uri.forObservation(host, 100) != null, "fresh assist URL");
        check(uri.forObservation(host, 99) == null, "future timestamp");
        check(uri.forObservation(host, 5101) == null, "expired assist URL");
        check(uri.forObservation("org.example.mail", 101) == null, "wrong package");
    }

    @Test
    public void testExecutorHardeningGuards() throws Exception {
        check(
            "BLOCKED_PACKAGE".equals(
                AlphaUiControlExecutor.checkLiveForegroundForOp(
                    "ui_click",
                    Display.DEFAULT_DISPLAY,
                    "com.android.vending",
                    "com.android.vending",
                    "com.google.android.finsky.billing.PurchaseActivity",
                    false
                )
            ),
            "live Play Store billing transition must refuse click even before observe round-trip completes"
        );
        check(
            "STALE_SNAPSHOT".equals(
                AlphaUiControlExecutor.checkLiveForegroundForOp(
                    "ui_click",
                    Display.DEFAULT_DISPLAY,
                    "org.mozilla.firefox",
                    "com.example.other",
                    ".MainActivity",
                    false
                )
            ),
            "live foreground package drift must refuse click with STALE_SNAPSHOT"
        );
        check(
            "SCREEN_PROTECTED".equals(
                AlphaUiControlExecutor.checkLiveForegroundForOp(
                    "ui_click",
                    Display.DEFAULT_DISPLAY,
                    "org.mozilla.firefox",
                    "org.mozilla.firefox",
                    ".HomeActivity",
                    true
                )
            ),
            "protected foreground screen must refuse click with SCREEN_PROTECTED"
        );
        check(
            "SCREEN_PROTECTED".equals(
                AlphaUiControlExecutor.checkLiveForegroundForOp(
                    "ui_capture_screen",
                    Display.DEFAULT_DISPLAY,
                    "org.mozilla.firefox",
                    "org.mozilla.firefox",
                    ".HomeActivity",
                    true
                )
            ),
            "protected foreground screen must refuse capture with SCREEN_PROTECTED"
        );
        check(
            AlphaUiControlExecutor.checkLiveForegroundForOp(
                "ui_read_tree",
                Display.DEFAULT_DISPLAY,
                "org.mozilla.firefox",
                "org.mozilla.firefox",
                ".HomeActivity",
                true
            ) == null,
            "ui_read_tree stays allowed on protected screens so observation reconciles protection state"
        );
        check(
            AlphaUiControlExecutor.checkLiveForegroundForOp(
                "ui_click",
                Display.DEFAULT_DISPLAY,
                "org.mozilla.firefox",
                "org.mozilla.firefox",
                ".HomeActivity",
                false
            ) == null,
            "matching allowed live foreground passes guard"
        );

        check(AlphaUiControlExecutor.isValidCoordinate(0f), "zero coordinate valid");
        check(AlphaUiControlExecutor.isValidCoordinate(412.5f), "positive finite coordinate valid");
        check(!AlphaUiControlExecutor.isValidCoordinate(-1f), "negative coordinate refused");
        check(!AlphaUiControlExecutor.isValidCoordinate(Float.NaN), "NaN coordinate refused");
        check(!AlphaUiControlExecutor.isValidCoordinate(Float.POSITIVE_INFINITY), "Infinity coordinate refused");

        check(
            "INVALID_GESTURE".equals(AlphaUiControlExecutor.validateGestureOp(new JSONObject().put("kind", "pinch"), Display.DEFAULT_DISPLAY)),
            "unknown gesture kind refused"
        );
        check(
            "INVALID_COORDINATES".equals(
                AlphaUiControlExecutor.validateGestureOp(
                    new JSONObject().put("kind", "tap").put("startX", -5.0).put("startY", 10.0),
                    Display.DEFAULT_DISPLAY
                )
            ),
            "negative tap coordinates refused"
        );
        check(
            "INVALID_COORDINATES".equals(
                AlphaUiControlExecutor.validateGestureOp(
                    new JSONObject().put("kind", "swipe").put("startX", 10.0).put("startY", 20.0),
                    Display.DEFAULT_DISPLAY
                )
            ),
            "missing swipe end coordinates refused"
        );
        check(
            "VIRTUAL_DISPLAY_GESTURE_UNSUPPORTED".equals(
                AlphaUiControlExecutor.validateGestureOp(
                    new JSONObject().put("kind", "swipe").put("startX", 10.0).put("startY", 20.0).put("endX", 10.0).put("endY", 200.0),
                    10
                )
            ),
            "swipe targeting virtual display refused instead of gesturing default display"
        );
        check(
            AlphaUiControlExecutor.validateGestureOp(
                new JSONObject().put("kind", "swipe").put("startX", 10.0).put("startY", 20.0).put("endX", 10.0).put("endY", 200.0),
                Display.DEFAULT_DISPLAY
            ) == null,
            "valid swipe passes validation"
        );

        check(
            AlphaUiControlExecutor.isBlockedByTakeoverPause("ui_click", VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER),
            "ui_click blocked while paused for takeover"
        );
        check(
            AlphaUiControlExecutor.isBlockedByTakeoverPause("app_function_execute", VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER),
            "app_function_execute blocked while paused for takeover"
        );
        check(
            !AlphaUiControlExecutor.isBlockedByTakeoverPause("ui_read_tree", VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER),
            "ui_read_tree remains allowed while paused for takeover"
        );
        check(
            !AlphaUiControlExecutor.isBlockedByTakeoverPause("virtual_display_release", VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER),
            "virtual_display_release remains allowed while paused for takeover"
        );

        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(null, null);
        AlphaUiControlExecutor.StepOutcome unownedDisplayLaunch = executor.executeOperation(
            new JSONObject().put("type", "virtual_display_launch").put("packageName", "org.mozilla.firefox").put("displayId", 99),
            0,
            "org.mozilla.firefox"
        );
        check(
            "refused".equals(unownedDisplayLaunch.outcome) && "INVALID_DISPLAY_ID".equals(unownedDisplayLaunch.refusalCode),
            "launching onto unowned virtual display refused"
        );

        AlphaUiControlExecutor.StepOutcome vdPkgMismatch = executor.executeOperation(
            new JSONObject().put("type", "virtual_display_create").put("packageName", "com.android.chrome"),
            0,
            "org.mozilla.firefox"
        );
        check(
            "refused".equals(vdPkgMismatch.outcome) && "PACKAGE_MISMATCH".equals(vdPkgMismatch.refusalCode),
            "virtual_display_create mismatched package refused"
        );

        AlphaUiControlExecutor.StepOutcome discoverMismatch = executor.executeOperation(
            new JSONObject().put("type", "app_functions_discover").put("packageName", "com.android.chrome"),
            0,
            "org.mozilla.firefox"
        );
        check(
            "refused".equals(discoverMismatch.outcome) && "PACKAGE_MISMATCH".equals(discoverMismatch.refusalCode),
            "app_functions_discover mismatched package refused"
        );

        AlphaUiControlExecutor.StepOutcome unownedRelease = executor.executeOperation(
            new JSONObject().put("type", "virtual_display_release").put("displayId", 99),
            0,
            "org.mozilla.firefox"
        );
        check(
            "refused".equals(unownedRelease.outcome) && "INVALID_DISPLAY_ID".equals(unownedRelease.refusalCode),
            "releasing unowned virtual display refused"
        );

        check(
            "org.mozilla.firefox".equals(AlphaUiControlExecutor.resolveLeasedPackage("", "org.mozilla.firefox")),
            "empty explicit package falls back to leased package"
        );
        check(
            "org.mozilla.firefox".equals(AlphaUiControlExecutor.resolveLeasedPackage("org.mozilla.firefox", "org.mozilla.firefox")),
            "matching explicit and leased packages resolve cleanly"
        );
        check(
            "com.android.launcher3.Launcher".equals(AlphaAccessibilityService.resolveNextActivity(
                "com.android.launcher3",
                "com.android.launcher3",
                "com.android.launcher3.Launcher",
                "com.android.launcher3.allapps.DiscoveryBounce"
            )),
            "DiscoveryBounce floating view does not overwrite Launcher activity"
        );
        check(
            AlphaUiControlExecutor.resolveLeasedPackage("com.android.chrome", "org.mozilla.firefox") == null,
            "mismatched explicit package returns null"
        );
    }

    /** Standalone JVM entry point for fast verification without Gradle overhead. */
    public static void main(String[] args) throws Exception {
        AlphaControlPolicyTest suite = new AlphaControlPolicyTest();
        suite.testPolicyRules();
        suite.testSensitiveFieldRedactionPrivateBrowsersAndActivityRetention();
        suite.testExecutorRefusals();
        suite.testExecutorHardeningGuards();
        suite.testExecutorExceptionReceiptDeduplicationAndLifecycle();
        suite.testStartupPushPostActuationSnapshotAndDedicatedInterruptWorker();
        suite.testIdleTierNoneSkipsPollingUntilConnected();
    }
}

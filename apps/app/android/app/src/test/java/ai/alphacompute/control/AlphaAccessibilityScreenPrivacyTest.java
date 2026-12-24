// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/control/index.md, "Story: Enforce formal safety guarantees over external app control"
package ai.alphacompute.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.AccessibilityService;
import android.graphics.ColorSpace;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.SystemClock;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityRecord;
import android.view.accessibility.AccessibilityWindowInfo;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public final class AlphaAccessibilityScreenPrivacyTest {
    private static final String PACKAGE = "com.example.reader";

    private static AccessibilityNodeInfo field() {
        var node = AccessibilityNodeInfo.obtain();
        node.setPackageName(PACKAGE);
        node.setClassName("android.view.View");
        node.setVisibleToUser(true);
        node.setEnabled(true);
        node.setBoundsInScreen(new Rect(2, 3, 42, 43));
        node.setText("");
        node.setClickable(true);
        node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        return node;
    }

    private static List<AlphaAccessibilityService.SerializedNode> capture(AccessibilityNodeInfo node, boolean owner,
        Map<String, Object> handles) throws Exception {
        var collect = AlphaAccessibilityService.class.getDeclaredMethod("collectNodes", AccessibilityNodeInfo.class,
            int.class, boolean.class, int.class, List.class, Map.class, String.class, Rect.class);
        collect.setAccessible(true);
        var seen = new ArrayList<AlphaAccessibilityService.SerializedNode>();
        collect.invoke(null, node, node.getWindowId(), false, 12, seen, handles, PACKAGE,
            owner ? new Rect(0, 0, 200, 200) : null);
        return seen;
    }

    private static void assertWithheld(AccessibilityNodeInfo node) throws Exception {
        var handles = new HashMap<String, Object>();
        assertTrue(capture(node, true, handles).isEmpty());
        assertTrue(handles.isEmpty());
        var redacted = capture(node, false, handles);
        assertEquals(1, redacted.size());
        assertTrue(redacted.get(0).sensitive);
        assertEquals("[REDACTED]", redacted.get(0).hintText);
        assertTrue(handles.isEmpty());
    }

    @Test public void customTextActionUsesEditablePrivacyRulesEvenWithoutTheFlag() throws Exception {
        var node = field();
        node.setEditable(false);
        node.setHintText("Card number");
        assertWithheld(node);

        node.setHintText("Search");
        var handles = new HashMap<String, Object>();
        var visible = capture(node, true, handles);
        assertEquals(1, visible.size());
        assertEquals("Search", visible.get(0).hintText);
        assertTrue(visible.get(0).clickable);
        assertFalse(visible.get(0).editable);
        assertTrue(handles.containsKey(visible.get(0).nodeId));
    }

    @Test public void showingHintTextCannotReintroduceAnUnlabeledVerificationField() throws Exception {
        var node = field();
        node.setEditable(true);
        node.setShowingHintText(true);
        node.setText("Enter verification code");
        assertWithheld(node);
    }

    public static AccessibilityWindowInfo appWindow(int id, String pkg, String text) {
        var root = field();
        root.setPackageName(pkg);
        root.setText(text);
        root.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        var window = AccessibilityWindowInfo.obtain();
        shadowOf(root).setAccessibilityWindowInfo(window);
        ReflectionHelpers.callInstanceMethod(root, "setSourceNodeId",
            ClassParameter.from(long.class, 1L), ClassParameter.from(int.class, id));
        ReflectionHelpers.callInstanceMethod(window, "setDisplayId", ClassParameter.from(int.class, Display.DEFAULT_DISPLAY));
        var shadow = shadowOf(window);
        shadow.setId(id);
        shadow.setType(AccessibilityWindowInfo.TYPE_APPLICATION);
        shadow.setActive(true);
        shadow.setBoundsInScreen(new Rect(0, 0, 200, 200));
        shadow.setRoot(root);
        return window;
    }

    public static void opened(AlphaAccessibilityService service, String pkg, String activity, int window) {
        var event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        event.setPackageName(pkg);
        event.setClassName(activity);
        ReflectionHelpers.callInstanceMethod(AccessibilityRecord.class, event, "setWindowId",
            ClassParameter.from(int.class, window));
        service.onAccessibilityEvent(event);
    }

    @Test public void alphaHomeReplacesTheLastAppAndItsOverlayDoesNot() {
        var service = Robolectric.buildService(AlphaAccessibilityService.class).create().get();
        var screen = shadowOf(service);
        var settings = appWindow(4, "com.android.settings", "Settings");
        var home = appWindow(7, "ai.alphacompute.alphaphone", "Home");

        screen.setWindows(List.of(settings));
        opened(service, "com.android.settings", "com.android.settings.Settings", 4);
        opened(service, "ai.alphacompute.alphaphone", "android.widget.FrameLayout", 9);
        assertTrue(service.isForegroundProtectedOrBlockedForCapture());

        screen.setWindows(List.of(home));
        opened(service, "ai.alphacompute.alphaphone", "ai.alphacompute.alphaphone.MainActivity", 7);
        assertFalse(service.isForegroundProtectedOrBlockedForCapture());
        assertEquals("", service.captureObservation(false, 12).packageName);

        opened(service, "com.android.settings", "com.android.settings.Settings", 4);
        assertTrue(service.isForegroundProtectedOrBlockedForCapture());
        service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED));
        assertFalse(service.isForegroundProtectedOrBlockedForCapture());
    }

    @Implements(AccessibilityService.class)
    public static final class SecureWindows extends ShadowAccessibilityService {
        public static volatile boolean secure;
        public static volatile CountDownLatch read = new CountDownLatch(0);

        @Implementation(minSdk = 34)
        protected void takeScreenshotOfWindow(int window, Executor executor, AccessibilityService.TakeScreenshotCallback callback) {
            var buffer = HardwareBuffer.create(1, 1, HardwareBuffer.RGBA_8888, 1, HardwareBuffer.USAGE_CPU_READ_RARELY);
            executor.execute(() -> {
                try {
                    read.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                if (secure) callback.onFailure(AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW);
                else callback.onSuccess(ReflectionHelpers.callConstructor(AccessibilityService.ScreenshotResult.class,
                    ClassParameter.from(HardwareBuffer.class, buffer),
                    ClassParameter.from(ColorSpace.class, ColorSpace.get(ColorSpace.Named.SRGB)),
                    ClassParameter.from(long.class, 1L)));
            });
        }
    }

    // spec/app/control/index.md, "No operation is ever active on a protected screen, while killed, unreconciled, paused for takeover, or without a live control tier"
    @Test @Config(sdk = 35, shadows = SecureWindows.class)
    public void aSecureWindowIsWithheldUntilItIsNoLongerSecure() {
        var service = Robolectric.buildService(AlphaAccessibilityService.class).create().get();
        shadowOf(service).setWindows(List.of(appWindow(4, "ai.alphacompute.native.browser", "Private page")));
        opened(service, "ai.alphacompute.native.browser", "ai.alphacompute.nativeapp.browser.BrowserActivity", 4);
        for (boolean secure : new boolean[] {false, true, false}) {
            SecureWindows.secure = secure;
            var seen = CompletableFuture.supplyAsync(() -> service.captureObservation(false, 12)).join();
            assertEquals(!secure, seen.protection == AlphaControlPolicy.ScreenProtection.ScreenClear);
            assertEquals(secure, seen.nodes.isEmpty());
        }
    }

    // spec/agent/index.md, "Only Android's native control executor can post UI observations, poll queued operations, submit receipts, or fire native interrupts"
    @Test public void anOwnerTouchInterruptsAStepAndAlphasOwnTapDoesNot() throws Exception {
        AtomicReference<AlphaAccessibilityService> live = ReflectionHelpers.getStaticField(AlphaAccessibilityService.class, "LIVE");
        var service = Robolectric.buildService(AlphaAccessibilityService.class).create().get();
        var touches = new AtomicInteger();
        live.set(service);
        AlphaAccessibilityService.setControlListener(new AlphaAccessibilityService.ControlListener() {
            @Override public void onServiceStateChanged(boolean connected) {}
            @Override public void onForegroundChanged(String packageName, String activityName) {}
            @Override public void onPhysicalPreemption(String packageName) { touches.incrementAndGet(); }
            @Override public void onScreenOff() {}
        });
        try {
            AlphaAccessibilityService.onTouchOutsideOverlay(SystemClock.uptimeMillis());
            AlphaAccessibilityService.setActuationInProgress(true);
            var tap = CompletableFuture.supplyAsync(() -> service.dispatchPointGesture(5f, 5f, 80L, () -> true));
            while (shadowOf(service).getGesturesDispatched().isEmpty() && !tap.isDone()) Thread.onSpinWait();
            AlphaAccessibilityService.onTouchOutsideOverlay(SystemClock.uptimeMillis());
            var gesture = shadowOf(service).getGesturesDispatched().get(0);
            gesture.callback().onCompleted(gesture.description());
            assertTrue(tap.get());
            assertEquals(0, touches.get());

            SystemClock.sleep(10L);
            AlphaAccessibilityService.onTouchOutsideOverlay(SystemClock.uptimeMillis());
            assertEquals(1, touches.get());
            gesture.callback().onCancelled(gesture.description());
            assertEquals(2, touches.get());

            touches.set(0);
            var touchedOn = new ArrayList<Integer>();
            for (String op : List.of("{\"type\":\"virtual_display_create\"}", "{\"type\":\"ui_click\",\"displayId\":7}",
                "{\"type\":\"ui_click\",\"displayId\":0}", "{\"type\":\"ui_click\"}")) {
                var next = "{\"op\":{\"opId\":" + (touchedOn.size() + 1) + ",\"op\":" + op + "}}";
                new AlphaUiControlExecutor(null, (method, path, body) -> CompletableFuture.completedFuture(
                    new AlphaUiControlExecutor.TransportResponse(200, next.getBytes(StandardCharsets.UTF_8))),
                    (step, snapshot, expected) -> {
                        AlphaAccessibilityService.onTouchOutsideOverlay(SystemClock.uptimeMillis());
                        return new AlphaUiControlExecutor.StepOutcome("refused", "STALE_SNAPSHOT", null);
                    }).pollOnce();
                touchedOn.add(touches.getAndSet(0));
            }
            assertEquals(List.of(0, 0, 1, 1), touchedOn);
        } finally {
            AlphaAccessibilityService.setActuationInProgress(false);
            AlphaAccessibilityService.setControlListener(null);
            live.set(null);
        }
    }
}

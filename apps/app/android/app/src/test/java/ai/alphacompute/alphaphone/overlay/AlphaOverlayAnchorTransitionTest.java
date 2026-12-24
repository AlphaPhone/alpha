package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.getStaticField;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaBrowserPageReply;
import ai.alphacompute.ipc.IAlphaBrowserPageSource;
import ai.alphacompute.ipc.IAlphaContextRegistry;
import android.app.Application;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.content.res.Configuration;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSettings;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayAnchorTransitionTest {
    private Application app;
    private AlphaFloatingOverlayController controller;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        controller = new AlphaFloatingOverlayController(app, null);
        controller.resetCustomPosition();
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            controller.attachFallbackService(app);
            advanceMs(32);
        }
    }

    @After public void tearDown() {
        if (controller != null && BuildConfig.ALPHA_CORE_HEADLESS) {
            controller.onOverlayEnvironmentChanged(false, false, false);
            advanceMs(200);
            controller.detachFallbackService(app);
            advanceMs(32);
        }
        ShadowSettings.setCanDrawOverlays(false);
        ShadowChoreographer.reset();
    }

    @Test public void placementAnchorChangedDetectsGravityAndOffsetChangesOnly() {
        AlphaDockLayoutPolicy.ResolvedPlacement draggedEdge = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.STANDARD,
            "ai.alphacompute.native.clock",
            false,
            new AlphaDockLayoutPolicy.PersistedPosition(true, AlphaDockLayoutPolicy.SnappedEdge.END, 140),
            false,
            false
        );
        AlphaDockLayoutPolicy.ResolvedPlacement homeWide = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.STANDARD,
            "com.android.launcher3",
            false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT,
            false,
            false
        );
        AlphaDockLayoutPolicy.ResolvedPlacement compactCenter = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.STANDARD,
            "com.android.launcher3",
            false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT,
            true,
            false
        );
        AlphaDockLayoutPolicy.ResolvedPlacement clockDefault = AlphaDockLayoutPolicy.resolvePlacement(
            AlphaFloatingOverlayController.AppMode.NATIVE_APP,
            "ai.alphacompute.native.clock",
            false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT,
            false,
            true
        );

        assertTrue(AlphaFloatingOverlayController.placementAnchorChanged(draggedEdge, homeWide));
        assertTrue(AlphaFloatingOverlayController.placementAnchorChanged(draggedEdge, compactCenter));
        assertFalse(AlphaFloatingOverlayController.placementAnchorChanged(homeWide, clockDefault));
        assertFalse(AlphaFloatingOverlayController.placementAnchorChanged(homeWide, compactCenter));
        assertFalse(AlphaFloatingOverlayController.placementAnchorChanged(homeWide, homeWide));
    }

    @Test public void appSwitchingStaysCenteredWithZeroAutoMoveAndPreservesUserTuckState() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(200);
        layoutDockRoot();
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());

        controller.onForegroundWindowChanged("ai.alphacompute.native.clock", "ClockActivity", false, false);
        controller.onOverlayEnvironmentChanged(false, false, true);
        advanceMs(200);
        assertNull(getField(controller, "pendingPlacementSettleTask"));
        assertFalse(Boolean.TRUE.equals(getField(controller, "dockAnchorTransitionActive")));
        assertNull(getField(controller, "pillWidthAnimator"));
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());

        controller.stowDockForTest();
        advanceMs(300);
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());

        controller.onForegroundWindowChanged("ai.alphacompute.native.signal", "SignalActivity", false, false);
        advanceMs(200);
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());
        assertNull(getField(controller, "pillWidthAnimator"));

        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(600);
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());
        assertNull(getField(controller, "pillWidthAnimator"));

        FrameLayout ring = getField(controller, "pillRingFrame");
        assertNotNull(ring);
        assertEquals(1f, ring.getAlpha(), 0.001f);
        assertEquals(1f, ring.getScaleX(), 0.001f);
        assertEquals(1f, ring.getScaleY(), 0.001f);
        assertEquals(0f, ring.getTranslationY(), 0.001f);
    }

    @Test public void systemUiAndCameraHideAndRestoreInExactUserStateWithZeroWidthMorph() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(200);
        layoutDockRoot();
        controller.stowDockForTest();
        advanceMs(300);
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());

        controller.onForegroundWindowChanged("com.android.systemui", "NotificationShade", false, false);
        controller.onOverlayEnvironmentChanged(true, false, false);
        advanceMs(200);
        View root = controller.debugRootView();
        assertNotNull(root);
        assertEquals(View.INVISIBLE, root.getVisibility());

        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        controller.onOverlayEnvironmentChanged(false, false, false);
        advanceMs(32);
        assertEquals(View.INVISIBLE, root.getVisibility());
        assertNull(getField(controller, "pillWidthAnimator"));

        advanceMs(280);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());
        assertNull(getField(controller, "pillWidthAnimator"));

        controller.onForegroundWindowChanged("ai.alphacompute.native.camera", "CameraActivity", false, false);
        advanceMs(200);
        assertEquals(View.INVISIBLE, root.getVisibility());

        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(240);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());

        FrameLayout ring = getField(controller, "pillRingFrame");
        assertNotNull(ring);
        assertEquals(1f, ring.getAlpha(), 0.001f);
        assertEquals(1f, ring.getScaleX(), 0.001f);
        assertEquals(1f, ring.getScaleY(), 0.001f);
        assertEquals(0f, ring.getTranslationY(), 0.001f);
    }

    // spec/app/assistant/dock.md, "Stowing leaves a small white pill wherever Ask Alpha draws its own dock"
    @Test public void stowedCapsuleRestoresTheBarFromTheTopEdgeOfItsFullTouchTarget() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(200);
        layoutDockRoot();
        controller.stowDockForTest();
        advanceMs(400);
        layoutDockRoot();

        float density = app.getResources().getDisplayMetrics().density;
        FrameLayout ring = getField(controller, "pillRingFrame");
        View pill = getField(controller, "pillContainer");
        assertEquals("Show Ask Alpha", pill.getContentDescription());
        assertTrue(pill.isClickable());
        assertEquals(Math.round(88 * density), pill.getWidth());
        assertEquals(Math.round(44 * density), pill.getHeight());
        assertEquals(pill.getHeight(), ring.getHeight());
        var capsule = (android.graphics.drawable.LayerDrawable) pill.getBackground();
        assertEquals(Math.round(64 * density), capsule.getLayerWidth(0));
        assertEquals(Math.round(20 * density), capsule.getLayerHeight(0));

        long time = android.os.SystemClock.uptimeMillis();
        float x = ring.getWidth() / 2f;
        var down = android.view.MotionEvent.obtain(time, time, android.view.MotionEvent.ACTION_DOWN, x, 0.5f, 0);
        var up = android.view.MotionEvent.obtain(time, time + 16, android.view.MotionEvent.ACTION_UP, x, 0.5f, 0);
        try {
            assertTrue(ring.dispatchTouchEvent(down));
            assertTrue(ring.dispatchTouchEvent(up));
        } finally {
            down.recycle();
            up.recycle();
        }
        advanceMs(400);
        layoutDockRoot();
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        assertEquals(Math.round(2 * density), ring.getPaddingTop());
        assertEquals(Math.round(2 * density), ring.getPaddingBottom());
    }

    @Test public void sameAnchorTransitionRetainsInPlaceWidthMorph() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(200);
        layoutDockRoot();
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());

        controller.stowDockForTest();
        advanceMs(16);

        assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());
        assertFalse(Boolean.TRUE.equals(getField(controller, "dockAnchorTransitionActive")));
        assertNotNull(getField(controller, "pillWidthAnimator"));

        advanceMs(300);
        controller.unstowDockForTest();
        advanceMs(16);
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        assertNotNull(getField(controller, "pillWidthAnimator"));
    }

    @Test public void rapidSystemUiBurstHidesAndRestoresCleanlyWithoutStaleSettle() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("ai.alphacompute.native.clock", "ClockActivity", false, false);
        advanceMs(200);
        layoutDockRoot();
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());

        controller.onOverlayEnvironmentChanged(true, false, false);
        advanceMs(200);
        View root = controller.debugRootView();
        assertNotNull(root);
        assertEquals(View.INVISIBLE, root.getVisibility());

        controller.onOverlayEnvironmentChanged(false, false, false);
        advanceMs(320);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, controller.currentWindowGravity());
        assertNull(getField(controller, "pillWidthAnimator"));
    }

    // spec/app/assistant/dock.md, "Stowing leaves a small white pill wherever Ask Alpha draws its own dock"
    @Test public void immediateKeyboardReturnUsesTheNewBottomRowAndDisconnectReleasesIt() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.example.reader", "ReaderActivity", false, false);
        advanceMs(200);
        layoutDockRoot();
        controller.stowDockForTest();
        advanceMs(400);
        layoutDockRoot();
        View root = controller.debugRootView();
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());

        controller.onOverlayEnvironmentChanged(false, true, false);
        advanceMs(16);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertTrue(controller.isExternalImeVisible());
        assertTrue((controller.currentWindowFlags() & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
        controller.onOverlayEnvironmentChanged(false, false, true);
        advanceMs(16);
        org.junit.Assert.assertSame(root, controller.debugRootView());
        assertFalse(controller.isExternalImeVisible());
        assertEquals(0, controller.currentWindowFlags() & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, controller.currentPlacement().yMarginDp());

        controller.onAccessibilityDisconnected();
        advanceMs(200);
        assertTrue(controller.isPillStowed());
        assertFalse(controller.hasBottomInteractiveControls());
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());
    }

    @Test public void canceledTransientEnvHideAvoidsSurfaceTeardownAndClearsPassThrough() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(200);
        layoutDockRoot();
        advanceMs(16);
        View root = controller.debugRootView();
        assertNotNull(root);
        assertEquals(View.VISIBLE, root.getVisibility());

        controller.onOverlayEnvironmentChanged(true, false, false);
        advanceMs(16);
        assertEquals(View.VISIBLE, root.getVisibility());
        android.view.WindowManager.LayoutParams hidingLp = getField(controller, "layoutParams");
        assertNotNull(hidingLp);
        assertTrue((hidingLp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);

        controller.onOverlayEnvironmentChanged(false, false, false);
        advanceMs(16);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertFalse(controller.isSystemOverlayHidden());
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        assertNotNull(lp);
        assertEquals(0, lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        advanceMs(200);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertFalse(controller.isSystemOverlayHidden());
    }

    // spec/agent/index.md, "Only Android's native control executor can post UI observations, poll queued operations, submit receipts, or fire native interrupts"
    @Test public void theRestingDockHearsAnOwnerTouchDuringAPhoneControlStep() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        AtomicReference<AlphaAccessibilityService> live = getStaticField(AlphaAccessibilityService.class, "LIVE");
        var touches = new AtomicInteger();
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(200);
        live.set(Robolectric.buildService(AlphaAccessibilityService.class).create().get());
        AlphaAccessibilityService.setControlListener(new AlphaAccessibilityService.ControlListener() {
            @Override public void onServiceStateChanged(boolean connected) {}
            @Override public void onForegroundChanged(String packageName, String activityName) {}
            @Override public void onPhysicalPreemption(String packageName) { touches.incrementAndGet(); }
            @Override public void onScreenOff() {}
        });
        try {
            assertTrue((controller.currentWindowFlags() & android.view.WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH) != 0);
            AlphaAccessibilityService.setActuationInProgress(true);
            long now = SystemClock.uptimeMillis();
            controller.debugRootView().dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_OUTSIDE, 0f, 0f, 0));
            assertEquals(1, touches.get());
        } finally {
            AlphaAccessibilityService.setActuationInProgress(false);
            AlphaAccessibilityService.setControlListener(null);
            live.set(null);
        }
    }

    @Test public void overviewViewportAndShadeBoundsRejectDiscoveryBounceAndEdgeGestureWindows() {
        assertFalse(ai.alphacompute.control.AlphaAccessibilityService.isSystemUiShadeBounds(
            new android.graphics.Rect(0, 0, 48, 2400),
            1080,
            2400
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isSystemUiShadeBounds(
            new android.graphics.Rect(0, 0, 1080, 1800),
            1080,
            2400
        ));
        assertFalse(ai.alphacompute.control.AlphaAccessibilityService.isOverviewMarkerInViewport(
            "com.android.launcher3:id/overview_panel",
            new android.graphics.Rect(0, 2380, 1080, 2500),
            1080,
            2400
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isOverviewMarkerInViewport(
            "com.android.launcher3:id/overview_panel",
            new android.graphics.Rect(0, 200, 1080, 2100),
            1080,
            2400
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isLauncherHomeWorkspaceMarker(
            "ai.alphacompute.launcher:id/workspace"
        ));
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.isExplicitRecentsActionMarker(
            "com.android.launcher3:id/action_screenshot",
            "Screenshot",
            null
        ));
        assertFalse(ai.alphacompute.control.AlphaAccessibilityService.isExplicitRecentsActionMarker(
            "com.android.launcher3:id/overview_panel",
            null,
            null
        ));

        android.view.accessibility.AccessibilityNodeInfo homeRoot = android.view.accessibility.AccessibilityNodeInfo.obtain();
        homeRoot.setVisibleToUser(true);
        homeRoot.setBoundsInScreen(new android.graphics.Rect(0, 0, 1080, 2400));
        android.view.accessibility.AccessibilityNodeInfo workspace = android.view.accessibility.AccessibilityNodeInfo.obtain();
        workspace.setVisibleToUser(true);
        workspace.setViewIdResourceName("ai.alphacompute.launcher:id/workspace");
        workspace.setBoundsInScreen(new android.graphics.Rect(0, 120, 1080, 2000));
        android.view.accessibility.AccessibilityNodeInfo bounceOverview = android.view.accessibility.AccessibilityNodeInfo.obtain();
        bounceOverview.setVisibleToUser(true);
        bounceOverview.setViewIdResourceName("ai.alphacompute.launcher:id/overview_panel");
        bounceOverview.setBoundsInScreen(new android.graphics.Rect(0, 1800, 1080, 2300));
        org.robolectric.Shadows.shadowOf(homeRoot).addChild(workspace);
        org.robolectric.Shadows.shadowOf(homeRoot).addChild(bounceOverview);
        assertFalse(ai.alphacompute.control.AlphaAccessibilityService.scanLauncherOverviewActive(
            homeRoot,
            96,
            1080,
            2400
        ));

        android.view.accessibility.AccessibilityNodeInfo recentsRoot = android.view.accessibility.AccessibilityNodeInfo.obtain();
        recentsRoot.setVisibleToUser(true);
        recentsRoot.setBoundsInScreen(new android.graphics.Rect(0, 0, 1080, 2400));
        android.view.accessibility.AccessibilityNodeInfo activeOverview = android.view.accessibility.AccessibilityNodeInfo.obtain();
        activeOverview.setVisibleToUser(true);
        activeOverview.setViewIdResourceName("ai.alphacompute.launcher:id/overview_panel");
        activeOverview.setBoundsInScreen(new android.graphics.Rect(0, 200, 1080, 2100));
        org.robolectric.Shadows.shadowOf(recentsRoot).addChild(activeOverview);
        assertTrue(ai.alphacompute.control.AlphaAccessibilityService.scanLauncherOverviewActive(
            recentsRoot,
            96,
            1080,
            2400
        ));
    }

    // spec/app/assistant/dock.md, "In the launcher, apps without their own bar use the compact pill except for the Browser, and Type or a swipe up raises Ask Alpha"
    @Test public void fallbackClearsOneBottomRowUntilTheForegroundIsConfirmed() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        layoutDockRoot();
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        assertEquals(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, lp.type);
        float density = app.getResources().getDisplayMetrics().density;
        int nav = getField(controller, "navBottomInsetPx");
        int rowDepth = Math.round((16 + 48) * density);
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, controller.currentPlacement().placement());
        assertFalse(controller.hasBottomInteractiveControls());
        assertEquals(nav + rowDepth, lp.y);

        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(16);
        assertNull(getField(controller, "pendingPlacementSettleTask"));
        assertNull(getField(controller, "dockYAnimator"));
        assertEquals(8, controller.currentPlacement().yMarginDp());
        assertEquals((int) getField(controller, "navBottomInsetPx") + Math.round(8 * density), lp.y);
        advanceMs(600);
        assertEquals(8, controller.currentPlacement().yMarginDp());
        controller.onAccessibilityDisconnected();
        advanceMs(600);
        assertFalse(controller.isPillStowed());
        assertFalse(controller.hasBottomInteractiveControls());
        int inset = getField(controller, "navBottomInsetPx");
        assertEquals(inset + rowDepth, lp.y);
        assertEquals(0, lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

        controller.onForegroundWindowChanged("", "", false, false);
        advanceMs(600);
        assertEquals((int) getField(controller, "navBottomInsetPx") + rowDepth, lp.y);
        controller.onForegroundWindowChanged("com.example.reader", "ReaderActivity", false, false);
        advanceMs(600);
        assertEquals(8, controller.currentPlacement().yMarginDp());
        org.junit.Assert.assertSame(lp, getField(controller, "layoutParams"));
        int finalInset = getField(controller, "navBottomInsetPx");
        assertEquals(finalInset + Math.round(8 * density), lp.y);
    }

    // spec/app/assistant/dock.md, "In the launcher, apps without their own bar use the compact pill except for the Browser, and Type or a swipe up raises Ask Alpha"
    @Test public void fixedPagerClearsImmediatelyAndLeavesNoGapOnTheNextApp() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        String pkg = "com.example.reader";
        controller.onForegroundWindowChanged(pkg, "ReaderActivity", false, false);
        advanceMs(200);
        layoutDockRoot();
        var controls = pagerControls(pkg);
        controller.onOverlayEnvironmentChanged(false, false, controls, null);
        advanceMs(32);
        var placed = controller.currentPlacement();
        assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, placed.placement());
        assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, placed.gravity());
        assertPagerClear(controls);
        assertFalse(controller.isPillStowed());
        controller.onForegroundWindowChanged("com.example.other", "OtherActivity", false, false);
        advanceMs(600);
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());
        controller.onOverlayEnvironmentChanged(false, false, controls, null);
        advanceMs(600);
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());
    }

    // spec/app/assistant/dock.md, "The dock holds the gesture under the finger, where it started, until when a click is ignored, the height the sheet was left at, whether the owner stowed Ask Alpha, and whether a drag left the bar or pill in place"
    @Test public void aPagerAppearingDuringADockGestureWaitsForRelease() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        String pkg = "com.example.reader";
        controller.onForegroundWindowChanged(pkg, "ReaderActivity", false, false);
        advanceMs(200);
        layoutDockRoot();
        android.widget.LinearLayout dock = getField(controller, "pillContainer");
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        int atDown = lp.y;
        var down = android.view.MotionEvent.obtain(1L, 1L, android.view.MotionEvent.ACTION_DOWN, 20f, 20f, 0);
        var cancel = android.view.MotionEvent.obtain(1L, 601L, android.view.MotionEvent.ACTION_CANCEL, 20f, 20f, 0);
        try {
            dock.onInterceptTouchEvent(down);
            advanceMs(64);
            assertEquals("initial layout moved the dock before the pager appeared", atDown, lp.y);
            var controls = pagerControls(pkg);
            controller.onOverlayEnvironmentChanged(false, false, controls, null);
            advanceMs(600);
            assertEquals("the new pager moved a held dock", atDown, lp.y);
            dispatchNavInset((int) getField(controller, "navBottomInsetPx") + 18);
            assertEquals("navigation inset moved the held wide bar", atDown, lp.y);
            dock.onInterceptTouchEvent(cancel);
            advanceMs(600);
            assertPagerClear(controls);
            assertFalse(controller.isPillStowed());
        } finally {
            down.recycle();
            cancel.recycle();
        }
    }

    @Test public void aQueuedLoweringAndNewNavigationInsetsCannotMoveAHeldDock() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        String pkg = "com.example.reader";
        controller.onForegroundWindowChanged(pkg, "ReaderActivity", false, false);
        advanceMs(200);
        layoutDockRoot();
        controller.stowDockForTest();
        advanceMs(300);
        var controls = pagerControls(pkg);
        controller.onOverlayEnvironmentChanged(false, false, controls, null);
        advanceMs(400);
        assertTrue(controller.isPillStowed());
        assertTrue(controller.hasBottomInteractiveControls());
        assertEquals(64, controller.currentPlacement().yMarginDp());
        assertTrue(controller.isRootVisible());
        assertTrue(controller.debugDockView().isLaidOut());
        assertFalse(AlphaOverlayMotion.isReducedMotion(app));
        android.widget.LinearLayout dock = getField(controller, "pillContainer");
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        int navBefore = getField(controller, "navBottomInsetPx");
        assertTrue(lp.y >= controls.topDepthPx());
        assertEquals(navBefore + Math.round(64 * app.getResources().getDisplayMetrics().density), lp.y);
        int[] atDown = {-1};
        var down = android.view.MotionEvent.obtain(1L, 1L, android.view.MotionEvent.ACTION_DOWN, 20f, 20f, 0);
        var cancel = android.view.MotionEvent.obtain(1L, 801L, android.view.MotionEvent.ACTION_CANCEL, 20f, 20f, 0);
        try {
            controller.onOverlayEnvironmentChanged(false, false, false);
            android.os.Handler queue = getField(controller, "mainHandler");
            queue.post(() -> {
                assertFalse("removal dispatched", controller.hasBottomInteractiveControls());
                assertNotNull("lowering queued", getField(controller, "pendingPlacementSettleTask"));
                atDown[0] = lp.y;
                dock.onInterceptTouchEvent(down);
                assertNull("lowering suspended", getField(controller, "pendingPlacementSettleTask"));
            });
            advanceMs(600);
            assertTrue("DOWN delivered", atDown[0] >= 0);
            assertEquals("scheduled placement", atDown[0], lp.y);
            assertEquals(64, controller.currentPlacement().yMarginDp());
            int oldNav = getField(controller, "navBottomInsetPx");
            dispatchNavInset(oldNav + 18);
            assertEquals("navigation inset", atDown[0], lp.y);
            dock.onInterceptTouchEvent(cancel);
            advanceMs(600);
            int nav = getField(controller, "navBottomInsetPx");
            assertTrue(controller.isPillStowed());
            assertEquals(8, controller.currentPlacement().yMarginDp());
            assertEquals(nav + Math.round(8 * app.getResources().getDisplayMetrics().density), lp.y);
        } finally {
            down.recycle();
            cancel.recycle();
        }
    }

    @Test public void cancellingAnEdgeDragRestoresTheOwnersPosition() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var saved = new AlphaDockLayoutPolicy.PersistedPosition(true, AlphaDockLayoutPolicy.SnappedEdge.END, 160);
        controller.saveCustomPosition(saved);
        assertEquals("edge before layout", saved, AlphaDockLayoutPolicy.load(app));
        advanceMs(400);
        layoutDockRoot();
        assertEquals("edge at DOWN", saved, AlphaDockLayoutPolicy.load(app));
        android.widget.LinearLayout dock = getField(controller, "pillContainer");
        var down = android.view.MotionEvent.obtain(10L, 10L, android.view.MotionEvent.ACTION_DOWN, 260f, 80f, 0);
        var move = android.view.MotionEvent.obtain(10L, 40L, android.view.MotionEvent.ACTION_MOVE, 60f, 80f, 0);
        var cancel = android.view.MotionEvent.obtain(10L, 60L, android.view.MotionEvent.ACTION_CANCEL, 10f, 80f, 0);
        try {
            dock.onInterceptTouchEvent(down);
            assertTrue(dock.onInterceptTouchEvent(move));
            assertTrue((boolean) getField(dock, "dragging"));
            dock.onInterceptTouchEvent(cancel);
            assertEquals("edge just after CANCEL", saved, AlphaDockLayoutPolicy.load(app));
            advanceMs(600);
            assertEquals("edge after settling", saved, AlphaDockLayoutPolicy.load(app));
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE, controller.currentPlacement().placement());
            assertEquals(Gravity.BOTTOM | Gravity.END, controller.currentWindowGravity());
            android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
            assertEquals(Math.round(AlphaDockLayoutPolicy.EDGE_MARGIN_DP * app.getResources().getDisplayMetrics().density), lp.x);
        } finally {
            down.recycle();
            move.recycle();
            cancel.recycle();
            controller.resetCustomPosition();
        }
    }

    @Test public void losingTheTouchToTheKeyboardOrSheetCannotFreezeTheNextDock() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        String pkg = "com.example.reader";
        controller.onForegroundWindowChanged(pkg, "ReaderActivity", false, false);
        advanceMs(300);
        for (boolean keyboard : new boolean[] {true, false}) {
            layoutDockRoot();
            android.widget.LinearLayout dock = getField(controller, "pillContainer");
            var down = android.view.MotionEvent.obtain(1L, 1L, android.view.MotionEvent.ACTION_DOWN, 20f, 20f, 0);
            try {
                dock.onInterceptTouchEvent(down);
                if (keyboard) {
                    controller.onOverlayEnvironmentChanged(false, true, false);
                    advanceMs(240);
                    assertTrue(controller.isExternalImeVisible());
                    assertFalse(controller.isRootVisible());
                    controller.onOverlayEnvironmentChanged(false, false, false);
                } else {
                    controller.expandFromAssist("widget", "", false);
                    advanceMs(200);
                    assertTrue(controller.isSheetExpanded());
                    controller.collapseToPill();
                }
                advanceMs(600);
                assertTrue(controller.isRootVisible());
                assertEquals(0, controller.currentWindowFlags() & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
                var controls = pagerControls(pkg);
                controller.onOverlayEnvironmentChanged(false, false, controls, null);
                advanceMs(64);
                assertPagerClear(controls);
                controller.onOverlayEnvironmentChanged(false, false, false);
                advanceMs(600);
                assertEquals(8, controller.currentPlacement().yMarginDp());
            } finally {
                down.recycle();
            }
        }
    }

    private void dispatchNavInset(int bottomPx) {
        var bars = android.graphics.Insets.of(0, 0, 0, bottomPx);
        controller.debugDockView().dispatchApplyWindowInsets(new android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.navigationBars(), bars)
            .setInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars(), bars).build());
        assertEquals(bottomPx, (int) getField(controller, "navBottomInsetPx"));
    }

    private ai.alphacompute.control.AlphaAccessibilityService.BottomControls pagerControls(String pkg) {
        float density = app.getResources().getDisplayMetrics().density;
        androidx.core.graphics.Insets display = getField(controller, "displayBars");
        int inset = display.bottom;
        return new ai.alphacompute.control.AlphaAccessibilityService.BottomControls(
            pkg, inset + Math.round(64 * density), inset + Math.round(16 * density));
    }

    private void assertPagerClear(ai.alphacompute.control.AlphaAccessibilityService.BottomControls controls) {
        float density = app.getResources().getDisplayMetrics().density;
        int inset = getField(controller, "navBottomInsetPx");
        assertTrue("reader row exceeds the fixed-controls range, top=" + controls.topDepthPx() + " nav=" + inset,
            controls.topDepthPx() <= inset + 136 * density);
        int rowDp = 0;
        while (inset + rowDp * density < controls.topDepthPx()) rowDp++;
        int expectedMarginDp = rowDp + 8;
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        assertTrue(lp.y >= controls.topDepthPx());
        assertEquals(expectedMarginDp, controller.currentPlacement().yMarginDp());
        assertEquals(inset + Math.round(expectedMarginDp * density), lp.y);
    }

    @Test public void clearanceSkipsAlreadyInsetButtonsAndTheOwnersChosenEdge() {
        var app = AlphaFloatingOverlayController.AppMode.STANDARD;
        var bar = AlphaDockLayoutPolicy.resolvePlacement(app, "com.example.reader", false,
            AlphaDockLayoutPolicy.PersistedPosition.DEFAULT);
        assertEquals(108, bar.clearControls(372, 282, 72, 3f).yMarginDp());
        assertEquals(bar, bar.clearControls(372, 312, 72, 3f));
        assertEquals(108, bar.clearControls(155, 131, 30, 1.25f).yMarginDp());
        assertEquals(bar, bar.clearControls(155, 132, 30, 1.25f));
        assertEquals(72, bar.clearControls(264, 120, 72, 3f).yMarginDp());
        var edge = AlphaDockLayoutPolicy.resolvePlacement(app, "com.example.reader", false,
            new AlphaDockLayoutPolicy.PersistedPosition(true, AlphaDockLayoutPolicy.SnappedEdge.END, 24));
        assertEquals(edge, edge.clearControls(264, 120, 72, 3f));
    }

    @Test public void stowedVerticalClearanceShiftGlidesWithoutAlphaBlinkOrCrossTransition() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.example.reader", "ReaderActivity", false, false);
        advanceMs(200);
        layoutDockRoot();

        controller.stowDockForTest();
        advanceMs(300);
        assertTrue(controller.isPillStowed());
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        assertNotNull(lp);
        int lowNavPx = getField(controller, "navBottomInsetPx");
        int lowMarginPx = lp.y - lowNavPx;
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, lowMarginPx);

        controller.onOverlayEnvironmentChanged(false, false, true);
        advanceMs(128);
        assertFalse(Boolean.TRUE.equals(getField(controller, "dockAnchorTransitionActive")));
        assertNotNull(getField(controller, "dockYAnimator"));
        FrameLayout ring = getField(controller, "pillRingFrame");
        assertNotNull(ring);
        assertEquals(1f, ring.getAlpha(), 0.001f);

        advanceMs(64);
        assertFalse(Boolean.TRUE.equals(getField(controller, "dockAnchorTransitionActive")));
        assertEquals(1f, ring.getAlpha(), 0.001f);

        advanceMs(300);
        assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, controller.currentPlacement().yMarginDp());
        assertEquals(64, AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP);
        int liftedNavPx = getField(controller, "navBottomInsetPx");
        assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, lp.y - liftedNavPx);
        assertEquals(1f, ring.getAlpha(), 0.001f);

        controller.onOverlayEnvironmentChanged(false, false, false);
        advanceMs(128);
        assertFalse(Boolean.TRUE.equals(getField(controller, "dockAnchorTransitionActive")));
        assertNotNull(getField(controller, "dockYAnimator"));
        assertEquals(1f, ring.getAlpha(), 0.001f);
        advanceMs(360);
        int finalNavPx = getField(controller, "navBottomInsetPx");
        assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, lp.y - finalNavPx);
        assertEquals(1f, ring.getAlpha(), 0.001f);
    }

    @Test public void stowedDownwardDragKeepsPillAnchoredWithoutTranslationJiggle() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(200);
        layoutDockRoot();
        controller.stowDockForTest();
        advanceMs(300);
        assertTrue(controller.isPillStowed());

        View root = controller.debugRootView();
        FrameLayout ring = getField(controller, "pillRingFrame");
        assertNotNull(root);
        assertNotNull(ring);
        assertEquals(0f, ring.getTranslationY(), 0.001f);

        long downTime = 1000L;
        android.view.MotionEvent down = android.view.MotionEvent.obtain(downTime, downTime, android.view.MotionEvent.ACTION_DOWN, 540f, 2200f, 0);
        android.view.MotionEvent move = android.view.MotionEvent.obtain(downTime, downTime + 32L, android.view.MotionEvent.ACTION_MOVE, 540f, 2260f, 0);
        android.view.MotionEvent up = android.view.MotionEvent.obtain(downTime, downTime + 64L, android.view.MotionEvent.ACTION_UP, 540f, 2260f, 0);
        root.dispatchTouchEvent(down);
        root.dispatchTouchEvent(move);
        assertEquals(0f, ring.getTranslationY(), 0.001f);
        root.dispatchTouchEvent(up);
        down.recycle();
        move.recycle();
        up.recycle();
        advanceMs(160);
        assertTrue(controller.isPillStowed());
        assertEquals(0f, ring.getTranslationY(), 0.001f);
    }

    // spec/app/assistant/dock.md, "In the launcher, apps without their own bar use the compact pill except for the Browser, and Type or a swipe up raises Ask Alpha"
    @Test public void movingDockNeverCountsItsWindowOffsetAsAnotherNavigationInset() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        layoutDockRoot();
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        androidx.core.graphics.Insets bars = getField(controller, "displayBars");
        int restingY = lp.y;
        assertTrue(restingY > bars.bottom);
        for (int frame = 0; frame < 4; frame++) {
            var relative = android.graphics.Insets.of(0, 0, 0, lp.y);
            int navigation = android.view.WindowInsets.Type.navigationBars();
            controller.debugRootView().dispatchApplyWindowInsets(new android.view.WindowInsets.Builder()
                .setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, 280, 0, 0))
                .setInsets(navigation, relative)
                .setInsetsIgnoringVisibility(navigation, relative)
                .build());
            advanceMs(16);
            assertEquals(bars.top, (int) getField(controller, "statusTopInsetPx"));
            assertEquals(bars.bottom, (int) getField(controller, "navBottomInsetPx"));
            assertEquals(restingY, lp.y);
        }
    }

    @Test public void stowOverAppBarGlidesYAndMorphsWithoutRootMinimumWidthPop() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("com.example.chat", "ChatActivity", false, false);
        controller.onOverlayEnvironmentChanged(false, false, true);
        advanceMs(200);
        layoutDockRoot();

        View root = controller.debugRootView();
        FrameLayout ring = getField(controller, "pillRingFrame");
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        assertNotNull(root);
        assertNotNull(ring);
        assertNotNull(lp);
        int startY = lp.y;
        assertNull(getField(controller, "dockYAnimator"));
        assertEquals((int) getField(controller, "navBottomInsetPx")
            + Math.round(8 * app.getResources().getDisplayMetrics().density), startY);
        ring.setTranslationY(12f);

        controller.stowDockForTest();
        assertEquals(0, root.getMinimumWidth());
        assertNotNull(getField(controller, "pillWidthAnimator"));
        assertNotNull(getField(controller, "dockYAnimator"));
        assertEquals(startY, lp.y);

        advanceMs(64);
        assertEquals(0, root.getMinimumWidth());
        assertTrue(lp.y > startY);
        assertTrue(ring.getTranslationY() > 0f && ring.getTranslationY() < 12f);
        assertEquals(1f, ring.getAlpha(), 0.001f);

        advanceMs(300);
        assertEquals(0, root.getMinimumWidth());
        assertNull(getField(controller, "pillWidthAnimator"));
        assertNull(getField(controller, "dockYAnimator"));
        assertEquals(0f, ring.getTranslationY(), 0.001f);
        assertTrue(lp.y > startY);
        assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, controller.currentPlacement().yMarginDp());
    }

    @Test public void systemSheetEnvHideSurvivesUnderlyingAppForegroundEventAndRestoresCleanlyOnDismiss() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("ai.alphacompute.native.telegram", "TelegramActivity", false, false);
        advanceMs(200);
        layoutDockRoot();
        View root = controller.debugRootView();
        assertNotNull(root);
        assertEquals(View.VISIBLE, root.getVisibility());

        controller.onOverlayEnvironmentChanged(true, false, false);
        advanceMs(200);
        assertTrue(controller.isSystemOverlayHidden());
        assertEquals(View.INVISIBLE, root.getVisibility());
        android.view.WindowManager.LayoutParams hiddenLp = getField(controller, "layoutParams");
        assertNotNull(hiddenLp);
        assertTrue((hiddenLp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);

        controller.onForegroundWindowChanged("ai.alphacompute.native.telegram", "TelegramActivity", false, false);
        advanceMs(200);
        assertTrue(controller.isSystemOverlayHidden());
        assertEquals(View.INVISIBLE, root.getVisibility());

        controller.onOverlayEnvironmentChanged(false, false, false);
        advanceMs(320);
        assertFalse(controller.isSystemOverlayHidden());
        assertEquals(View.VISIBLE, root.getVisibility());
        android.view.WindowManager.LayoutParams restoredLp = getField(controller, "layoutParams");
        assertNotNull(restoredLp);
        assertEquals(0, restoredLp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
    }

    @Test public void accessibilityDisconnectClearsActiveSystemSheetHideWithoutStuckOverlay() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("ai.alphacompute.native.telegram", "TelegramActivity", false, false);
        advanceMs(200);
        layoutDockRoot();
        View root = controller.debugRootView();
        assertNotNull(root);
        assertEquals(View.VISIBLE, root.getVisibility());

        controller.onOverlayEnvironmentChanged(true, false, false);
        advanceMs(200);
        assertTrue(controller.isSystemOverlayHidden());
        assertEquals(View.INVISIBLE, root.getVisibility());

        controller.onAccessibilityDisconnected();
        advanceMs(64);
        assertFalse(controller.isSystemOverlayHidden());
        assertEquals(View.VISIBLE, root.getVisibility());
    }

    @Test public void landscapeFallbackDockAnchorsAtBottomInsteadOfMiddleWhilePortraitPreservesClearance() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        Configuration cfg = app.getResources().getConfiguration();
        DisplayMetrics dm = app.getResources().getDisplayMetrics();
        int origOrientation = cfg.orientation;
        int origW = dm.widthPixels;
        int origH = dm.heightPixels;
        try {
            // Portrait fallback without Accessibility reserves BOTTOM_NAV_CLEARANCE_DP (64dp).
            cfg.orientation = Configuration.ORIENTATION_PORTRAIT;
            dm.widthPixels = 1080;
            dm.heightPixels = 2424;
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(controller, "onDisplayConfigurationChanged");
            advanceMs(32);
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, controller.currentPlacement().yMarginDp());

            // Rotating to landscape anchors the dock cleanly at DEFAULT_BOTTOM_MARGIN_DP (8dp) instead of mid-screen.
            cfg.orientation = Configuration.ORIENTATION_LANDSCAPE;
            dm.widthPixels = 2424;
            dm.heightPixels = 1080;
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(controller, "onDisplayConfigurationChanged");
            advanceMs(32);
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, controller.currentPlacement().yMarginDp());
        } finally {
            cfg.orientation = origOrientation;
            dm.widthPixels = origW;
            dm.heightPixels = origH;
        }
    }

    // spec/app/assistant/dock.md, "In the launcher, apps without their own bar use the compact pill except for the Browser, and Type or a swipe up raises Ask Alpha"
    @Test public void signedNativeForegroundVisitRestoresNormalFallbackPlacementAndReleasesOnPauseClearOrDeath() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.detachFallbackService(app);
        advanceMs(32);
        controller = null;

        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        var shared = AlphaFloatingOverlayController.shared(app);
        Signature coreSig = new Signature(new byte[] {0x41, 0x4C, 0x50, 0x48});
        String signal = "ai.alphacompute.native.signal";
        String telegram = "ai.alphacompute.native.telegram";
        String browser = AlphaIpcContract.NATIVE_BROWSER_PACKAGE;
        int signalUid = 23_101;
        int telegramUid = 23_102;
        int browserUid = 23_103;
        installSignedCaller(app.getPackageName(), coreSig, -1);
        installSignedCaller(signal, coreSig, signalUid);
        installSignedCaller(telegram, coreSig, telegramUid);
        installSignedCaller(browser, coreSig, browserUid);

        try {
            IAlphaContextRegistry registry = bindRegistry(registryHost.get());
            AlphaContextRegistryService.clearResident();
            shared.onAccessibilityDisconnected();
            shared.resetCustomPosition();
            shared.attachFallbackService(app);
            advanceMs(64);
            layoutDockView(shared);

            float density = app.getResources().getDisplayMetrics().density;
            int nav = getField(shared, "navBottomInsetPx");
            int reservedY = nav + Math.round(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP * density);
            int normalY = nav + Math.round(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP * density);
            android.view.WindowManager.LayoutParams lp = getField(shared, "layoutParams");
            assertEquals(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, lp.type);
            assertFalse(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());
            assertEquals(reservedY, lp.y);

            // Multi-package UID or unscoped publishContext cannot drop fallback bottom-row clearance.
            var packages = Shadows.shadowOf(app.getPackageManager());
            packages.setPackagesForUid(signalUid, signal, "com.example.spoof");
            ShadowBinder.setCallingUid(signalUid);
            long t0 = SystemClock.elapsedRealtimeNanos();
            assertFalse(registry.publishForegroundContext(new Binder(), t0, "signal", "/chat/1", "{}", false, 30_000L));
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());

            packages.setPackagesForUid(signalUid, signal);
            registry.publishContext("signal", "/chat/unscoped", "{}", false, 30_000L);
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());

            // Signed Signal foreground visit restores normal placement below Signal's composer.
            var signalToken = new Binder();
            long t1 = SystemClock.elapsedRealtimeNanos();
            ShadowBinder.setCallingUid(signalUid);
            assertTrue(registry.publishForegroundContext(signalToken, t1, "signal", "/chat/1", "{}", false, 30_000L));
            advanceMs(48);
            assertTrue(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, shared.currentPlacement().placement());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            assertEquals(normalY, lp.y);

            // Switching directly to signed Telegram keeps normal placement and rejects Signal's stale clear.
            var telegramToken = new Binder();
            long t2 = SystemClock.elapsedRealtimeNanos();
            ShadowBinder.setCallingUid(telegramUid);
            assertTrue(registry.publishForegroundContext(telegramToken, t2, "telegram", "/chat/2", "{}", false, 30_000L));
            ShadowBinder.setCallingUid(signalUid);
            assertFalse(registry.clearForegroundContext(signalToken, t1, true));
            advanceMs(48);
            assertTrue(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            assertEquals(normalY, lp.y);

            // Pausing/withdrawing context restores fallback clearance; republishing on the same visit drops back down.
            ShadowBinder.setCallingUid(telegramUid);
            assertTrue(registry.clearForegroundContext(telegramToken, t2, false));
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());
            assertEquals(reservedY, lp.y);

            assertTrue(registry.publishForegroundContext(telegramToken, t2, "telegram", "/chat/2", "{}", false, 30_000L));
            advanceMs(48);
            assertTrue(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            assertEquals(normalY, lp.y);

            // Releasing the visit restores fallback clearance for unknown third-party apps.
            assertTrue(registry.clearForegroundContext(telegramToken, t2, true));
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());
            assertEquals(reservedY, lp.y);

            // Process death releases the visit and restores fallback clearance immediately.
            var dyingSignal = new Binder() {
                boolean alive = true;

                @Override public boolean isBinderAlive() {
                    return alive;
                }
            };
            long t3 = SystemClock.elapsedRealtimeNanos();
            ShadowBinder.setCallingUid(signalUid);
            assertTrue(registry.publishForegroundContext(dyingSignal, t3, "signal", "/chat/3", "{}", false, 30_000L));
            advanceMs(48);
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            dyingSignal.alive = false;
            Shadows.shadowOf(dyingSignal).getDeathRecipients().forEach(IBinder.DeathRecipient::binderDied);
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());
            assertEquals(reservedY, lp.y);

            // Signed Browser visit confirms foreground even before page publication (Browser Home / private tab).
            var browserSource = new StubBrowserPageSource();
            long t4 = SystemClock.elapsedRealtimeNanos();
            ShadowBinder.setCallingUid(browserUid);
            assertTrue(registry.registerBrowserVisit(browserSource, t4));
            advanceMs(48);
            assertTrue(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            assertEquals(normalY, lp.y);

            assertTrue(registry.clearBrowserContext(browserSource, false));
            advanceMs(48);
            assertTrue(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());

            assertTrue(registry.clearBrowserContext(browserSource, true));
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());
            assertEquals(reservedY, lp.y);

            // Disconnecting Accessibility while Signal holds a live signed visit keeps normal placement until Signal leaves.
            var steadySignal = new Binder();
            long t5 = SystemClock.elapsedRealtimeNanos();
            ShadowBinder.setCallingUid(signalUid);
            assertTrue(registry.publishForegroundContext(steadySignal, t5, "signal", "/chat/4", "{}", false, 30_000L));
            shared.onForegroundWindowChanged(signal, "SignalActivity", false, false);
            advanceMs(48);
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            shared.onAccessibilityDisconnected();
            advanceMs(64);
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            assertEquals(normalY, lp.y);
            ShadowBinder.setCallingUid(signalUid);
            assertTrue(registry.clearForegroundContext(steadySignal, t5, true));
            advanceMs(48);
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());
            assertEquals(reservedY, lp.y);
        } finally {
            ShadowBinder.reset();
            AlphaContextRegistryService.clearResident();
            registryHost.destroy();
            shared.resetCustomPosition();
            shared.detachFallbackService(app);
            advanceMs(48);
        }
    }

    // spec/app/assistant/dock.md, "In the launcher, apps without their own bar use the compact pill except for the Browser, and Type or a swipe up raises Ask Alpha"
    @Test public void signedForegroundVisitPreservesManualStowEdgeCommsBarAndHeldDockTouch() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.detachFallbackService(app);
        advanceMs(32);
        controller = null;

        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        var shared = AlphaFloatingOverlayController.shared(app);
        Signature coreSig = new Signature(new byte[] {0x41, 0x4C, 0x50, 0x48});
        String signal = "ai.alphacompute.native.signal";
        String messages = "ai.alphacompute.native.messages";
        int signalUid = 23_201;
        int messagesUid = 23_202;
        installSignedCaller(app.getPackageName(), coreSig, -1);
        installSignedCaller(signal, coreSig, signalUid);
        installSignedCaller(messages, coreSig, messagesUid);

        try {
            IAlphaContextRegistry registry = bindRegistry(registryHost.get());
            AlphaContextRegistryService.clearResident();
            shared.onAccessibilityDisconnected();
            shared.resetCustomPosition();
            shared.attachFallbackService(app);
            advanceMs(64);
            layoutDockView(shared);

            float density = app.getResources().getDisplayMetrics().density;
            int nav = getField(shared, "navBottomInsetPx");
            int reservedY = nav + Math.round(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP * density);
            int normalY = nav + Math.round(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP * density);
            android.view.WindowManager.LayoutParams lp = getField(shared, "layoutParams");
            assertEquals(reservedY, lp.y);

            // Manual stow keeps STOWED_PILL at 8dp while Signal enters and leaves.
            shared.stowDockForTest();
            advanceMs(360);
            assertTrue(shared.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            var s1 = new Binder();
            long t1 = SystemClock.elapsedRealtimeNanos();
            ShadowBinder.setCallingUid(signalUid);
            assertTrue(registry.publishForegroundContext(s1, t1, "signal", "/chat/1", "{}", false, 30_000L));
            advanceMs(48);
            assertTrue(shared.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, shared.currentPlacement().placement());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            assertTrue(registry.clearForegroundContext(s1, t1, true));
            advanceMs(48);
            assertTrue(shared.isPillStowed());
            shared.unstowDockForTest();
            advanceMs(360);
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());

            // Saved side edge keeps edge placement across signed foreground reports.
            var savedEdge = new AlphaDockLayoutPolicy.PersistedPosition(true, AlphaDockLayoutPolicy.SnappedEdge.END, 160);
            shared.saveCustomPosition(savedEdge);
            advanceMs(360);
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE, shared.currentPlacement().placement());
            var s2 = new Binder();
            long t2 = SystemClock.elapsedRealtimeNanos();
            ShadowBinder.setCallingUid(signalUid);
            assertTrue(registry.publishForegroundContext(s2, t2, "signal", "/chat/2", "{}", false, 30_000L));
            advanceMs(48);
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE, shared.currentPlacement().placement());
            assertEquals(160, shared.currentPlacement().yMarginDp());
            assertTrue(registry.clearForegroundContext(s2, t2, true));
            advanceMs(48);
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE, shared.currentPlacement().placement());
            shared.resetCustomPosition();
            advanceMs(360);
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());

            // Signed communications app bar keeps stowed pill at 64dp and drops to 8dp when owner unstows.
            var msgBar = new Binder();
            var msgCtx = new Binder();
            long t3 = SystemClock.elapsedRealtimeNanos();
            ShadowBinder.setCallingUid(messagesUid);
            registry.setForegroundAppBar(msgBar, t3, true);
            assertTrue(registry.publishForegroundContext(msgCtx, t3, "messages", "/thread/1", "{}", false, 30_000L));
            advanceMs(360);
            assertTrue(shared.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL, shared.currentPlacement().placement());
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());
            shared.unstowDockForTest();
            advanceMs(360);
            assertFalse(shared.isPillStowed());
            assertEquals(AlphaDockLayoutPolicy.DockPlacement.BOTTOM_WIDE_BAR, shared.currentPlacement().placement());
            assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
            assertEquals(normalY, lp.y);
            ShadowBinder.setCallingUid(messagesUid);
            registry.setForegroundAppBar(msgBar, t3, false);
            assertTrue(registry.clearForegroundContext(msgCtx, t3, true));
            advanceMs(64);
            assertEquals(AlphaDockLayoutPolicy.BOTTOM_NAV_CLEARANCE_DP, shared.currentPlacement().yMarginDp());
            assertEquals(reservedY, lp.y);

            // Live finger touch holds dock Y steady while signed foreground arrives and settles on release.
            android.widget.LinearLayout dock = getField(shared, "pillContainer");
            var down = android.view.MotionEvent.obtain(10L, 10L, android.view.MotionEvent.ACTION_DOWN, 20f, 20f, 0);
            var cancel = android.view.MotionEvent.obtain(10L, 80L, android.view.MotionEvent.ACTION_CANCEL, 20f, 20f, 0);
            try {
                dock.onInterceptTouchEvent(down);
                var s3 = new Binder();
                long t4 = SystemClock.elapsedRealtimeNanos();
                ShadowBinder.setCallingUid(signalUid);
                assertTrue(registry.publishForegroundContext(s3, t4, "signal", "/chat/held", "{}", false, 30_000L));
                advanceMs(64);
                assertEquals("signed foreground moved a held dock", reservedY, lp.y);
                dock.onInterceptTouchEvent(cancel);
                advanceMs(400);
                assertEquals(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP, shared.currentPlacement().yMarginDp());
                assertEquals(normalY, lp.y);
                ShadowBinder.setCallingUid(signalUid);
                assertTrue(registry.clearForegroundContext(s3, t4, true));
                advanceMs(64);
                assertEquals(reservedY, lp.y);
            } finally {
                down.recycle();
                cancel.recycle();
            }
        } finally {
            ShadowBinder.reset();
            AlphaContextRegistryService.clearResident();
            registryHost.destroy();
            shared.resetCustomPosition();
            shared.detachFallbackService(app);
            advanceMs(48);
        }
    }

    @Test public void intentResolverSharesheetHidesDockWithoutFlickerAndRestoresCleanly() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.onForegroundWindowChanged("ai.alphacompute.native.messages", "MessagesActivity", false, false);
        advanceMs(200);
        layoutDockRoot();
        View root = controller.debugRootView();
        assertNotNull(root);
        assertEquals(View.VISIBLE, root.getVisibility());

        // Android 14–17 Sharesheet hides synchronously on foreground change before environment polling finishes.
        controller.onForegroundWindowChanged(
            "com.android.intentresolver",
            "com.android.intentresolver.ChooserActivityLauncher",
            false,
            false
        );
        advanceMs(16);
        assertEquals(View.INVISIBLE, root.getVisibility());
        assertTrue(controller.isSystemOverlayHidden());
        assertFalse(controller.isSensitiveHidden());
        android.view.WindowManager.LayoutParams lp = getField(controller, "layoutParams");
        assertNotNull(lp);
        assertTrue((lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);

        // Matching environment signal keeps it hidden with zero flicker; returning to Messages restores after env clears.
        controller.onOverlayEnvironmentChanged(true, false, false);
        advanceMs(64);
        assertEquals(View.INVISIBLE, root.getVisibility());

        controller.onForegroundWindowChanged("ai.alphacompute.native.messages", "MessagesActivity", false, false);
        advanceMs(32);
        assertEquals("must stay hidden until chooser window clears", View.INVISIBLE, root.getVisibility());

        controller.onOverlayEnvironmentChanged(false, false, false);
        advanceMs(32);
        assertEquals(View.INVISIBLE, root.getVisibility());
        advanceMs(280);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertFalse(controller.isSystemOverlayHidden());
        assertEquals(0, lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

        // Translucent chooser dismissal via environment-only window change (no new foreground event) never sticks hidden.
        controller.onForegroundWindowChanged(
            "com.android.intentresolver",
            "com.android.intentresolver.ChooserActivity",
            false,
            false
        );
        controller.onOverlayEnvironmentChanged(true, false, false);
        advanceMs(64);
        assertEquals(View.INVISIBLE, root.getVisibility());
        controller.onOverlayEnvironmentChanged(false, false, false);
        advanceMs(320);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertFalse(controller.isSystemOverlayHidden());

        // Returning directly to Home (without envSystemOverlayHidden) restores cleanly, and Google IntentResolver hides too.
        controller.onForegroundWindowChanged(
            "com.google.android.intentresolver",
            "com.android.intentresolver.ChooserActivityLauncher",
            false,
            false
        );
        advanceMs(16);
        assertEquals(View.INVISIBLE, root.getVisibility());
        assertTrue(controller.isSystemOverlayHidden());
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        advanceMs(240);
        assertEquals(View.VISIBLE, root.getVisibility());
        assertFalse(controller.isSystemOverlayHidden());
    }

    @Test public void fallbackDockWithoutAccessibilityHidesOnSignedSystemShareSheetAndRestoresOnReleaseSupersedeOrDeath()
        throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        controller.detachFallbackService(app);
        advanceMs(32);
        controller = null;

        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        var shared = AlphaFloatingOverlayController.shared(app);
        Signature coreSig = new Signature(new byte[] {0x41, 0x4C, 0x50, 0x48});
        String browser = AlphaIpcContract.NATIVE_BROWSER_PACKAGE;
        String notes = "ai.alphacompute.native.notes";
        int browserUid = 23_201;
        int notesUid = 23_202;
        installSignedCaller(app.getPackageName(), coreSig, -1);
        installSignedCaller(browser, coreSig, browserUid);
        installSignedCaller(notes, coreSig, notesUid);

        try {
            IAlphaContextRegistry registry = bindRegistry(registryHost.get());
            AlphaContextRegistryService.clearResident();
            shared.onAccessibilityDisconnected();
            shared.resetCustomPosition();
            shared.attachFallbackService(app);
            advanceMs(64);
            layoutDockView(shared);

            View root = shared.debugRootView();
            assertNotNull(root);
            android.view.WindowManager.LayoutParams lp = getField(shared, "layoutParams");
            assertEquals(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, lp.type);

            // Signed Browser foreground visit is active and dock is visible.
            var browserVisit = new StubBrowserPageSource();
            ShadowBinder.setCallingUid(browserUid);
            long tBrowser = SystemClock.elapsedRealtimeNanos();
            assertTrue(registry.registerBrowserVisit(browserVisit, tBrowser));
            advanceMs(48);
            assertEquals(View.VISIBLE, root.getVisibility());
            assertFalse(shared.isSystemOverlayHidden());
            assertEquals(0, lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            // Multi-package shared UID cannot hide the dock via setForegroundSystemSheet.
            var packages = Shadows.shadowOf(app.getPackageManager());
            packages.setPackagesForUid(browserUid, browser, "com.example.spoof");
            long tSpoof = SystemClock.elapsedRealtimeNanos();
            registry.setForegroundSystemSheet(new Binder(), tSpoof, true);
            advanceMs(32);
            assertFalse(AlphaContextRegistryService.hasForegroundSystemSheet());
            assertEquals(View.VISIBLE, root.getVisibility());
            packages.setPackagesForUid(browserUid, browser);

            // Signed Browser opens Android Sharesheet (pausing Browser without Accessibility): dock hides pass-through.
            advanceMs(2);
            var sheetToken = new Binder();
            long tSheet1 = SystemClock.elapsedRealtimeNanos();
            registry.setForegroundSystemSheet(sheetToken, tSheet1, true);
            assertTrue(registry.clearBrowserContext(browserVisit, true));
            advanceMs(48);
            assertTrue(AlphaContextRegistryService.hasForegroundSystemSheet());
            assertTrue(shared.isSystemOverlayHidden());
            assertEquals(View.INVISIBLE, root.getVisibility());
            assertTrue((lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);

            // Wrong token / wrong package cannot release Browser's active Sharesheet hold.
            ShadowBinder.setCallingUid(notesUid);
            registry.setForegroundSystemSheet(sheetToken, tSheet1, false);
            advanceMs(32);
            assertTrue(AlphaContextRegistryService.hasForegroundSystemSheet());
            assertEquals(View.INVISIBLE, root.getVisibility());

            // Browser resumes after Sharesheet dismissal -> releases hold -> dock reappears cleanly.
            ShadowBinder.setCallingUid(browserUid);
            registry.setForegroundSystemSheet(sheetToken, tSheet1, false);
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasForegroundSystemSheet());
            assertFalse(shared.isSystemOverlayHidden());
            assertEquals(View.VISIBLE, root.getVisibility());
            assertEquals(0, lp.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            // Stale sheetId is rejected.
            registry.setForegroundSystemSheet(new Binder(), tSheet1, true);
            advanceMs(32);
            assertFalse(AlphaContextRegistryService.hasForegroundSystemSheet());

            // Picking another signed Alpha app from the Sharesheet supersedes and clears Browser's hold.
            advanceMs(2);
            var sheetToken2 = new Binder();
            long tSheet2 = SystemClock.elapsedRealtimeNanos();
            registry.setForegroundSystemSheet(sheetToken2, tSheet2, true);
            advanceMs(32);
            assertEquals(View.INVISIBLE, root.getVisibility());

            advanceMs(2);
            ShadowBinder.setCallingUid(notesUid);
            long tNotes = SystemClock.elapsedRealtimeNanos();
            assertTrue(registry.publishForegroundContext(new Binder(), tNotes, "notes", "/share", "{}", false, 30_000L));
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasForegroundSystemSheet());
            assertFalse(shared.isSystemOverlayHidden());
            assertEquals(View.VISIBLE, root.getVisibility());

            // Binder death on the sheet owner automatically releases the hold and restores the dock.
            advanceMs(2);
            ShadowBinder.setCallingUid(browserUid);
            final boolean[] alive = {true};
            final IBinder.DeathRecipient[] linked = {null};
            var dyingToken = new Binder() {
                @Override public boolean isBinderAlive() {
                    return alive[0];
                }

                @Override public void linkToDeath(DeathRecipient recipient, int flags) {
                    linked[0] = recipient;
                }
            };
            long tSheet3 = SystemClock.elapsedRealtimeNanos();
            registry.setForegroundSystemSheet(dyingToken, tSheet3, true);
            advanceMs(32);
            assertTrue(AlphaContextRegistryService.hasForegroundSystemSheet());
            assertEquals(View.INVISIBLE, root.getVisibility());

            alive[0] = false;
            assertNotNull(linked[0]);
            linked[0].binderDied();
            advanceMs(48);
            assertFalse(AlphaContextRegistryService.hasForegroundSystemSheet());
            assertEquals(View.VISIBLE, root.getVisibility());
        } finally {
            AlphaContextRegistryService.clearResident();
            shared.detachFallbackService(app);
            registryHost.destroy();
            advanceMs(32);
        }
    }

    private static final class StubBrowserPageSource extends IAlphaBrowserPageSource.Stub {
        @Override public void readPage(String owner, long epoch, String tab, String revision, String url,
            IAlphaBrowserPageReply reply) {}
        @Override public void bindTabs(String owner, long epoch, long deadlineMs, String ticket, String tab,
            String revision, IAlphaActionCallback reply) {}
        @Override public void changeTab(long deadlineMs, String ticket, String operation, String target,
            boolean privateTab, boolean commit, IAlphaActionCallback reply) {}
        @Override public void controlPage(String owner, long epoch, long deadlineMs, String ticket, String tabId,
            String revision, String commandJson, IAlphaActionCallback reply) {}
    }

    private static IAlphaContextRegistry bindRegistry(AlphaContextRegistryService registryService) {
        IBinder service = registryService.onBind(new Intent(AlphaIpcContract.ACTION_CONTEXT_REGISTRY));
        return IAlphaContextRegistry.Stub.asInterface(new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
                return service.transact(code, data, reply, flags);
            }
        });
    }

    @SuppressWarnings("deprecation")
    private void installSignedCaller(String packageName, Signature signature, int uid) {
        var packages = Shadows.shadowOf(app.getPackageManager());
        PackageInfo info;
        if (packageName.equals(app.getPackageName())) {
            info = packages.getInternalMutablePackageInfo(packageName);
        } else {
            info = new PackageInfo();
            info.packageName = packageName;
            info.applicationInfo = new ApplicationInfo();
            info.applicationInfo.packageName = packageName;
            info.applicationInfo.uid = uid;
        }
        info.signatures = new Signature[] {signature};
        info.signingInfo = new SigningInfo();
        Shadows.shadowOf(info.signingInfo).setSignatures(info.signatures);
        if (!packageName.equals(app.getPackageName())) {
            packages.installPackage(info);
            packages.setPackagesForUid(uid, packageName);
        }
    }

    private static void layoutDockView(AlphaFloatingOverlayController target) {
        View root = target.debugRootView();
        assertNotNull(root);
        int widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST);
        root.measure(widthSpec, heightSpec);
        root.layout(0, 0, Math.max(1, root.getMeasuredWidth()), Math.max(1, root.getMeasuredHeight()));
        assertTrue(root.isLaidOut());
    }

    private void layoutDockRoot() {
        View root = controller.debugRootView();
        assertNotNull(root);
        int widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST);
        root.measure(widthSpec, heightSpec);
        root.layout(0, 0, Math.max(1, root.getMeasuredWidth()), Math.max(1, root.getMeasuredHeight()));
        assertTrue(root.isLaidOut());
    }

    private static void advanceMs(long millis) {
        long remaining = millis;
        while (remaining > 0L) {
            long step = Math.min(16L, remaining);
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(step));
            remaining -= step;
        }
    }
}

package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.util.ReflectionHelpers.getField;

import ai.alphacompute.alphaphone.BuildConfig;
import android.app.Application;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import java.time.Duration;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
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
        controller = AlphaFloatingOverlayController.shared(app);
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

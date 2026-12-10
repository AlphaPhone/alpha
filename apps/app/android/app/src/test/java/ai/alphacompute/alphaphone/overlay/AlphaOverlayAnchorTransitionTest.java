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

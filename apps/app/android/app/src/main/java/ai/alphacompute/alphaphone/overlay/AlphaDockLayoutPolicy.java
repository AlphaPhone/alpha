package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import java.util.Locale;
import java.util.Set;

/**
 * User-owned dock placement and drag-reposition persistence policy.
 * Keeps the Ask Alpha dock horizontally centered at the bottom across Home and apps without
 * automatic tucking or moving to the side. A fixed row of buttons can lift the resting bar. Only transitions between the wide
 * bar, centered 3-icon compact pill, or custom user-dragged edge when the user explicitly swipes
 * or drags it (or during active voice/control sessions). Swiped down, Ask Alpha is stowed as a small white pill,
 * lifted clear of an app's own bottom bar or bottom controls so they stay usable.
 */
final class AlphaDockLayoutPolicy {
    static final String PREFS_NAME = "alpha_overlay_dock_position";
    static final String KEY_HAS_CUSTOM = "has_custom_position";
    static final String KEY_EDGE = "snapped_edge";
    static final String KEY_Y_OFFSET_DP = "y_offset_dp";

    static final int BOTTOM_NAV_CLEARANCE_DP = AlphaIpcContract.DOCK_APP_BAR_CLEARANCE_DP;
    static final int EDGE_MARGIN_DP = 12;
    static final int CAMERA_TOP_MARGIN_DP = 76;
    static final int DEFAULT_BOTTOM_MARGIN_DP = AlphaIpcContract.DOCK_BOTTOM_MARGIN_DP;
    static final int SWIPE_UP_THRESHOLD_DP = 32;
    static final int SWIPE_DOWN_STOW_THRESHOLD_DP = 24;
    static final float SWIPE_UP_FLICK_DP_PER_SEC = 520f;
    static final float SWIPE_DOWN_FLICK_DP_PER_SEC = 480f;
    static final int DRAG_SLOP_DP = 10;
    static final int BUTTON_DRAG_SLOP_DP = 16;

    private static final Set<String> HOME_LAUNCHER_PACKAGES = Set.of(
        "ai.alphacompute.launcher",
        "com.android.launcher3",
        "com.android.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.google.android.googlequicksearchbox"
    );

    private static final Set<String> BROWSER_PACKAGES = Set.of(
        "ai.alphacompute.native.browser",
        "ai.alphacompute.browser",
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.duckduckgo.mobile.android",
        "com.opera.browser",
        "com.vivaldi.browser",
        "com.sec.android.app.sbrowser"
    );

    private static final Set<String> BOTTOM_NAV_PACKAGES = Set.of(
        "ai.alphacompute.native.clock",
        "ai.alphacompute.clock",
        "com.google.android.deskclock",
        "com.android.deskclock",
        "ai.alphacompute.native.photos",
        "ai.alphacompute.photos",
        "ai.alphacompute.native.phone",
        "ai.alphacompute.phone",
        "com.google.android.dialer",
        "com.android.dialer",
        "ai.alphacompute.native.messages",
        "ai.alphacompute.messages",
        "ai.alphacompute.native.telegram",
        "ai.alphacompute.native.slack",
        "ai.alphacompute.native.signal"
    );

    enum DockPlacement {
        BOTTOM_WIDE_BAR,
        TOP_RIGHT_CAMERA_BUBBLE,
        BOTTOM_NAV_EDGE_PILL,
        COMPACT_CENTER_PILL,
        STOWED_PILL,
        USER_DRAGGED_EDGE
    }

    enum SnappedEdge {
        START,
        END,
        BOTTOM_CENTER
    }

    record PersistedPosition(boolean hasCustom, SnappedEdge edge, int yOffsetDp) {
        static final PersistedPosition DEFAULT = new PersistedPosition(false, SnappedEdge.BOTTOM_CENTER, DEFAULT_BOTTOM_MARGIN_DP);
    }

    record ResolvedPlacement(
        DockPlacement placement,
        int gravity,
        int xMarginDp,
        int yMarginDp,
        boolean wideBar,
        boolean compactPill,
        boolean cameraBubble
    ) {
        ResolvedPlacement reserveBottomRow() {
            if (placement != DockPlacement.BOTTOM_WIDE_BAR || yMarginDp >= BOTTOM_NAV_CLEARANCE_DP) return this;
            return new ResolvedPlacement(placement, gravity, xMarginDp, BOTTOM_NAV_CLEARANCE_DP, wideBar, compactPill, cameraBubble);
        }

        /** Shift only a resting wide bar occupying the same vertical space. Keep the app's touch targets clear. */
        ResolvedPlacement clearControls(int topDepthPx, int bottomDepthPx, int navPx, float density) {
            if (placement != DockPlacement.BOTTOM_WIDE_BAR || !Float.isFinite(density) || density <= 0f
                || topDepthPx <= bottomDepthPx) return this;
            int bottom = navPx + Math.round(yMarginDp * density);
            int ringTop = bottom + Math.round(AlphaIpcContract.DOCK_SHADOW_BOTTOM_DP * density)
                + Math.round(AlphaIpcContract.DOCK_BAR_HEIGHT_DP * density)
                + 2 * Math.round(AlphaIpcContract.DOCK_RING_DP * density);
            if (topDepthPx <= bottom || bottomDepthPx >= ringTop) return this;
            int margin = (int) Math.ceil((topDepthPx - navPx) / density) + DEFAULT_BOTTOM_MARGIN_DP;
            return new ResolvedPlacement(placement, gravity, xMarginDp, Math.min(margin, 144), wideBar, compactPill, cameraBubble);
        }
    }

    private AlphaDockLayoutPolicy() {}

    static boolean isHomeLauncherPackage(String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        String clean = packageName.trim().toLowerCase(Locale.ROOT);
        return HOME_LAUNCHER_PACKAGES.contains(clean)
            || clean.endsWith(".launcher")
            || clean.contains("launcher3")
            || clean.contains("nexuslauncher");
    }

    static boolean isBrowserPackage(String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        String clean = packageName.trim().toLowerCase(Locale.ROOT);
        return BROWSER_PACKAGES.contains(clean) || clean.endsWith(".browser");
    }

    static boolean isHomeOrBrowserPackage(String packageName) {
        return isHomeLauncherPackage(packageName) || isBrowserPackage(packageName);
    }

    static boolean hasBottomNavBar(String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        return BOTTOM_NAV_PACKAGES.contains(packageName.trim().toLowerCase(Locale.ROOT));
    }

    static ResolvedPlacement resolvePlacement(
        AlphaFloatingOverlayController.AppMode appMode,
        String packageName,
        boolean voiceOrControlActive,
        PersistedPosition customPosition
    ) {
        return resolvePlacement(appMode, packageName, voiceOrControlActive, customPosition, false, false);
    }

    static ResolvedPlacement resolvePlacement(
        AlphaFloatingOverlayController.AppMode appMode,
        String packageName,
        boolean voiceOrControlActive,
        PersistedPosition customPosition,
        boolean stowed
    ) {
        return resolvePlacement(appMode, packageName, voiceOrControlActive, customPosition, stowed, false);
    }

    static ResolvedPlacement resolvePlacement(
        AlphaFloatingOverlayController.AppMode appMode,
        String packageName,
        boolean voiceOrControlActive,
        PersistedPosition customPosition,
        boolean stowed,
        boolean bottomInteractiveControls
    ) {
        if (stowed && appMode != AlphaFloatingOverlayController.AppMode.CAMERA) {
            return new ResolvedPlacement(
                DockPlacement.STOWED_PILL,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
                0,
                bottomInteractiveControls ? BOTTOM_NAV_CLEARANCE_DP : DEFAULT_BOTTOM_MARGIN_DP,
                false,
                true,
                false
            );
        }
        if (voiceOrControlActive) {
            return new ResolvedPlacement(
                DockPlacement.BOTTOM_WIDE_BAR,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
                0,
                DEFAULT_BOTTOM_MARGIN_DP,
                true,
                false,
                false
            );
        }
        if (customPosition != null && customPosition.hasCustom() && customPosition.edge() != SnappedEdge.BOTTOM_CENTER) {
            int horizontalGravity = customPosition.edge() == SnappedEdge.START ? Gravity.START : Gravity.END;
            int clampedY = Math.max(DEFAULT_BOTTOM_MARGIN_DP, Math.min(customPosition.yOffsetDp(), 520));
            return new ResolvedPlacement(
                DockPlacement.USER_DRAGGED_EDGE,
                Gravity.BOTTOM | horizontalGravity,
                EDGE_MARGIN_DP,
                clampedY,
                false,
                true,
                false
            );
        }
        return new ResolvedPlacement(
            DockPlacement.BOTTOM_WIDE_BAR,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
            0,
            DEFAULT_BOTTOM_MARGIN_DP,
            true,
            false,
            false
        );
    }

    static SnappedEdge resolveSnappedEdge(float centerX, int screenWidthPx, int yFromBottomDp) {
        if (screenWidthPx <= 0) return SnappedEdge.BOTTOM_CENTER;
        float ratio = centerX / (float) screenWidthPx;
        if (yFromBottomDp <= 64 && ratio >= 0.28f && ratio <= 0.72f) {
            return SnappedEdge.BOTTOM_CENTER;
        }
        return ratio < 0.5f ? SnappedEdge.START : SnappedEdge.END;
    }

    static boolean isSwipeUpToOpenSheet(float deltaX, float deltaY, float thresholdPx) {
        return deltaY <= -thresholdPx && Math.abs(deltaY) > Math.abs(deltaX) * 1.15f;
    }

    static boolean isSwipeDownToStow(float deltaX, float deltaY, float thresholdPx) {
        return deltaY >= thresholdPx && Math.abs(deltaY) > Math.abs(deltaX) * 1.15f;
    }

    static PersistedPosition load(Context context) {
        if (context == null) return PersistedPosition.DEFAULT;
        try {
            SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            boolean hasCustom = prefs.getBoolean(KEY_HAS_CUSTOM, false);
            if (!hasCustom) return PersistedPosition.DEFAULT;
            String rawEdge = prefs.getString(KEY_EDGE, SnappedEdge.BOTTOM_CENTER.name());
            SnappedEdge edge;
            try {
                edge = SnappedEdge.valueOf(rawEdge);
            } catch (IllegalArgumentException invalid) {
                edge = SnappedEdge.BOTTOM_CENTER;
            }
            int yDp = prefs.getInt(KEY_Y_OFFSET_DP, BOTTOM_NAV_CLEARANCE_DP);
            return new PersistedPosition(edge != SnappedEdge.BOTTOM_CENTER, edge, yDp);
        } catch (RuntimeException unavailable) {
            return PersistedPosition.DEFAULT;
        }
    }

    static void save(Context context, PersistedPosition position) {
        if (context == null || position == null) return;
        try {
            SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (!position.hasCustom() || position.edge() == SnappedEdge.BOTTOM_CENTER) {
                prefs.edit()
                    .putBoolean(KEY_HAS_CUSTOM, false)
                    .putString(KEY_EDGE, SnappedEdge.BOTTOM_CENTER.name())
                    .putInt(KEY_Y_OFFSET_DP, DEFAULT_BOTTOM_MARGIN_DP)
                    .apply();
            } else {
                prefs.edit()
                    .putBoolean(KEY_HAS_CUSTOM, true)
                    .putString(KEY_EDGE, position.edge().name())
                    .putInt(KEY_Y_OFFSET_DP, Math.max(DEFAULT_BOTTOM_MARGIN_DP, Math.min(position.yOffsetDp(), 520)))
                    .apply();
            }
        } catch (RuntimeException ignored) {
        }
    }
}

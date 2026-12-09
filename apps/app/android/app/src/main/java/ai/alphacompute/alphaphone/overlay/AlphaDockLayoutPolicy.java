package ai.alphacompute.alphaphone.overlay;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic per-app dock placement and user drag-reposition persistence policy.
 * Keeps the iconic centered OG dock bar on Home and scroll-content screens while morphing cleanly
 * to a top-right starburst bubble in Camera (clearing the shutter) and an edge-tucked compact pill
 * above bottom navigation bars in Clock, Photos, Browser, Phone, and Messages. Stowed, Ask Alpha is a small white pill
 * centred above the bottom edge, lifted clear of an app's own bottom bar or bottom controls so they stay usable.
 */
final class AlphaDockLayoutPolicy {
    static final String PREFS_NAME = "alpha_overlay_dock_position";
    static final String KEY_HAS_CUSTOM = "has_custom_position";
    static final String KEY_EDGE = "snapped_edge";
    static final String KEY_Y_OFFSET_DP = "y_offset_dp";

    static final int BOTTOM_NAV_CLEARANCE_DP = 82;
    static final int EDGE_MARGIN_DP = 12;
    static final int CAMERA_TOP_MARGIN_DP = 76;
    static final int DEFAULT_BOTTOM_MARGIN_DP = 8;
    static final int SWIPE_UP_THRESHOLD_DP = 36;
    static final int SWIPE_DOWN_STOW_THRESHOLD_DP = 28;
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
    ) {}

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
            String stowedPkg = packageName == null ? "" : packageName.trim();
            boolean aboveAppBar = hasBottomNavBar(stowedPkg) || bottomInteractiveControls;
            return new ResolvedPlacement(
                DockPlacement.STOWED_PILL,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
                0,
                aboveAppBar ? BOTTOM_NAV_CLEARANCE_DP : DEFAULT_BOTTOM_MARGIN_DP,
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
        if (appMode == AlphaFloatingOverlayController.AppMode.CAMERA) {
            return new ResolvedPlacement(
                DockPlacement.TOP_RIGHT_CAMERA_BUBBLE,
                Gravity.TOP | Gravity.END,
                EDGE_MARGIN_DP,
                CAMERA_TOP_MARGIN_DP,
                false,
                true,
                true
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
        String cleanPkg = packageName == null ? "" : packageName.trim();
        if (isHomeOrBrowserPackage(cleanPkg)) {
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
        if (hasBottomNavBar(cleanPkg) || bottomInteractiveControls) {
            return new ResolvedPlacement(
                DockPlacement.BOTTOM_NAV_EDGE_PILL,
                Gravity.BOTTOM | Gravity.END,
                EDGE_MARGIN_DP,
                BOTTOM_NAV_CLEARANCE_DP,
                false,
                true,
                false
            );
        }
        if (!cleanPkg.isEmpty() || (appMode != null && appMode.compactPill())) {
            return new ResolvedPlacement(
                DockPlacement.COMPACT_CENTER_PILL,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
                0,
                DEFAULT_BOTTOM_MARGIN_DP,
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
        if (yFromBottomDp <= 48 && ratio >= 0.32f && ratio <= 0.68f) {
            return SnappedEdge.BOTTOM_CENTER;
        }
        return ratio < 0.5f ? SnappedEdge.START : SnappedEdge.END;
    }

    static boolean isSwipeUpToOpenSheet(float deltaX, float deltaY, float thresholdPx) {
        return deltaY <= -thresholdPx && Math.abs(deltaY) > Math.abs(deltaX) * 1.35f;
    }

    static boolean isSwipeDownToStow(float deltaX, float deltaY, float thresholdPx) {
        return deltaY >= thresholdPx && Math.abs(deltaY) > Math.abs(deltaX) * 1.2f;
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

package com.android.systemui.navigationbar;

import static android.view.WindowManagerPolicyConstants.NAV_BAR_MODE_2BUTTON_OVERLAY;
import static android.view.WindowManagerPolicyConstants.NAV_BAR_MODE_3BUTTON_OVERLAY;
import static android.view.WindowManagerPolicyConstants.NAV_BAR_MODE_GESTURAL_OVERLAY;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.om.OverlayInfo;
import android.content.om.OverlayManager;
import android.os.Build;
import android.os.UserHandle;
import android.provider.Settings.Secure;

/** spec/app/image/index.md, "Story: Update an Alpha Pixel by cable, and get back". */
public final class GestureNavigationTest {
    private static final String KEY = "alpha_gesture_navigation_build";
    private static final String LEGACY = "alpha_gesture_navigation_v1";
    private final Context context = new Context();
    private final DevicePolicyManager policy = new DevicePolicyManager();
    private final OverlayManager overlays = new OverlayManager();
    private final OverlayInfo buttons = add(NAV_BAR_MODE_3BUTTON_OVERLAY, true);
    private final OverlayInfo gestures = add(NAV_BAR_MODE_GESTURAL_OVERLAY, false);

    private GestureNavigationTest() {
        context.devicePolicyManager = policy;
    }

    private OverlayInfo add(String name, boolean enabled) {
        OverlayInfo overlay = new OverlayInfo(name, "android", "com.android.internal.navigation_bar_mode", enabled);
        overlays.overlays.put(name, overlay);
        return overlay;
    }

    private void update(int mode) {
        AlphaGestureNavigation.migrate(context, 0, overlays, mode);
    }

    private String marker() {
        return Secure.getString(context.getContentResolver(), KEY);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private void consecutiveUpdates() {
        Secure.putString(context.getContentResolver(), LEGACY, "1");
        Build.FINGERPRINT = "release-a";
        update(0);
        check(gestures.isEnabled() && !buttons.isEnabled(), "retained buttons must switch despite v1");
        update(0);
        check(marker() == null && overlays.requests == 1, "wait for the resource change without reselecting");
        update(2);
        check("release-a".equals(marker()), "record the first confirmed build");
        overlays.setEnabledExclusiveInCategory(buttons.packageName, new UserHandle());
        update(0);
        check(buttons.isEnabled() && overlays.requests == 1, "keep a same-build manual choice");
        Build.FINGERPRINT = "release-b";
        update(0);
        check(gestures.isEnabled() && "release-a".equals(marker()), "next OTA must reapply and await confirmation");
        update(2);
        check("release-b".equals(marker()), "record the second confirmed build");
        Build.FINGERPRINT = "release-c";
        update(2);
        check("release-c".equals(marker()) && overlays.requests == 2, "already gestural needs no write to overlays");
        OverlayInfo twoButtons = add(NAV_BAR_MODE_2BUTTON_OVERLAY, false);
        overlays.setEnabledExclusiveInCategory(twoButtons.packageName, new UserHandle());
        Build.FINGERPRINT = "release-d";
        update(1);
        check(gestures.isEnabled() && !twoButtons.isEnabled(), "a retained stock two-button selection must switch");
    }

    private void eligibilityAndRetries() {
        Build.FINGERPRINT = "release-a";
        AlphaGestureNavigation.migrate(context, 10, overlays, 0);
        context.userId = 10;
        update(0);
        context.userId = 0;
        policy.deviceOwner = new Object();
        update(0);
        policy.deviceOwner = null;
        policy.organizationOwned = true;
        update(0);
        policy.organizationOwned = false;
        OverlayInfo custom = add("vendor.custom", true);
        update(0);
        custom.setEnabled(false);
        buttons.isMutable = false;
        update(0);
        buttons.isMutable = true;
        gestures.isMutable = false;
        update(0);
        gestures.isMutable = true;
        gestures.state = OverlayInfo.STATE_NO_IDMAP;
        update(0);
        gestures.setEnabled(false);
        overlays.failure = new SecurityException();
        update(0);
        overlays.failure = null;
        check(overlays.requests == 0 && marker() == null, "ineligible users and broken overlays must stay untouched");
        overlays.selectionFailure = new IllegalArgumentException("Overlay disappeared after lookup");
        update(0);
        check(overlays.requests == 1 && marker() == null, "a stale overlay must leave the migration pending");
        overlays.selectionFailure = null;
        overlays.refuse = true;
        update(2);
        check(buttons.isEnabled() && marker() == null, "a gestural resource alone cannot confirm selection");
        overlays.refuse = false;
        update(0);
        check(Secure.getString(context.getContentResolver(), LEGACY) == null, "do not record v1 until confirmed");
        update(2);
        check(gestures.isEnabled() && "release-a".equals(marker()), "failed selection must be retryable");
        check("1".equals(Secure.getString(context.getContentResolver(), LEGACY)), "keep older builds compatible");
    }

    public static void main(String[] args) {
        new GestureNavigationTest().consecutiveUpdates();
        new GestureNavigationTest().eligibilityAndRetries();
    }
}

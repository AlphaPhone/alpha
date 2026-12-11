package ai.alphacompute.alphaphone.overlay;

import android.content.Context;
import android.provider.Settings;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * Canonical Alpha design-system motion tokens and reduced-motion utilities matching
 * packages/design-system/tokens.json (ease-standard, ease-emphasized, rise, sweep, blink).
 */
final class AlphaOverlayMotion {
    static final long DURATION_FAST_MS = 120L;
    static final long DURATION_INNER_CROSSFADE_MS = 100L;
    static final long DURATION_DYNAMIC_MORPH_MS = 220L;
    static final long DURATION_BASE_MS = 250L;
    static final long DURATION_SHEET_RISE_MS = 220L;
    static final long DURATION_SHEET_DISMISS_MS = 220L;
    static final long DURATION_SHEET_SETTLE_MS = 260L;
    static final long DURATION_RISE_MS = 460L;
    static final long SWEEP_DURATION_MS = 1_000L;
    static final long BLINK_DURATION_MS = 1_200L;
    static final long BREATHING_RING_DURATION_MS = 1_400L;

    static final float DOCK_RADIUS_DP = 31f;
    static final float DOCK_COMPACT_RADIUS_DP = 30f;
    static final float CHAT_SHEET_RADIUS_DP = 30f;
    static final float COMPOSER_SHEET_RADIUS_DP = 28f;

    static final float RISE_OFFSET_DP = 28f;

    private AlphaOverlayMotion() {}

    static Interpolator standardInterpolator() {
        return new PathInterpolator(0.19f, 1f, 0.22f, 1f);
    }

    static Interpolator dynamicIslandInterpolator() {
        return new PathInterpolator(0.2f, 0f, 0f, 1f);
    }

    static Interpolator sheetSettleInterpolator() {
        return new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    }

    static Interpolator emphasizedInterpolator() {
        return new PathInterpolator(0.83f, 0f, 0.17f, 1f);
    }

    static boolean isReducedMotionScale(float scale) {
        return !Float.isFinite(scale) || scale <= 0f;
    }

    static float readAnimatorDurationScale(Context context) {
        if (context == null) return 1f;
        try {
            return Settings.Global.getFloat(
                context.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            );
        } catch (RuntimeException unavailable) {
            return 1f;
        }
    }

    static boolean isReducedMotion(Context context) {
        return isReducedMotionScale(readAnimatorDurationScale(context));
    }

    static long resolveDuration(Context context, long normalMs) {
        return isReducedMotion(context) ? 0L : Math.max(0L, normalMs);
    }
}

package ai.alphacompute.alphaphone.overlay;

/**
 * Pure 1:1 OG Ask Alpha sheet drag physics matching packages/ui/src/components/assistant/chat-overlay-motion.ts.
 */
final class AlphaOverlaySheetPhysics {
    static final float TAP_SLOP_DP = 8f;
    static final float SHEET_MIN_HEIGHT_DP = 200f;
    static final float SHEET_TOP_MARGIN_DP = 72f;
    static final float CHAT_SNAP_ZONE_DP = 120f;
    static final float CHAT_FLICK_VELOCITY_DP_PER_MS = 0.55f;
    static final float FALLBACK_FLOOR_DP = 90f;
    static final float RADIUS_MORPH_BAND_DP = 48f;
    static final float DEFAULT_HALF_SHARE = 0.60f;

    enum SheetDetent {
        HALF,
        FULL,
        COLLAPSED
    }

    record SheetBounds(int fullPx, int halfPx, int minPx) {}

    record Landing(SheetDetent detent, int targetHeightPx, float keptShare) {}

    private AlphaOverlaySheetPhysics() {}

    private static float safeDensity(float density) {
        return Float.isFinite(density) && density > 0f ? density : 1f;
    }

    static SheetBounds computeBounds(int viewportHeightPx, float density) {
        float d = safeDensity(density);
        int safeViewport = Math.max(Math.round(SHEET_MIN_HEIGHT_DP * d), viewportHeightPx);
        int minPx = Math.min(safeViewport, Math.round(SHEET_MIN_HEIGHT_DP * d));
        int topMarginPx = Math.round(SHEET_TOP_MARGIN_DP * d);
        int halfCandidate = Math.max(minPx, Math.round(safeViewport * DEFAULT_HALF_SHARE));
        int halfCeiling = Math.max(minPx, safeViewport - topMarginPx);
        int halfPx = Math.min(halfCeiling, halfCandidate);
        return new SheetBounds(safeViewport, halfPx, minPx);
    }

    static int restingHeightPx(float keptShare, SheetBounds bounds) {
        if (!Float.isFinite(keptShare) || keptShare <= 0f) {
            return bounds.halfPx();
        }
        int rounded = Math.round(keptShare * bounds.fullPx());
        int floor = Math.min(bounds.minPx(), bounds.halfPx());
        return Math.max(floor, Math.min(bounds.fullPx(), rounded));
    }

    static int computeDragHeightPx(int startHeightPx, float deltaYPx, SheetBounds bounds) {
        if (!Float.isFinite(deltaYPx)) return Math.max(0, Math.min(bounds.fullPx(), startHeightPx));
        int raw = Math.round(startHeightPx - deltaYPx);
        return Math.max(0, Math.min(bounds.fullPx(), raw));
    }

    static int computeTopCornerRadiusPx(int currentHeightPx, SheetBounds bounds, float density) {
        float d = safeDensity(density);
        float baseRadiusPx = AlphaOverlayMotion.CHAT_SHEET_RADIUS_DP * d;
        int morphBandPx = Math.max(1, Math.round(RADIUS_MORPH_BAND_DP * d));
        int distanceToFull = bounds.fullPx() - currentHeightPx;
        if (distanceToFull <= 0) return 0;
        if (distanceToFull >= morphBandPx) return Math.round(baseRadiusPx);
        float progress = distanceToFull / (float) morphBandPx;
        return Math.round(baseRadiusPx * progress);
    }

    static float computeCollapseShare(int currentHeightPx, int floorPx, SheetBounds bounds, float density) {
        float d = safeDensity(density);
        int safeFloor = Math.max(0, floorPx);
        int snapZonePx = Math.round(CHAT_SNAP_ZONE_DP * d);
        int zone = Math.max(1, Math.min(snapZonePx, Math.max(1, (bounds.fullPx() - safeFloor) / 3)));
        float raw = (safeFloor + zone - currentHeightPx) / (float) zone;
        return Math.max(0f, Math.min(1f, raw));
    }

    static float computeDragAlpha(int currentHeightPx, int floorPx, SheetBounds bounds, float density) {
        float share = computeCollapseShare(currentHeightPx, floorPx, bounds, density);
        return Math.max(0.25f, 1f - share * 0.75f);
    }

    static Landing resolveLanding(
        SheetDetent startDetent,
        int currentHeightPx,
        float velocityYPxPerSec,
        int floorPx,
        SheetBounds bounds,
        float density
    ) {
        float d = safeDensity(density);
        float flickThresholdPxPerSec = CHAT_FLICK_VELOCITY_DP_PER_MS * 1000f * d;
        int snapZonePx = Math.round(CHAT_SNAP_ZONE_DP * d);
        int safeFloor = Math.max(0, floorPx);
        float safeVelocity = Float.isFinite(velocityYPxPerSec) ? velocityYPxPerSec : 0f;

        if (safeVelocity <= -flickThresholdPxPerSec) {
            return new Landing(SheetDetent.FULL, bounds.fullPx(), 0f);
        }
        if (safeVelocity >= flickThresholdPxPerSec) {
            if (startDetent == SheetDetent.FULL
                && safeVelocity < flickThresholdPxPerSec * 2.4f
                && currentHeightPx > Math.max(bounds.minPx(), bounds.halfPx() - snapZonePx / 2)) {
                return new Landing(SheetDetent.HALF, bounds.halfPx(), 0f);
            }
            return new Landing(SheetDetent.COLLAPSED, 0, 0f);
        }

        if (currentHeightPx <= Math.max(safeFloor + snapZonePx, bounds.minPx() + snapZonePx / 2)) {
            return new Landing(SheetDetent.COLLAPSED, 0, 0f);
        }
        int fullSnapFloor = Math.min(bounds.fullPx() - snapZonePx, (bounds.halfPx() + bounds.fullPx()) / 2);
        if (currentHeightPx >= fullSnapFloor) {
            return new Landing(SheetDetent.FULL, bounds.fullPx(), 0f);
        }

        int clampedHalf = Math.max(bounds.minPx(), Math.min(fullSnapFloor - 1, currentHeightPx));
        float share = bounds.fullPx() > 0 ? clampedHalf / (float) bounds.fullPx() : DEFAULT_HALF_SHARE;
        return new Landing(SheetDetent.HALF, clampedHalf, share);
    }
}

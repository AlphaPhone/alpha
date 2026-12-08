package ai.alphacompute.alphaphone.overlay;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Pure native 120Hz OG Alpha VoiceWaveform view matching apps/app/src/voice/VoiceWaveform.tsx.
 * Renders the 5-bar motif [8, 13, 18, 13, 8] repeated across available width with exact per-phase
 * cadence, live audio RMS modulation, and strict ANIMATOR_DURATION_SCALE reduced-motion support.
 */
final class AlphaDockWaveformView extends View {
    enum Phase {
        IDLE(0L, 0.24f, 0.24f, 0.36f, 0L),
        LISTENING(920L, 0.32f, 1.00f, 1.00f, 70L),
        PAUSED(0L, 0.24f, 0.24f, 0.36f, 0L),
        TRANSCRIBING(720L, 0.38f, 0.70f, 0.92f, 32L),
        THINKING(1_600L, 0.24f, 0.52f, 0.84f, 32L),
        SPEAKING(640L, 0.42f, 1.00f, 1.00f, 38L);

        final long cycleMs;
        final float minScale;
        final float maxScale;
        final float baseAlpha;
        final long staggerMs;

        Phase(long cycleMs, float minScale, float maxScale, float baseAlpha, long staggerMs) {
            this.cycleMs = cycleMs;
            this.minScale = minScale;
            this.maxScale = maxScale;
            this.baseAlpha = baseAlpha;
            this.staggerMs = staggerMs;
        }

        boolean isAnimated() {
            return cycleMs > 0L;
        }
    }

    private static final float[] MOTIF_WEIGHTS = { 8f / 18f, 13f / 18f, 1.0f, 13f / 18f, 8f / 18f };

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF barRect = new RectF();
    private ValueAnimator animator;
    private Phase phase = Phase.IDLE;
    private int barColor = 0xFF0000FF;
    private float voiceLevel = 0.5f;
    private float progress = 0f;
    private int preferredBarCount = 15;

    AlphaDockWaveformView(Context context) {
        super(context);
        barPaint.setStyle(Paint.Style.FILL);
        barPaint.setColor(barColor);
    }

    void setPhase(Phase nextPhase) {
        Phase resolved = nextPhase == null ? Phase.IDLE : nextPhase;
        if (phase == resolved && (animator != null) == shouldAnimate()) return;
        phase = resolved;
        updateAnimator();
        invalidate();
    }

    Phase currentPhase() {
        return phase;
    }

    void setBarColor(int color) {
        if (barColor == color) return;
        barColor = color;
        barPaint.setColor(color);
        invalidate();
    }

    void setVoiceLevel(float level) {
        float clamped = Math.max(0f, Math.min(1f, Float.isFinite(level) ? level : 0f));
        if (Math.abs(clamped - voiceLevel) < 0.01f) return;
        voiceLevel = clamped;
        invalidate();
    }

    void setPreferredBarCount(int count) {
        preferredBarCount = Math.max(5, Math.min(count, 35));
        invalidate();
    }

    static float computeBarScale(Phase phase, int barIndex, float progress, float voiceLevel, boolean reducedMotion) {
        if (phase == null || !phase.isAnimated() || reducedMotion) {
            return phase == null ? 0.24f : phase.minScale;
        }
        int motifIndex = Math.floorMod(barIndex, MOTIF_WEIGHTS.length);
        float stagger = phase.cycleMs > 0L ? ((motifIndex * phase.staggerMs) % phase.cycleMs) / (float) phase.cycleMs : 0f;
        float shifted = (progress + stagger) % 1f;
        double radians = shifted * Math.PI * 2.0;
        float wave = (float) ((Math.sin(radians) + 1.0) * 0.5);
        float secondary = (float) ((Math.sin(radians * 2.0 + barIndex * 0.6) + 1.0) * 0.5);
        float blend = phase == Phase.LISTENING || phase == Phase.SPEAKING
            ? (0.68f * wave + 0.32f * secondary)
            : wave;
        float levelBoost = phase == Phase.LISTENING ? (0.45f + 0.55f * voiceLevel) : 1f;
        return phase.minScale + (phase.maxScale - phase.minScale) * blend * levelBoost;
    }

    private boolean shouldAnimate() {
        return isAttachedToWindow()
            && getVisibility() == VISIBLE
            && phase.isAnimated()
            && !AlphaOverlayMotion.isReducedMotion(getContext());
    }

    private void updateAnimator() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        if (!shouldAnimate()) {
            progress = 0f;
            return;
        }
        ValueAnimator next = ValueAnimator.ofFloat(0f, 1f);
        next.setDuration(phase.cycleMs);
        next.setRepeatCount(ValueAnimator.INFINITE);
        next.setRepeatMode(ValueAnimator.RESTART);
        next.setInterpolator(new LinearInterpolator());
        next.addUpdateListener(anim -> {
            progress = (Float) anim.getAnimatedValue();
            invalidate();
        });
        animator = next;
        next.start();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateAnimator();
    }

    @Override protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateAnimator();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth() - getPaddingLeft() - getPaddingRight();
        int height = getHeight() - getPaddingTop() - getPaddingBottom();
        if (width <= 0 || height <= 0) return;

        float density = getResources().getDisplayMetrics().density;
        float barWidth = Math.max(2f, 2.2f * density);
        float gap = Math.max(2f, 3.2f * density);
        int fitCount = Math.max(5, (int) ((width + gap) / (barWidth + gap)));
        int barCount = Math.min(preferredBarCount, fitCount);
        float totalWidth = barCount * barWidth + (barCount - 1) * gap;
        float startX = getPaddingLeft() + (width - totalWidth) / 2f;
        float centerY = getPaddingTop() + height / 2f;
        float maxBarHeight = height * 0.88f;
        float radius = barWidth / 2f;
        boolean reducedMotion = AlphaOverlayMotion.isReducedMotion(getContext());

        int alpha = Math.round(phase.baseAlpha * 255f);
        barPaint.setColor(barColor);
        barPaint.setAlpha(alpha);

        for (int i = 0; i < barCount; i++) {
            float motif = MOTIF_WEIGHTS[i % MOTIF_WEIGHTS.length];
            float scale = computeBarScale(phase, i, progress, voiceLevel, reducedMotion);
            float barHeight = Math.max(barWidth * 1.4f, maxBarHeight * motif * scale);
            float left = startX + i * (barWidth + gap);
            float top = centerY - barHeight / 2f;
            barRect.set(left, top, left + barWidth, top + barHeight);
            canvas.drawRoundRect(barRect, radius, radius, barPaint);
        }
    }
}

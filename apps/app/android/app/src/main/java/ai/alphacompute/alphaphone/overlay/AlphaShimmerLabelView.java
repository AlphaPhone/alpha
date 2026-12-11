package ai.alphacompute.alphaphone.overlay;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.text.Layout;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.TextView;

/**
 * Text label supporting OG Alpha animate-sweep shimmer (1000ms horizontal highlight band) and
 * 3-dot animate-blink indicator (1200ms staggered 0/200/400ms) for Thinking and Processing states.
 * Respects ANIMATOR_DURATION_SCALE reduced motion cleanly.
 */
final class AlphaShimmerLabelView extends TextView {
    private final Matrix shaderMatrix = new Matrix();
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private LinearGradient shimmerShader;
    private ValueAnimator shimmerAnimator;
    private boolean shimmerActive;
    private boolean showBlinkDots;
    private float shimmerProgress;
    private int baseColor = 0xFF8F8F8F;
    private int highlightColor = 0xFFFFFFFF;
    private int dotColor = 0xFF9A9A9A;

    AlphaShimmerLabelView(Context context) {
        super(context);
        dotPaint.setStyle(Paint.Style.FILL);
    }

    void setShimmerColors(int base, int highlight, int dot) {
        baseColor = base;
        highlightColor = highlight;
        dotColor = dot;
        setTextColor(baseColor);
        rebuildShader(getWidth());
        invalidate();
    }

    void setShimmerActive(boolean active, boolean withBlinkDots) {
        shimmerActive = active;
        showBlinkDots = active && withBlinkDots;
        if (!shimmerActive) {
            getPaint().setShader(null);
            setTextColor(baseColor);
        } else {
            rebuildShader(getWidth());
        }
        updateAnimator();
        invalidate();
    }

    boolean isShimmerActive() {
        return shimmerActive;
    }

    int getDotColorForTest() {
        return dotColor;
    }

    static float computeOpticalDotCenterY(float baseline, float ascent, float viewHeight) {
        if (baseline > 0f && ascent < 0f) {
            return baseline + (ascent * 0.34f);
        }
        return viewHeight / 2f;
    }

    static float computeBlinkDotAlpha(int dotIndex, float progress, boolean reducedMotion) {
        if (reducedMotion) return 0.65f;
        float stagger = (dotIndex * 200f) / (float) AlphaOverlayMotion.BLINK_DURATION_MS;
        float shifted = (progress + stagger) % 1f;
        float pulse = (float) ((Math.sin(shifted * Math.PI * 2.0 - Math.PI / 2.0) + 1.0) * 0.5);
        return 0.2f + 0.8f * pulse;
    }

    private void rebuildShader(int width) {
        if (!shimmerActive || width <= 0 || AlphaOverlayMotion.isReducedMotion(getContext())) {
            shimmerShader = null;
            getPaint().setShader(null);
            return;
        }
        float band = Math.max(width * 0.45f, 48f);
        shimmerShader = new LinearGradient(
            -band,
            0f,
            band,
            0f,
            new int[] { baseColor, highlightColor, baseColor },
            new float[] { 0f, 0.5f, 1f },
            Shader.TileMode.CLAMP
        );
        getPaint().setShader(shimmerShader);
    }

    private boolean shouldAnimate() {
        return isAttachedToWindow()
            && getVisibility() == VISIBLE
            && shimmerActive
            && !AlphaOverlayMotion.isReducedMotion(getContext());
    }

    private void updateAnimator() {
        if (shimmerAnimator != null) {
            shimmerAnimator.cancel();
            shimmerAnimator = null;
        }
        if (!shouldAnimate()) {
            shimmerProgress = 0f;
            if (!shimmerActive || AlphaOverlayMotion.isReducedMotion(getContext())) {
                getPaint().setShader(null);
            }
            return;
        }
        ValueAnimator next = ValueAnimator.ofFloat(0f, 1f);
        next.setDuration(AlphaOverlayMotion.SWEEP_DURATION_MS);
        next.setRepeatCount(ValueAnimator.INFINITE);
        next.setRepeatMode(ValueAnimator.RESTART);
        next.setInterpolator(new LinearInterpolator());
        next.addUpdateListener(anim -> {
            shimmerProgress = (Float) anim.getAnimatedValue();
            invalidate();
        });
        shimmerAnimator = next;
        next.start();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildShader(w);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        rebuildShader(getWidth());
        updateAnimator();
    }

    @Override protected void onDetachedFromWindow() {
        if (shimmerAnimator != null) {
            shimmerAnimator.cancel();
            shimmerAnimator = null;
        }
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateAnimator();
    }

    @Override protected void onDraw(Canvas canvas) {
        boolean reduced = AlphaOverlayMotion.isReducedMotion(getContext());
        if (shimmerActive && shimmerShader != null && !reduced) {
            float span = getWidth() * 1.8f;
            float tx = -getWidth() * 0.4f + span * shimmerProgress;
            shaderMatrix.setTranslate(tx, 0f);
            shimmerShader.setLocalMatrix(shaderMatrix);
            getPaint().setShader(shimmerShader);
        } else {
            getPaint().setShader(null);
        }
        super.onDraw(canvas);

        if (showBlinkDots && getText() != null) {
            float density = getResources().getDisplayMetrics().density;
            Layout layout = getLayout();
            float textWidth = layout != null && layout.getLineCount() > 0
                ? layout.getLineWidth(0)
                : getPaint().measureText(getText().toString());
            float dotRadius = 2.6f * density;
            float dotGap = 4.5f * density;
            float startX = getPaddingLeft() + textWidth + 7f * density + dotRadius;
            float baseline = layout != null && layout.getLineCount() > 0
                ? getTotalPaddingTop() + layout.getLineBaseline(0)
                : getBaseline();
            Paint.FontMetrics fm = getPaint().getFontMetrics();
            float centerY = computeOpticalDotCenterY(baseline, fm.ascent, getHeight());
            if (startX + 2 * (dotRadius * 2 + dotGap) <= getWidth() - getPaddingRight()) {
                dotPaint.setColor(dotColor);
                for (int i = 0; i < 3; i++) {
                    float alpha = computeBlinkDotAlpha(i, shimmerProgress, reduced);
                    dotPaint.setAlpha(Math.round(alpha * 255f));
                    float cx = startX + i * (dotRadius * 2f + dotGap);
                    canvas.drawCircle(cx, centerY, dotRadius, dotPaint);
                }
            }
        }
    }
}

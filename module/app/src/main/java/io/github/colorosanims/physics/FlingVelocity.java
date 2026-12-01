package io.github.colorosanims.physics;

import android.graphics.PointF;
import android.graphics.RectF;

import io.github.colorosanims.engine.MotionState;

/**
 * Finger fling → close-spring channel velocities: port of ColorOS {@code OplusBaseSwipeUpHandler.F1(nj2, velocity)}
 * with the phone {@code VelocityParams} ({@code etb}) built from {@code ym9.B..G} (speed level 0).
 *
 * <p>ColorOS calls it on every swipe-home spring, also one connected from a prior animation
 * ({@code connectFromPriorAnimIfNeeded} keeps the position, {@code F1} → {@code nj2.C} overwrites the velocity).</p>
 */
public final class FlingVelocity {

    // etb(maxWidthVelocity=10, widthVelocityStrategy=ym9.B, xVelocityScale=ym9.C, maxXVelocity=ym9.D,
    //     yVelocityScale=ym9.E, maxYVelocity=ym9.F, maxRatioVelocity=5, yExtraVelFactor=ym9.G)
    private static final float MAX_WIDTH_V = 10f;
    private static final float[] WIDTH_STRATEGY = {1.3f, 1.5f};
    private static final float[] X_SCALE = {0.4f, 0.6f};
    private static final float[] MAX_X_V = {9f, 10f};
    private static final float[] Y_SCALE = {0.2f, 0.6f};
    private static final float[] MAX_Y_V = {6f, 10f};
    private static final float MAX_RATIO_V = 5f;
    private static final float[] Y_EXTRA = {0.2f, 0.3f};

    private FlingVelocity() {}

    /**
     * Writes the channel velocities (px/s, aspect/s) into {@code out}.
     *
     * @param vPxPerMs finger velocity at release, px/ms (Pixel's {@code RectFSpringAnim.start} argument)
     * @param start    rect the spring starts from
     * @param target   rect it flies to (icon)
     * @param screenH  display height, px
     */
    public static void apply(PointF vPxPerMs, RectF start, RectF target, int screenH, MotionState out) {
        final float vx = vPxPerMs == null ? 0f : vPxPerMs.x;
        final float vy = vPxPerMs == null ? 0f : vPxPerMs.y;
        // nj2.k: target center height on screen, 0..1 (else 1)
        float k = 1f;
        if (screenH > 0) {
            final float f = target.centerY() / screenH;
            if (f >= 0f && f <= 1f) k = f;
        }
        final float x = clampAbs(vx * r(X_SCALE, k), r(MAX_X_V, k));
        final float yBase = clampAbs(vy * r(Y_SCALE, k), r(MAX_Y_V, k));
        final float width = clampAbs(yBase * r(WIDTH_STRATEGY, 1f - k), MAX_WIDTH_V);
        final float y = yBase * r(Y_EXTRA, k);
        final float ratio = ratioVelocity(width, start, target);
        // nj2.C: ×1000 → per second
        out.vCenterX = x * 1000f;
        out.vY = y * 1000f;
        out.vWidth = width * 1000f;
        out.vRatio = ratio * 1000f;
    }

    /** nj2.o: aspect velocity proportional to the width velocity, capped. Units per ms. */
    private static float ratioVelocity(float widthV, RectF start, RectF target) {
        if (widthV == 0f) return 0f;
        final float dw = Math.abs(target.width() - start.width());
        if (dw < 0.5f || start.width() <= 0f || target.width() <= 0f) return 0f;
        final float dAspect = Math.abs(target.height() / target.width() - start.height() / start.width());
        final float v = clampAbs(dAspect * Math.abs(widthV * 1000f / dw), MAX_RATIO_V) / 1000f;
        return Math.copySign(v, widthV);
    }

    /** hw2.r: lerp(a[0], a[1], t), falling back to a[1] outside the range. */
    private static float r(float[] a, float t) {
        final float v = (a[1] - a[0]) * t + a[0];
        return (v < a[0] || v > a[1]) ? a[1] : v;
    }

    /** hw2.z */
    private static float clampAbs(float v, float max) {
        return Math.abs(v) <= max ? v : Math.copySign(max, v);
    }
}

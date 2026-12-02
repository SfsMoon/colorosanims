package io.github.colorosanims.physics;

import android.graphics.PointF;
import android.graphics.RectF;

import io.github.colorosanims.config.AnimConfig;
import io.github.colorosanims.engine.MotionState;

/**
 * Finger fling → close-spring channel velocities: port of ColorOS {@code OplusBaseSwipeUpHandler.F1(nj2, velocity)}
 * with the phone {@code VelocityParams} ({@code etb}) built from {@code ym9.B..G} (speed level 0).
 *
 * <p>ColorOS calls it on every swipe-home spring, also one connected from a prior animation
 * ({@code connectFromPriorAnimIfNeeded} keeps the position, {@code F1} → {@code nj2.C} overwrites the velocity).</p>
 */
public final class FlingVelocity {

    private FlingVelocity() {}

    /**
     * Writes the channel velocities (px/s, aspect/s) into {@code out}.
     *
     * @param vPxPerMs finger velocity at release, px/ms (Pixel's {@code RectFSpringAnim.start} argument)
     * @param start    rect the spring starts from
     * @param target   rect it flies to (icon)
     * @param screenH  display height, px
     */
    public static void apply(PointF vPxPerMs, RectF start, RectF target, int screenH, AnimConfig.Fling f,
                             MotionState out) {
        final float vx = vPxPerMs == null ? 0f : vPxPerMs.x;
        final float vy = vPxPerMs == null ? 0f : vPxPerMs.y;
        // nj2.k: target center height on screen, 0..1 (else 1)
        float k = 1f;
        if (screenH > 0) {
            final float h = target.centerY() / screenH;
            if (h >= 0f && h <= 1f) k = h;
        }
        final float x = clampAbs(vx * r(f.xScale, k), r(f.maxXV, k));
        final float yBase = clampAbs(vy * r(f.yScale, k), r(f.maxYV, k));
        final float width = clampAbs(yBase * r(f.widthStrategy, 1f - k), f.maxWidthV);
        final float y = yBase * r(f.yExtra, k);
        final float ratio = ratioVelocity(width, start, target, f.maxRatioV);
        // nj2.C: ×1000 → per second
        out.vCenterX = x * 1000f;
        out.vY = y * 1000f;
        out.vWidth = width * 1000f;
        out.vRatio = ratio * 1000f;
    }

    /** nj2.o: aspect velocity proportional to the width velocity, capped. Units per ms. */
    private static float ratioVelocity(float widthV, RectF start, RectF target, float maxRatioV) {
        if (widthV == 0f) return 0f;
        final float dw = Math.abs(target.width() - start.width());
        if (dw < 0.5f || start.width() <= 0f || target.width() <= 0f) return 0f;
        final float dAspect = Math.abs(target.height() / target.width() - start.height() / start.width());
        final float v = clampAbs(dAspect * Math.abs(widthV * 1000f / dw), maxRatioV) / 1000f;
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

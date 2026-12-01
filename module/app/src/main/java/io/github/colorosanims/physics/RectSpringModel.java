package io.github.colorosanims.physics;

import android.graphics.RectF;

import io.github.colorosanims.engine.MotionState;

/**
 * Time-evaluated form of the ColorOS seven-channel rect spring.
 *
 * <p>Because every channel has a closed-form solution, the state at any time {@code t} after the
 * start can be computed directly from the initial conditions. This lets us drive an existing
 * {@code ValueAnimator} timeline (whose duration we set to {@link #settleTimeMs()}) instead of
 * owning the frame loop. The animator applies the system duration scale itself, so stiffness is
 * <b>not</b> pre-scaled here.</p>
 */
public final class RectSpringModel {

    /** Snapshot of all channels at one moment. */
    public static final class Frame {
        public final RectF rect = new RectF();
        /** 0 = start corners, 1 = end corners. */
        public float radiusProgress;
        /** Window alpha. */
        public float alpha;
        public float vCenterX, vY, vWidth, vRatio;
    }

    private static final long SIM_STEP_MS = 4;
    private static final long MAX_SETTLE_MS = 1500;

    private final MotionState initial = new MotionState();
    private final RectF to = new RectF();
    private final SpringPreset preset;
    private final float alphaTo;
    private final long settleMs;

    private final Spring cx = new Spring("centerX", 1f);
    private final Spring y = new Spring("y", 1f);
    private final Spring w = new Spring("width", 1f);
    private final Spring ratio = new Spring("ratio", 0.001f);
    private final Spring radius = new Spring("radius", 0.002f);
    private final Spring alpha = new Spring("alpha", 0.001f);

    /** Fresh start from a rect at rest. */
    public RectSpringModel(RectF from, RectF to, SpringPreset preset, float trackRatio, float alphaFrom, float alphaTo) {
        this(restState(from, trackRatio, alphaFrom), to, preset, alphaTo);
    }

    /** Continues from an inherited state (rect + per-channel velocity). */
    public RectSpringModel(MotionState from, RectF to, SpringPreset preset, float alphaTo) {
        this.initial.copyFrom(from);
        this.initial.trackRatio = Math.max(0f, Math.min(1f, from.trackRatio));
        this.to.set(to);
        this.preset = preset;
        this.alphaTo = alphaTo;
        this.settleMs = simulateSettle();
    }

    private static MotionState restState(RectF rect, float trackRatio, float alpha) {
        final MotionState s = new MotionState();
        s.rect.set(rect);
        s.trackRatio = trackRatio;
        s.alpha = alpha;
        return s;
    }

    /** Time until every channel is at rest (ms, unscaled). */
    public long settleTimeMs() {
        return settleMs;
    }

    public SpringPreset preset() {
        return preset;
    }

    public float trackRatio() {
        return initial.trackRatio;
    }

    /** Evaluates every channel at {@code tMs} after the start. */
    public void evaluate(long tMs, Frame out) {
        reset();
        if (tMs > 0) {
            cx.step(tMs);
            y.step(tMs);
            w.step(tMs);
            ratio.step(tMs);
            radius.step(tMs);
            alpha.step(tMs);
        }
        if (tMs >= settleMs) {
            cx.finish(); y.finish(); w.finish(); ratio.finish(); radius.finish(); alpha.finish();
        }
        final float tr = initial.trackRatio;
        final float width = Math.max(1f, w.getValue());
        final float height = Math.max(1f, width * ratio.getValue());
        final float top = y.getValue() - tr * height;
        out.rect.set(cx.getValue() - width / 2f, top, cx.getValue() + width / 2f, top + height);
        out.radiusProgress = radius.getValue();
        out.alpha = Math.max(0f, Math.min(1f, alpha.getValue()));
        out.vCenterX = cx.getVelocity();
        out.vY = y.getVelocity();
        out.vWidth = w.getVelocity();
        out.vRatio = ratio.getVelocity();
    }

    private void reset() {
        cx.setConfig(preset.centerX[0], preset.centerX[1]);
        y.setConfig(preset.y[0], preset.y[1]);
        w.setConfig(preset.width[0], preset.width[1]);
        ratio.setConfig(preset.ratio[0], preset.ratio[1]);
        radius.setConfig(preset.radius[0], preset.radius[1]);
        alpha.setConfig(preset.alpha[0], preset.alpha[1]);

        final RectF from = initial.rect;
        final float tr = initial.trackRatio;
        cx.start(from.centerX(), to.centerX(), initial.vCenterX, 0);
        y.start(from.top + tr * from.height(), to.top + tr * to.height(), initial.vY, 0);
        w.start(from.width(), to.width(), initial.vWidth, 0);
        ratio.start(aspect(from), aspect(to), initial.vRatio, 0);
        radius.start(0f, 1f, 0f, 0);
        alpha.start(initial.alpha, alphaTo, 0f, preset.alphaDelayMs);
    }

    private long simulateSettle() {
        reset();
        long t = 0;
        boolean any = true;
        while (any && t < MAX_SETTLE_MS) {
            any = cx.step(SIM_STEP_MS);
            any |= y.step(SIM_STEP_MS);
            any |= w.step(SIM_STEP_MS);
            any |= ratio.step(SIM_STEP_MS);
            any |= radius.step(SIM_STEP_MS);
            any |= alpha.step(SIM_STEP_MS);
            t += SIM_STEP_MS;
        }
        return Math.max(t, 100);
    }

    private static float aspect(RectF r) {
        return r.width() > 0 ? r.height() / r.width() : 1f;
    }
}

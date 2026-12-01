package io.github.colorosanims.physics;

import android.graphics.RectF;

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
        /** 0 → start corner radius, 1 → end corner radius. */
        public float radiusProgress;
        /** Window alpha. */
        public float alpha;
    }

    private static final long SIM_STEP_MS = 4;
    private static final long MAX_SETTLE_MS = 1500;

    private final RectF from = new RectF();
    private final RectF to = new RectF();
    private final float vx, vy;
    private final SpringPreset preset;
    private final float trackRatio;
    private final float alphaFrom, alphaTo;
    private final long settleMs;

    // reusable channels for evaluation
    private final Spring cx = new Spring("centerX", 1f);
    private final Spring y = new Spring("y", 1f);
    private final Spring w = new Spring("width", 1f);
    private final Spring ratio = new Spring("ratio", 0.001f);
    private final Spring radius = new Spring("radius", 0.002f);
    private final Spring alpha = new Spring("alpha", 0.001f);

    public RectSpringModel(RectF from, RectF to, float vxPxPerS, float vyPxPerS, SpringPreset preset,
                           float trackRatio, float alphaFrom, float alphaTo) {
        this.from.set(from);
        this.to.set(to);
        this.vx = vxPxPerS;
        this.vy = vyPxPerS;
        this.preset = preset;
        this.trackRatio = Math.max(0f, Math.min(1f, trackRatio));
        this.alphaFrom = alphaFrom;
        this.alphaTo = alphaTo;
        this.settleMs = simulateSettle();
    }

    /** Time until every channel is at rest (ms, unscaled). */
    public long settleTimeMs() {
        return settleMs;
    }

    public SpringPreset preset() {
        return preset;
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
        final float width = Math.max(1f, w.getValue());
        final float height = Math.max(1f, width * ratio.getValue());
        final float top = y.getValue() - trackRatio * height;
        out.rect.set(cx.getValue() - width / 2f, top, cx.getValue() + width / 2f, top + height);
        out.radiusProgress = radius.getValue();
        out.alpha = Math.max(0f, Math.min(1f, alpha.getValue()));
    }

    private void reset() {
        cx.setConfig(preset.centerX[0], preset.centerX[1]);
        y.setConfig(preset.y[0], preset.y[1]);
        w.setConfig(preset.width[0], preset.width[1]);
        ratio.setConfig(preset.ratio[0], preset.ratio[1]);
        radius.setConfig(preset.radius[0], preset.radius[1]);
        alpha.setConfig(preset.alpha[0], preset.alpha[1]);

        final float startH = Math.max(1f, from.height());
        final float progressVelocity = Math.max(0f, Math.min(6f, Math.abs(vy) / startH));
        final float widthVelocity = progressVelocity * (to.width() - from.width());

        cx.start(from.centerX(), to.centerX(), vx, 0);
        y.start(from.top + trackRatio * from.height(), to.top + trackRatio * to.height(), vy, 0);
        w.start(from.width(), to.width(), widthVelocity, 0);
        ratio.start(aspect(from), aspect(to), 0f, 0);
        radius.start(0f, 1f, 0f, 0);
        alpha.start(alphaFrom, alphaTo, 0f, preset.alphaDelayMs);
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

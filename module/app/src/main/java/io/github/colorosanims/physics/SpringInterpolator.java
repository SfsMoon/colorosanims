package io.github.colorosanims.physics;

import android.view.animation.Interpolator;

/**
 * A ColorOS spring expressed as a time interpolator.
 *
 * <p>The launcher-content springs in ColorOS ({@code kn5.startLauncherContentAnim}, tables
 * {@code o7a.z / ym9.z / n7a.z}) always start at rest and run from one value to another, so their
 * normalised motion is a fixed curve: simulate the spring 0 → 1 once, use the time to rest as the
 * animator duration and the sampled curve as the interpolator. Pixel's own time-based animators can
 * then play exactly the ColorOS motion without a second animator fighting over the same views.
 * Stiffness is unscaled — the {@code ValueAnimator} applies the system duration scale itself.</p>
 */
public final class SpringInterpolator implements Interpolator {

    private static final long STEP_MS = 4;
    private static final long MAX_MS = 2000;

    private final float[] samples;
    private final long durationMs;

    public SpringInterpolator(float stiffness, float dampingRatio) {
        final Spring s = new Spring("content", 0.001f);
        s.setConfig(stiffness, dampingRatio);
        s.start(0f, 1f, 0f, 0);
        final int max = (int) (MAX_MS / STEP_MS) + 1;
        final float[] buf = new float[max + 1];
        int n = 0;
        buf[n++] = 0f;
        boolean running = true;
        while (running && n < max) {
            running = s.step(STEP_MS);
            buf[n++] = s.getValue();
        }
        buf[n - 1] = 1f;
        samples = new float[n];
        System.arraycopy(buf, 0, samples, 0, n);
        durationMs = (n - 1) * STEP_MS;
    }

    /** Time until the spring is at rest, ms (unscaled). */
    public long durationMs() {
        return durationMs;
    }

    @Override
    public float getInterpolation(float input) {
        if (input <= 0f) return 0f;
        if (input >= 1f) return 1f;
        final float pos = input * (samples.length - 1);
        final int i = (int) pos;
        final float frac = pos - i;
        return samples[i] + (samples[Math.min(i + 1, samples.length - 1)] - samples[i]) * frac;
    }
}

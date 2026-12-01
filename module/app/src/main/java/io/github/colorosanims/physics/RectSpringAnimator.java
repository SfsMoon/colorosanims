package io.github.colorosanims.physics;

import android.animation.ValueAnimator;
import android.graphics.PointF;
import android.graphics.RectF;
import android.os.Looper;
import android.view.Choreographer;

/**
 * Port of the ColorOS {@code CustomRectFSpringAnim}: a window/icon rect driven by seven independent
 * springs instead of one progress value.
 *
 * <ul>
 *   <li>{@code centerX} — horizontal center</li>
 *   <li>{@code y} — a tracked point at {@code trackRatio} of the rect height (0 = top, 0.5 = center)</li>
 *   <li>{@code width}</li>
 *   <li>{@code ratio} — aspect (height / width)</li>
 *   <li>{@code radius} — corner radius progress 0..1</li>
 *   <li>{@code alpha} — window alpha 1..0, starts after the preset delay</li>
 *   <li>{@code rotate} — reserved (rotation-aware transitions), idles at 0</li>
 * </ul>
 *
 * Stiffness is divided by {@code durationScale²} like ColorOS ({@code nj2.j}), so the system
 * "animator duration scale" developer option keeps working.
 */
public final class RectSpringAnimator implements Choreographer.FrameCallback {

    public interface Listener {
        /** Called every frame with the current rect and the width-based progress (0 = start, 1 = target). */
        void onUpdate(RectSpringAnimator anim, RectF rect, float progress);

        /** Called once when every channel is at rest, or after {@link #end()}. */
        void onEnd(RectSpringAnimator anim, boolean finishedNaturally);
    }

    private static final long MAX_FRAME_MS = 48;

    public final Spring centerX = new Spring("centerX", 1f);
    public final Spring y = new Spring("y", 1f);
    public final Spring width = new Spring("width", 1f);
    public final Spring ratio = new Spring("ratio", 0.001f);
    public final Spring radius = new Spring("radius", 0.002f);
    public final Spring alpha = new Spring("alpha", 0.001f);
    public final Spring rotate = new Spring("rotate", 0.1f);
    private final Spring[] all = {centerX, y, width, ratio, radius, alpha, rotate};

    private final RectF startRect = new RectF();
    private final RectF targetRect = new RectF();
    private final RectF currentRect = new RectF();
    private final Listener listener;
    private SpringPreset preset;
    private float trackRatio = 0.5f;
    /** Width that maps to progress 1 — the original target, unchanged by reverse(). */
    private float progressEndWidth;

    private Choreographer choreographer;
    private long lastFrameNanos;
    private boolean running;

    public RectSpringAnimator(Listener listener) {
        this.listener = listener;
    }

    public void setTrackRatio(float trackRatio) {
        this.trackRatio = Math.max(0f, Math.min(1f, trackRatio));
    }

    /**
     * @param velocityPxPerS fling velocity of the window at release, px/s (may be zero)
     */
    public void start(RectF from, RectF to, PointF velocityPxPerS, SpringPreset preset) {
        this.preset = preset;
        startRect.set(from);
        targetRect.set(to);
        currentRect.set(from);
        progressEndWidth = to.width();

        final float scale = durationScale();
        apply(centerX, preset.centerX, scale);
        apply(y, preset.y, scale);
        apply(width, preset.width, scale);
        apply(ratio, preset.ratio, scale);
        apply(radius, preset.radius, scale);
        apply(alpha, preset.alpha, scale);
        apply(rotate, preset.rotate, scale);

        final float vx = velocityPxPerS != null ? velocityPxPerS.x : 0f;
        final float vy = velocityPxPerS != null ? velocityPxPerS.y : 0f;

        // Width inherits the vertical fling: flinging up shrinks the window faster.
        final float startH = Math.max(1f, from.height());
        final float progressVelocity = clamp(-vy / startH, 0f, 6f);
        final float widthVelocity = progressVelocity * (to.width() - from.width());

        centerX.start(from.centerX(), to.centerX(), vx, 0);
        y.start(trackedY(from), trackedY(to), vy, 0);
        width.start(from.width(), to.width(), widthVelocity, 0);
        ratio.start(aspect(from), aspect(to), 0f, 0);
        radius.start(0f, 1f, 0f, 0);
        alpha.start(1f, 0f, 0f, preset.alphaDelayMs);
        rotate.start(0f, 0f, 0f, 0);

        running = true;
        if (scale == 0f) {
            // Animations disabled in developer options: jump to the end.
            end();
            return;
        }
        lastFrameNanos = 0;
        choreographer = Looper.myLooper() != null ? Choreographer.getInstance() : null;
        if (choreographer == null) {
            end();
            return;
        }
        choreographer.postFrameCallback(this);
    }

    /**
     * ColorOS reverse-to-open: keep every channel's current value <b>and velocity</b>, switch to the
     * given preset and send the rect to {@code to} (normally the full window). Corner radius goes
     * back to the window radius and alpha back to opaque.
     */
    public void reverse(RectF to, SpringPreset newPreset) {
        preset = newPreset;
        final float scale = durationScale();
        apply(centerX, newPreset.centerX, scale);
        apply(y, newPreset.y, scale);
        apply(width, newPreset.width, scale);
        apply(ratio, newPreset.ratio, scale);
        apply(radius, newPreset.radius, scale);
        apply(alpha, newPreset.alpha, scale);
        apply(rotate, newPreset.rotate, scale);
        targetRect.set(to);
        centerX.retarget(to.centerX());
        y.retarget(trackedY(to));
        width.retarget(to.width());
        ratio.retarget(aspect(to));
        radius.retarget(0f);
        alpha.retarget(1f);
        if (running && choreographer != null) {
            choreographer.removeFrameCallback(this);
            choreographer.postFrameCallback(this);
        }
    }

    /** New target for the position channels, velocity preserved (ColorOS {@code onTargetPositionChanged}). */
    public void retarget(RectF to) {
        targetRect.set(to);
        centerX.retarget(to.centerX());
        y.retarget(trackedY(to));
        width.retarget(to.width());
        ratio.retarget(aspect(to));
    }

    /** Snaps to the target and reports the end. Safe to call more than once. */
    public void end() {
        if (!running) return;
        for (Spring s : all) s.finish();
        computeRect();
        listener.onUpdate(this, currentRect, progress());
        finish(false);
    }

    /** Stops without moving to the target. */
    public void stop() {
        if (!running) return;
        finish(false);
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) return;
        long dtMs = lastFrameNanos == 0 ? 0 : (frameTimeNanos - lastFrameNanos) / 1_000_000L;
        lastFrameNanos = frameTimeNanos;
        dtMs = Math.min(Math.max(dtMs, 0), MAX_FRAME_MS);

        boolean any = false;
        for (Spring s : all) any |= s.step(dtMs);

        computeRect();
        listener.onUpdate(this, currentRect, progress());

        if (!running) return; // listener may have ended us
        if (any) {
            choreographer.postFrameCallback(this);
        } else {
            finish(true);
        }
    }

    private void finish(boolean natural) {
        running = false;
        if (choreographer != null) choreographer.removeFrameCallback(this);
        listener.onEnd(this, natural);
    }

    private void computeRect() {
        final float w = Math.max(1f, width.getValue());
        final float h = Math.max(1f, w * ratio.getValue());
        final float cx = centerX.getValue();
        final float top = y.getValue() - trackRatio * h;
        currentRect.set(cx - w / 2f, top, cx + w / 2f, top + h);
    }

    /**
     * Pixel-style scale progress: 0 at the start width, 1 at the original target width. Can overshoot
     * past 1 (ColorOS bounce); never below 0, which is where a reversed animation ends up.
     */
    public float progress() {
        final float span = startRect.width() - progressEndWidth;
        if (Math.abs(span) < 0.5f) return width.isRunning() ? 0f : 1f;
        return Math.max(0f, (startRect.width() - width.getValue()) / span);
    }

    private float trackedY(RectF r) {
        return r.top + trackRatio * r.height();
    }

    private static float aspect(RectF r) {
        return r.width() > 0 ? r.height() / r.width() : 1f;
    }

    private static void apply(Spring s, float[] cfg, float durationScale) {
        float k = cfg[0];
        if (durationScale > 0f) k = k / (durationScale * durationScale);
        s.setConfig(k, cfg[1]);
    }

    private static float durationScale() {
        try {
            return ValueAnimator.getDurationScale();
        } catch (Throwable t) {
            return 1f;
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public RectF getCurrentRect() { return currentRect; }
    public RectF getTargetRect() { return targetRect; }
    public RectF getStartRect() { return startRect; }
    public float getAlpha() { return alpha.getValue(); }
    public float getRadiusProgress() { return radius.getValue(); }
    public boolean isRunning() { return running; }
    public SpringPreset getPreset() { return preset; }
}

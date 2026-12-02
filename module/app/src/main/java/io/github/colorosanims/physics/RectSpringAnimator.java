package io.github.colorosanims.physics;

import android.animation.ValueAnimator;
import android.graphics.PointF;
import android.graphics.RectF;
import android.os.Looper;
import android.view.Choreographer;

import io.github.colorosanims.engine.MotionState;
import io.github.colorosanims.physics.SpringPreset.Channel;

/**
 * Port of the ColorOS {@code CustomRectFSpringAnim}: a window/icon rect driven by seven independent
 * springs instead of one progress value.
 *
 * <ul>
 *   <li>{@code centerX} — horizontal center</li>
 *   <li>{@code y} — a tracked point at {@code trackRatio} of the rect height (0 = top, 0.5 = center)</li>
 *   <li>{@code width}</li>
 *   <li>{@code ratio} — aspect (height / width)</li>
 *   <li>{@code radius} — corner "iconness" 0 (window corners) .. 1 (icon corners)</li>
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

        /** Called once when every channel is at rest ({@code natural}), or after {@link #end()} / {@link #stop()}. */
        void onEnd(RectSpringAnimator anim, boolean natural);
    }

    private static final long MAX_FRAME_MS = 48;

    // Minimum visible changes of the nj2 channels (centerX n = 0.1, rectY v = 1, width D = 1, radio N = 0.005,
    // alpha d0 = 0.05, rotate m0 = 0.05). ColorOS radius runs in px with 1 px; ours is 0..1 iconness.
    public final Spring centerX = new Spring("centerX", 0.1f);
    public final Spring y = new Spring("y", 1f);
    public final Spring width = new Spring("width", 1f);
    public final Spring ratio = new Spring("ratio", 0.005f);
    public final Spring radius = new Spring("radius", 0.002f);
    public final Spring alpha = new Spring("alpha", 0.05f);
    public final Spring rotate = new Spring("rotate", 0.05f);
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
    /** Measured frame interval (ColorOS RefreshRateTracker.getSingleFrameMs), ms. */
    private long frameMs = 8;
    private boolean running;

    public RectSpringAnimator(Listener listener) {
        this.listener = listener;
    }

    public void setTrackRatio(float trackRatio) {
        this.trackRatio = Math.max(0f, Math.min(1f, trackRatio));
    }

    /**
     * Fresh start.
     *
     * @param velocityPxPerS fling velocity of the window at release, px/s (may be null)
     */
    public void start(RectF from, RectF to, PointF velocityPxPerS, SpringPreset preset) {
        final MotionState s = new MotionState();
        s.rect.set(from);
        s.trackRatio = trackRatio;
        s.alpha = 1f;
        s.iconness = 0f;
        final float vx = velocityPxPerS != null ? velocityPxPerS.x : 0f;
        final float vy = velocityPxPerS != null ? velocityPxPerS.y : 0f;
        // Width inherits the vertical fling: flinging up shrinks the window faster.
        final float startH = Math.max(1f, from.height());
        final float progressVelocity = clamp(-vy / startH, 0f, 6f);
        s.vCenterX = vx;
        s.vY = vy;
        s.vWidth = progressVelocity * (to.width() - from.width());
        s.vRatio = 0f;
        s.preset = preset;
        startFrom(s, to, preset);
    }

    /** Continues from an inherited state (ColorOS break param): same rect, same per-channel velocity. */
    public void startFrom(MotionState s, RectF to, SpringPreset preset) {
        startFrom(s, to, preset, 1f, 0f);
    }

    /**
     * ColorOS SWIPE_BREAK_LAUNCH ({@code nj2.g} copyNextAnimState): continue from an inherited state but
     * towards a window, i.e. window corners and an opaque window.
     */
    public void startFollow(MotionState s, RectF to, SpringPreset preset) {
        startFrom(s, to, preset, 0f, 1f);
    }

    /**
     * ColorOS {@code nj2.G}: the target follows the finger. Retargets a running spring (velocity kept) or
     * restarts a settled one from where it rests.
     */
    public void follow(RectF to) {
        if (running) {
            if (!targetRect.equals(to)) retarget(to);
            return;
        }
        computeRect();
        if (Math.abs(currentRect.left - to.left) < 0.5f && Math.abs(currentRect.top - to.top) < 0.5f
                && Math.abs(currentRect.right - to.right) < 0.5f && Math.abs(currentRect.bottom - to.bottom) < 0.5f) {
            return;
        }
        final MotionState s = new MotionState();
        snapshot(s);
        startFollow(s, to, preset);
    }

    private void startFrom(MotionState s, RectF to, SpringPreset preset, float radiusTo, float alphaTo) {
        this.preset = preset;
        trackRatio = s.trackRatio;
        startRect.set(s.rect);
        targetRect.set(to);
        currentRect.set(s.rect);
        progressEndWidth = to.width();

        final float scale = durationScale();
        applyAll(preset, scale);

        centerX.start(s.rect.centerX(), to.centerX(), s.vCenterX, delay(Channel.CENTER_X));
        y.start(trackedY(s.rect), trackedY(to), s.vY, delay(Channel.Y));
        width.start(s.rect.width(), to.width(), s.vWidth, delay(Channel.WIDTH));
        ratio.start(aspect(s.rect), aspect(to), s.vRatio, delay(Channel.RATIO));
        radius.start(s.iconness, radiusTo, s.vRadius, delay(Channel.RADIUS));
        alpha.start(s.alpha, alphaTo, s.vAlpha, delay(Channel.ALPHA)); // k8a.h = mAlphaStartDelay
        rotate.start(0f, 0f, 0f, delay(Channel.ROTATE));

        running = true;
        if (scale == 0f) {
            end(); // animations disabled in developer options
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
     * State for another animation to inherit — ColorOS {@code nj2.g} copyNextAnimState: every channel's value and
     * velocity one frame ahead (the next animation starts on the frame this one would have drawn next).
     */
    public void snapshot(MotionState out) {
        final long dt = running ? frameMs : 0;
        final float[] cx = new float[2], ty = new float[2], w = new float[2], ra = new float[2], rad = new float[2], al = new float[2];
        centerX.predict(dt, cx);
        y.predict(dt, ty);
        width.predict(dt, w);
        ratio.predict(dt, ra);
        radius.predict(dt, rad);
        alpha.predict(dt, al);
        final float ww = Math.max(1f, w[0]);
        final float h = Math.max(1f, ww * ra[0]);
        final float top = ty[0] - trackRatio * h;
        out.rect.set(cx[0] - ww / 2f, top, cx[0] + ww / 2f, top + h);
        out.vCenterX = cx[1];
        out.vY = ty[1];
        out.vWidth = w[1];
        out.vRatio = ra[1];
        out.vRadius = rad[1];
        out.vAlpha = al[1];
        out.trackRatio = trackRatio;
        out.alpha = Math.max(0f, Math.min(1f, al[0]));
        out.iconness = Math.max(0f, Math.min(1f, rad[0]));
        out.preset = preset;
        out.progress = progressAt(ww);
    }

    /**
     * ColorOS reverse-to-open: keep every channel's current value <b>and velocity</b>, switch to the
     * given preset and send the rect to {@code to} (the full window). Corner radius goes back to the
     * window radius and alpha back to opaque. Progress keeps its original scale, so Pixel's
     * progress-driven workspace / radius / alpha run backwards with it.
     */
    public void reverse(RectF to, SpringPreset newPreset) {
        preset = newPreset;
        applyAll(newPreset, durationScale());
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

    /** Stops where it is (no snap) and reports the end. */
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
        if (dtMs > 0) frameMs = dtMs;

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
     * Pixel-style scale progress: 0 at the start width, 1 at the target width. Can overshoot past 1
     * (ColorOS bounce); never below 0.
     */
    public float progress() {
        return progressAt(width.getValue());
    }

    private float progressAt(float w) {
        final float span = startRect.width() - progressEndWidth;
        if (Math.abs(span) < 0.5f) return width.isRunning() ? 0f : 1f;
        return Math.max(0f, (startRect.width() - w) / span);
    }

    private float trackedY(RectF r) {
        return r.top + trackRatio * r.height();
    }

    private static float aspect(RectF r) {
        return r.width() > 0 ? r.height() / r.width() : 1f;
    }

    private void applyAll(SpringPreset p, float scale) {
        apply(centerX, p.get(Channel.CENTER_X), scale);
        apply(y, p.get(Channel.Y), scale);
        apply(width, p.get(Channel.WIDTH), scale);
        apply(ratio, p.get(Channel.RATIO), scale);
        apply(radius, p.get(Channel.RADIUS), scale);
        apply(alpha, p.get(Channel.ALPHA), scale);
        apply(rotate, p.get(Channel.ROTATE), scale);
    }

    private long delay(Channel c) {
        return preset.get(c).delayMs;
    }

    /** ColorOS nj2.j: stiffness / durationScale², per-channel rest threshold. */
    static void apply(Spring s, SpringPreset.ChannelSpec cs, float durationScale) {
        float k = cs.stiffness;
        if (durationScale > 0f) k = k / (durationScale * durationScale);
        s.setConfig(k, cs.damping);
        s.setMinVisibleChange(cs.minVisibleChange);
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
    public float getStartWidth() { return startRect.width(); }
    public RectF getTargetRect() { return targetRect; }
    public boolean isRunning() { return running; }
    public SpringPreset getPreset() { return preset; }
    public float getTrackRatio() { return trackRatio; }
}

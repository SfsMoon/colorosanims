package io.github.colorosanims.physics;

/**
 * Spring parameters for one ColorOS animation scene (one {@code im4} table in OplusLauncher).
 *
 * <p>Every pair is {@code {stiffness, dampingRatio}}. Index 0/1 of the ColorOS tables is the user
 * "animation speed" level ({@code AppLaunchAnimSpeedHandler.sSpeedLevel}); we ship level 0.</p>
 *
 * <p>Source: OnePlus 15 {@code CPH2747_17.0.1.201(EX01)}, {@code OplusLauncher.apk}. See
 * {@code docs/RESEARCH.md} for the obfuscated class each preset was read from.</p>
 */
public final class SpringPreset {

    public final String name;
    public final float[] centerX;
    public final float[] y;
    public final float[] width;
    public final float[] ratio;
    public final float[] radius;
    public final float[] alpha;
    public final float[] rotate;
    /** Start delay of the alpha channel, ms. */
    public final long alphaDelayMs;
    /**
     * Window alpha window of the scene ({@code nf8.a}: {@code o7a.x} open, {@code ym9.H} swipe home, {@code n7a.x}
     * remote close): the window fades linearly while the (open) progress or the (close) remaining progress crosses
     * it. {@code null}: the window stays opaque.
     */
    public final float[] windowAlpha;
    /** {@code true} for scenes whose window alpha follows the open progress ({@code nf8.a(…, true, …)}). */
    public final boolean opening;

    private SpringPreset(String name, float[] centerX, float[] y, float[] width, float[] ratio,
                         float[] radius, float[] alpha, float[] rotate, long alphaDelayMs, float[] windowAlpha,
                         boolean opening) {
        this.name = name;
        this.centerX = centerX;
        this.y = y;
        this.width = width;
        this.ratio = ratio;
        this.radius = radius;
        this.alpha = alpha;
        this.rotate = rotate;
        this.alphaDelayMs = alphaDelayMs;
        this.windowAlpha = windowAlpha;
        this.opening = opening;
    }

    private static float[] p(float stiffness, float damping) {
        return new float[]{stiffness, damping};
    }

    /** App launch (LAUNCH_FROM_HOME and other open types) — {@code o7a}. Slightly over-damped, no bounce. */
    public static final SpringPreset OPEN = new SpringPreset("open/o7a",
            p(420f, 1.04f), p(420f, 1.04f), p(420f, 1.04f), p(420f, 1.04f),
            p(400f, 1.0f), p(2000f, 1.0f), p(550f, 1.0f), 20, new float[]{0.2f, 0.5f}, true);

    /** Gesture swipe to home (SWIPE_TO_HOME on phones) — {@code ym9}. Under-damped: the ColorOS bounce. */
    public static final SpringPreset SWIPE_TO_HOME = new SpringPreset("swipeHome/ym9",
            p(200f, 0.82f), p(200f, 0.80f), p(200f, 0.82f), p(200f, 0.82f),
            p(400f, 1.0f), p(1000f, 1.0f), p(550f, 1.0f), 20, new float[]{0.3f, 0.6f}, false);

    /** Non-gesture close to home (REMOTE_CLOSE_TO_HOME, back/predictive back) — {@code n7a}. */
    public static final SpringPreset REMOTE_CLOSE = new SpringPreset("remoteClose/n7a",
            p(250f, 0.84f), p(250f, 0.84f), p(250f, 0.84f), p(250f, 0.84f),
            p(400f, 1.0f), p(3000f, 1.0f), p(550f, 1.0f), 110, new float[]{0.1f, 0.4f}, false);

    /**
     * A new swipe catching an opening (or reversed) window — SWIPE_BREAK_LAUNCH, {@code p7a}: every channel
     * critically damped at 400, so the window chases the finger without overshoot.
     */
    public static final SpringPreset SWIPE_BREAK = new SpringPreset("swipeBreak/p7a",
            p(400f, 1.0f), p(400f, 1.0f), p(400f, 1.0f), p(400f, 1.0f),
            p(400f, 1.0f), p(400f, 1.0f), p(550f, 1.0f), 0, null, true);

    @Override
    public String toString() {
        return name;
    }
}

package io.github.colorosanims.config;

import java.util.EnumMap;
import java.util.Map;

import io.github.colorosanims.config.AnimConfig.Scene;
import io.github.colorosanims.physics.SpringPreset;
import io.github.colorosanims.physics.SpringPreset.Channel;
import io.github.colorosanims.physics.SpringPreset.ChannelSpec;
import io.github.colorosanims.physics.SpringPreset.IconAlphaMode;
import io.github.colorosanims.physics.SpringPreset.WindowAlphaMode;

/**
 * Built-in profiles, read from OnePlus 15 {@code CPH2747_17.0.1.201(EX01)} OplusLauncher. ColorOS indexes every table
 * by {@code AppLaunchAnimSpeedHandler.sSpeedLevel}: level 0 is the default, level 1 the gentler (slower) setting.
 *
 * <p>Window channels: {@code im4} getters m→centerX, o→Y, g→width, n→ratio, l→radius, d→alpha, b→rotate, c→alpha
 * delay. Launcher content: {@code kn5.a} → {@code o7a.z / ym9.z / n7a.z} (scale, alpha and icon blur share it).
 * Wallpaper: {@code OplusDepthController} app_launch 50/1.0, app_exit 40/1.0.</p>
 */
public final class Defaults {

    public static final String COLOROS = "ColorOS";
    public static final String COLOROS_GENTLE = "ColorOS (gentle)";

    private Defaults() {}

    /** Speed level 0. */
    public static AnimConfig colorOs() {
        return build(COLOROS, 0);
    }

    /** Speed level 1. */
    public static AnimConfig colorOsGentle() {
        return build(COLOROS_GENTLE, 1);
    }

    /** Built-in preset of that name (ColorOS levels or {@link Presets}), else ColorOS level 0. */
    public static AnimConfig byProfile(String profile) {
        final AnimConfig p = Presets.byName(profile);
        return p != null ? p : colorOs();
    }

    private static AnimConfig build(String name, int level) {
        final boolean l1 = level == 1;
        final Map<Scene, SpringPreset> s = new EnumMap<>(Scene.class);

        // o7a — open
        final float[] openPos = l1 ? p(420, 1.12f) : p(420, 1.04f);
        final SpringPreset open = scene("open/o7a", true,
                openPos, openPos, openPos, openPos, p(400, 1.0f), p(2000, 1.0f), l1 ? p(400, 1.0f) : p(550, 1.0f), 20,
                p(420, 1.0f), p(50, 1.0f), new float[]{0.2f, 0.5f});
        s.put(Scene.OPEN, open);
        s.put(Scene.REVERSE, rename(open, "reverse/o7a"));
        s.put(Scene.PARALLEL_OPEN, rename(open, "parallelOpen/o7a"));

        // ym9 — gesture swipe home
        final float[] homeX = l1 ? p(120, 0.82f) : p(200, 0.82f);
        final float[] homeY = l1 ? p(110, 0.80f) : p(200, 0.80f);
        final float[] homeContent = l1 ? p(200, 1.0f) : p(300, 1.0f);
        s.put(Scene.SWIPE_HOME, scene("swipeHome/ym9", false,
                homeX, homeY, homeX, homeX, l1 ? p(300, 1.0f) : p(400, 1.0f), l1 ? p(3000, 1.0f) : p(1000, 1.0f),
                l1 ? p(400, 1.0f) : p(550, 1.0f), l1 ? 140 : 20,
                homeContent, p(40, 1.0f), new float[]{0.3f, 0.6f}));

        // n7a — back / remote close
        final float[] closePos = l1 ? p(160, 0.84f) : p(250, 0.84f);
        s.put(Scene.REMOTE_CLOSE, scene("remoteClose/n7a", false,
                closePos, closePos, closePos, closePos, l1 ? p(300, 1.0f) : p(400, 1.0f), p(3000, 1.0f),
                l1 ? p(400, 1.0f) : p(550, 1.0f), l1 ? 140 : 110,
                l1 ? p(200, 1.0f) : p(300, 1.0f), p(40, 1.0f), new float[]{0.1f, 0.4f}));

        // p7a — swipe catching an opening window: critically damped, opaque window; settles into a swipe-home close
        final float[] brk = p(400, 1.0f);
        s.put(Scene.SWIPE_BREAK, new SpringPreset("swipeBreak/p7a", true, channels(
                brk, brk, brk, brk, brk, brk, l1 ? p(400, 1.0f) : p(550, 1.0f), 0, homeContent, p(40, 1.0f)),
                WindowAlphaMode.OPAQUE, null, IconAlphaMode.OPAQUE));

        final AnimConfig.Fling fling = new AnimConfig.Fling(10f,
                new float[]{1.3f, 1.5f}, new float[]{0.4f, 0.6f}, new float[]{9f, 10f},
                new float[]{0.2f, 0.6f}, new float[]{6f, 10f}, 5f, new float[]{0.2f, 0.3f});
        final AnimConfig.Content content = new AnimConfig.Content(0.9f, 0f, 80f, 1f);
        final AnimConfig.Behavior behavior = new AnimConfig.Behavior(true, true, true, true, true, true, true);
        return new AnimConfig(name, s, fling, content, behavior, new AnimConfig.Tuning(1f, 0f));
    }

    private static float[] p(float stiffness, float damping) {
        return new float[]{stiffness, damping};
    }

    private static SpringPreset scene(String name, boolean opening, float[] cx, float[] y, float[] w, float[] ratio,
                                      float[] radius, float[] alpha, float[] rotate, long alphaDelay, float[] content,
                                      float[] zoom, float[] window) {
        return new SpringPreset(name, opening, channels(cx, y, w, ratio, radius, alpha, rotate, alphaDelay, content, zoom),
                WindowAlphaMode.PROGRESS, window, IconAlphaMode.OPAQUE);
    }

    private static ChannelSpec[] channels(float[] cx, float[] y, float[] w, float[] ratio, float[] radius,
                                          float[] alpha, float[] rotate, long alphaDelay, float[] content,
                                          float[] zoom) {
        final ChannelSpec[] out = new ChannelSpec[Channel.values().length];
        out[Channel.CENTER_X.ordinal()] = spec(Channel.CENTER_X, cx, 0);
        out[Channel.Y.ordinal()] = spec(Channel.Y, y, 0);
        out[Channel.WIDTH.ordinal()] = spec(Channel.WIDTH, w, 0);
        out[Channel.RATIO.ordinal()] = spec(Channel.RATIO, ratio, 0);
        out[Channel.RADIUS.ordinal()] = spec(Channel.RADIUS, radius, 0);
        out[Channel.ALPHA.ordinal()] = spec(Channel.ALPHA, alpha, alphaDelay);
        out[Channel.ROTATE.ordinal()] = spec(Channel.ROTATE, rotate, 0);
        out[Channel.CONTENT_SCALE.ordinal()] = spec(Channel.CONTENT_SCALE, content, 0);
        out[Channel.CONTENT_ALPHA.ordinal()] = spec(Channel.CONTENT_ALPHA, content, 0);
        out[Channel.ICON_BLUR.ordinal()] = spec(Channel.ICON_BLUR, content, 0);
        out[Channel.WALLPAPER_ZOOM.ordinal()] = spec(Channel.WALLPAPER_ZOOM, zoom, 0);
        return out;
    }

    private static ChannelSpec spec(Channel c, float[] kz, long delay) {
        return new ChannelSpec(kz[0], kz[1], delay, c.defaultMinVisibleChange);
    }

    private static SpringPreset rename(SpringPreset p, String name) {
        return new SpringPreset(name, p.opening, p.channels(), p.windowAlphaMode, p.windowAlpha, p.iconAlphaMode);
    }
}

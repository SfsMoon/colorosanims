package io.github.colorosanims.config;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.github.colorosanims.config.AnimConfig.Scene;
import io.github.colorosanims.physics.SpringPreset;
import io.github.colorosanims.physics.SpringPreset.Channel;
import io.github.colorosanims.physics.SpringPreset.ChannelSpec;

/**
 * Built-in presets: the two ColorOS speed levels plus variations built on the ColorOS engine (same scenes, channels and
 * alpha logic, different springs). The preset name is the config's {@code profile}.
 */
public final class Presets {

    public static final String BOUNCY = "Упругий";
    public static final String SNAPPY = "Резкий";
    public static final String SILK = "Шёлк";
    public static final String JELLY = "Желе";
    public static final String DEPTH = "Глубина";
    public static final String PIXELISH = "Почти Pixel";

    /** Name and a one-line description for the editor. */
    public static final class Info {
        public final String name, description;

        Info(String name, String description) {
            this.name = name;
            this.description = description;
        }
    }

    private static final List<Info> BUILT_IN = Collections.unmodifiableList(Arrays.asList(
            new Info(Defaults.COLOROS, "Оригинал с OnePlus 15, обычная скорость"),
            new Info(Defaults.COLOROS_GENTLE, "Оригинал, второй уровень скорости ColorOS: мягче и медленнее"),
            new Info(BOUNCY, "Заметный отскок у окна и иконок, живее оригинала"),
            new Info(SNAPPY, "Всё в полтора раза быстрее, без лишних задержек"),
            new Info(SILK, "Медленно и без отскока, мягкое растворение окна в иконку"),
            new Info(JELLY, "Окно пружинит по ширине и пропорциям, как желе"),
            new Info(DEPTH, "Сильнее уходит рабочий стол: глубже масштаб, больше блюра"),
            new Info(PIXELISH, "Пружины без отскока и просвечивающая иконка, как у Pixel")
    ));

    private Presets() {}

    public static List<Info> builtIns() {
        return BUILT_IN;
    }

    public static boolean isBuiltIn(String name) {
        for (Info i : BUILT_IN) if (i.name.equals(name)) return true;
        return false;
    }

    /** The built-in preset of that name, or null. */
    public static AnimConfig byName(String name) {
        if (name == null) return null;
        switch (name) {
            case Defaults.COLOROS: return Defaults.colorOs();
            case Defaults.COLOROS_GENTLE: return Defaults.colorOsGentle();
            case BOUNCY: return bouncy();
            case SNAPPY: return snappy();
            case SILK: return silk();
            case JELLY: return jelly();
            case DEPTH: return depth();
            case PIXELISH: return pixelish();
            default: return null;
        }
    }

    // ------------------------------------------------------------------------------------ presets

    private static boolean opening(Scene s) {
        return s == Scene.OPEN || s == Scene.REVERSE || s == Scene.PARALLEL_OPEN || s == Scene.SWIPE_BREAK;
    }

    private static boolean position(Channel c) {
        return c == Channel.CENTER_X || c == Channel.Y || c == Channel.WIDTH || c == Channel.RATIO;
    }

    private static boolean content(Channel c) {
        return c == Channel.CONTENT_SCALE || c == Channel.CONTENT_ALPHA || c == Channel.ICON_BLUR;
    }

    private interface SceneMap {
        SpringPreset apply(Scene s, SpringPreset p);
    }

    private static AnimConfig scenes(AnimConfig base, String name, SceneMap f) {
        AnimConfig c = base.withProfile(name);
        for (Scene s : Scene.values()) c = c.withScene(s, f.apply(s, c.baseScene(s)));
        return c;
    }

    private static ChannelSpec spec(ChannelSpec cs, float stiffness, float damping, long delay) {
        return cs.with(stiffness, damping, delay);
    }

    /** Under-damped everywhere the eye follows: window position, corners, launcher icons. */
    private static AnimConfig bouncy() {
        return scenes(Defaults.colorOs(), BOUNCY, (s, p) -> p.map((c, cs) -> {
            if (s == Scene.SWIPE_BREAK) return cs;
            if (position(c)) return spec(cs, cs.stiffness, opening(s) ? 0.78f : 0.62f, cs.delayMs);
            if (c == Channel.RADIUS) return spec(cs, cs.stiffness, 0.8f, cs.delayMs);
            if (content(c)) return spec(cs, cs.stiffness, 0.72f, cs.delayMs);
            return cs;
        }));
    }

    /** ColorOS shapes at 1.5× speed (stiffness × 2.25), shorter delays. */
    private static AnimConfig snappy() {
        return scenes(Defaults.colorOs(), SNAPPY, (s, p) -> p.map((c, cs) ->
                spec(cs, cs.stiffness * 2.25f, cs.damping, Math.round(cs.delayMs / 1.5f))));
    }

    /** Slow, critically damped, long window fade over a see-through icon, stronger blur. */
    private static AnimConfig silk() {
        AnimConfig c = scenes(Defaults.colorOs(), SILK, (s, p) -> {
            SpringPreset q = p.map((ch, cs) -> {
                if (ch == Channel.WALLPAPER_ZOOM || ch == Channel.ALPHA) return cs;
                return spec(cs, cs.stiffness * 0.55f, Math.max(1.0f, cs.damping), cs.delayMs);
            });
            if (q.windowAlpha != null && q.windowAlphaMode == SpringPreset.WindowAlphaMode.PROGRESS) {
                q = q.withWindowAlpha(q.windowAlphaMode, q.opening ? new float[]{0.1f, 0.6f} : new float[]{0.2f, 0.75f});
            }
            return q.withIconAlpha(SpringPreset.IconAlphaMode.FOLLOW_WINDOW);
        });
        final AnimConfig.Content k = c.content;
        return c.withContent(new AnimConfig.Content(k.hiddenScale, k.hiddenAlpha, 110f, k.zoomAmount));
    }

    /** Width and aspect wobble, position follows a little softer. */
    private static AnimConfig jelly() {
        return scenes(Defaults.colorOs(), JELLY, (s, p) -> p.map((c, cs) -> {
            if (s == Scene.SWIPE_BREAK) return cs;
            if (c == Channel.WIDTH || c == Channel.RATIO) return spec(cs, cs.stiffness * 0.85f, 0.42f, cs.delayMs);
            if (c == Channel.CENTER_X || c == Channel.Y) return spec(cs, cs.stiffness, 0.72f, cs.delayMs);
            if (c == Channel.RADIUS) return spec(cs, cs.stiffness, 0.6f, cs.delayMs);
            return cs;
        }));
    }

    /** The launcher recedes further: smaller, blurrier, on a slower slightly soft spring. */
    private static AnimConfig depth() {
        final AnimConfig c = scenes(Defaults.colorOs(), DEPTH, (s, p) -> p.map((ch, cs) ->
                content(ch) ? spec(cs, 220f, 0.9f, cs.delayMs) : cs));
        return c.withContent(new AnimConfig.Content(0.82f, 0f, 170f, 1f));
    }

    /** Critically damped window, early cross-fade with a see-through icon, no icon blur. */
    private static AnimConfig pixelish() {
        final AnimConfig c = scenes(Defaults.colorOs(), PIXELISH, (s, p) -> {
            SpringPreset q = p.map((ch, cs) -> position(ch) ? spec(cs, cs.stiffness, 1.0f, cs.delayMs) : cs);
            if (q.windowAlphaMode == SpringPreset.WindowAlphaMode.PROGRESS) {
                q = q.withWindowAlpha(q.windowAlphaMode, q.opening ? new float[]{0.0f, 0.15f} : new float[]{0.25f, 0.75f});
            }
            return q.withIconAlpha(SpringPreset.IconAlphaMode.FOLLOW_WINDOW);
        });
        final AnimConfig.Behavior b = c.behavior;
        return c.withBehavior(new AnimConfig.Behavior(b.reverseOnTap, b.swipeBreak, b.parallelLaunch,
                b.quickSwitchDisabled, b.contentAnim, false, b.wallpaperZoom))
                .withContent(new AnimConfig.Content(0.92f, 0f, c.content.blurMax, c.content.zoomAmount));
    }
}

package io.github.colorosanims.config;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.EnumMap;
import java.util.Map;

import io.github.colorosanims.physics.SpringPreset;
import io.github.colorosanims.physics.SpringPreset.Channel;
import io.github.colorosanims.physics.SpringPreset.ChannelSpec;

/**
 * Everything the animation engine can be tuned with: per-scene springs (window + launcher channels), finger fling
 * mapping, launcher content amounts, behaviour switches and the simple-tab macros (speed, bounce).
 *
 * <p>Immutable. The hooked process holds the current one ({@link #get()}); every animation reads its scene once at
 * start, so a config change applies from the next animation on. JSON is the exchange format with the editor:
 * missing fields keep the base values, out-of-range values are clamped.</p>
 */
public final class AnimConfig {

    public static final int VERSION = 1;

    /** Animation scenes; each has its own {@link SpringPreset}. */
    public enum Scene {
        /** App launch from an icon (ColorOS o7a). */
        OPEN("open"),
        /** Gesture swipe to home (ym9). */
        SWIPE_HOME("swipeHome"),
        /** Back / non-gesture close to home (n7a). */
        REMOTE_CLOSE("remoteClose"),
        /** A closing window turning back into the app (tap on its icon, open during a close). */
        REVERSE("reverse"),
        /** A swipe catching an opening window (p7a). */
        SWIPE_BREAK("swipeBreak"),
        /** Another app launched while a window flies home. */
        PARALLEL_OPEN("parallelOpen");

        public final String key;

        Scene(String key) {
            this.key = key;
        }
    }

    /** Finger fling → close-spring velocities (ColorOS etb VelocityParams). Ranges are {lo, hi} lerped by icon height. */
    public static final class Fling {
        public final float maxWidthV, maxRatioV;
        public final float[] widthStrategy, xScale, maxXV, yScale, maxYV, yExtra;

        public Fling(float maxWidthV, float[] widthStrategy, float[] xScale, float[] maxXV, float[] yScale,
                     float[] maxYV, float maxRatioV, float[] yExtra) {
            this.maxWidthV = maxWidthV;
            this.widthStrategy = widthStrategy;
            this.xScale = xScale;
            this.maxXV = maxXV;
            this.yScale = yScale;
            this.maxYV = maxYV;
            this.maxRatioV = maxRatioV;
            this.yExtra = yExtra;
        }
    }

    /** Launcher content during a transition (ColorOS kn5 / WorkSpaceScrimView / OplusDepthController). */
    public static final class Content {
        /** Scale and alpha of the other icons while an app covers the screen. */
        public final float hiddenScale, hiddenAlpha;
        /** Icon blur radius at full progress, px. */
        public final float blurMax;
        /** Wallpaper zoom while an app is open, 0..1 of the framework's max zoom. */
        public final float zoomAmount;

        public Content(float hiddenScale, float hiddenAlpha, float blurMax, float zoomAmount) {
            this.hiddenScale = hiddenScale;
            this.hiddenAlpha = hiddenAlpha;
            this.blurMax = blurMax;
            this.zoomAmount = zoomAmount;
        }
    }

    /** Behaviour switches. */
    public static final class Behavior {
        public final boolean reverseOnTap, swipeBreak, parallelLaunch, quickSwitchDisabled, contentAnim, iconBlur,
                wallpaperZoom;

        public Behavior(boolean reverseOnTap, boolean swipeBreak, boolean parallelLaunch, boolean quickSwitchDisabled,
                        boolean contentAnim, boolean iconBlur, boolean wallpaperZoom) {
            this.reverseOnTap = reverseOnTap;
            this.swipeBreak = swipeBreak;
            this.parallelLaunch = parallelLaunch;
            this.quickSwitchDisabled = quickSwitchDisabled;
            this.contentAnim = contentAnim;
            this.iconBlur = iconBlur;
            this.wallpaperZoom = wallpaperZoom;
        }
    }

    /**
     * Simple-tab macros applied on top of the scenes: {@code speed} multiplies every spring's natural frequency
     * (stiffness × speed², delays ÷ speed); {@code bounce} −1..1 lowers (more bounce) or raises the damping of the
     * window position channels.
     */
    public static final class Tuning {
        public final float speed, bounce;

        public Tuning(float speed, float bounce) {
            this.speed = speed;
            this.bounce = bounce;
        }
    }

    private static volatile AnimConfig current = Defaults.colorOs();

    public final String profile;
    private final Map<Scene, SpringPreset> base;
    private final Map<Scene, SpringPreset> resolved = new EnumMap<>(Scene.class);
    public final Fling fling;
    public final Content content;
    public final Behavior behavior;
    public final Tuning tuning;

    public AnimConfig(String profile, Map<Scene, SpringPreset> scenes, Fling fling, Content content, Behavior behavior,
                      Tuning tuning) {
        this.profile = profile;
        this.base = new EnumMap<>(scenes);
        for (Scene s : Scene.values()) {
            if (!base.containsKey(s)) throw new IllegalArgumentException("scene " + s + " missing");
        }
        this.fling = fling;
        this.content = content;
        this.behavior = behavior;
        this.tuning = tuning;
        for (Scene s : Scene.values()) resolved.put(s, resolve(base.get(s), tuning));
    }

    public static AnimConfig get() {
        return current;
    }

    public static void set(AnimConfig c) {
        if (c != null) current = c;
    }

    /** Springs of the scene with the simple-tab macros applied: what the engine runs. */
    public SpringPreset scene(Scene s) {
        return resolved.get(s);
    }

    /** Springs of the scene as edited (no macros). */
    public SpringPreset baseScene(Scene s) {
        return base.get(s);
    }

    // ------------------------------------------------------------------------------------ copies (editor)

    public AnimConfig withScene(Scene s, SpringPreset p) {
        final Map<Scene, SpringPreset> m = new EnumMap<>(base);
        m.put(s, p);
        return new AnimConfig(profile, m, fling, content, behavior, tuning);
    }

    public AnimConfig withProfile(String name) {
        return new AnimConfig(name, base, fling, content, behavior, tuning);
    }

    public AnimConfig withTuning(Tuning t) {
        return new AnimConfig(profile, base, fling, content, behavior, t);
    }

    public AnimConfig withBehavior(Behavior b) {
        return new AnimConfig(profile, base, fling, content, b, tuning);
    }

    public AnimConfig withContent(Content c) {
        return new AnimConfig(profile, base, fling, c, behavior, tuning);
    }

    public AnimConfig withFling(Fling f) {
        return new AnimConfig(profile, base, f, content, behavior, tuning);
    }

    private static SpringPreset resolve(SpringPreset p, Tuning t) {
        if (t.speed == 1f && t.bounce == 0f) return p;
        return p.map((c, cs) -> {
            final float k = cs.stiffness * t.speed * t.speed;
            final long delay = Math.round(cs.delayMs / t.speed);
            float z = cs.damping;
            if (c == Channel.CENTER_X || c == Channel.Y || c == Channel.WIDTH || c == Channel.RATIO) {
                z = clamp(z * (1f - 0.35f * t.bounce), 0.3f, 2f);
            }
            return cs.with(k, z, delay);
        });
    }

    // ------------------------------------------------------------------------------------ JSON

    public JSONObject toJson() {
        try {
            final JSONObject o = new JSONObject();
            o.put("version", VERSION);
            o.put("profile", profile);
            o.put("tuning", new JSONObject().put("speed", tuning.speed).put("bounce", tuning.bounce));
            o.put("behavior", new JSONObject()
                    .put("reverseOnTap", behavior.reverseOnTap)
                    .put("swipeBreak", behavior.swipeBreak)
                    .put("parallelLaunch", behavior.parallelLaunch)
                    .put("quickSwitchDisabled", behavior.quickSwitchDisabled)
                    .put("contentAnim", behavior.contentAnim)
                    .put("iconBlur", behavior.iconBlur)
                    .put("wallpaperZoom", behavior.wallpaperZoom));
            o.put("content", new JSONObject()
                    .put("hiddenScale", content.hiddenScale)
                    .put("hiddenAlpha", content.hiddenAlpha)
                    .put("blurMax", content.blurMax)
                    .put("zoomAmount", content.zoomAmount));
            o.put("fling", new JSONObject()
                    .put("maxWidthV", fling.maxWidthV)
                    .put("widthStrategy", pair(fling.widthStrategy))
                    .put("xScale", pair(fling.xScale))
                    .put("maxXV", pair(fling.maxXV))
                    .put("yScale", pair(fling.yScale))
                    .put("maxYV", pair(fling.maxYV))
                    .put("maxRatioV", fling.maxRatioV)
                    .put("yExtra", pair(fling.yExtra)));
            final JSONObject scenes = new JSONObject();
            for (Scene s : Scene.values()) scenes.put(s.key, sceneJson(base.get(s)));
            o.put("scenes", scenes);
            return o;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JSONObject sceneJson(SpringPreset p) throws JSONException {
        final JSONObject o = new JSONObject();
        final JSONObject wa = new JSONObject().put("mode", p.windowAlphaMode.name().toLowerCase());
        if (p.windowAlpha != null) wa.put("lo", p.windowAlpha[0]).put("hi", p.windowAlpha[1]);
        o.put("windowAlpha", wa);
        o.put("iconAlpha", p.iconAlphaMode.name().toLowerCase());
        final JSONObject ch = new JSONObject();
        for (Channel c : Channel.values()) {
            final ChannelSpec cs = p.get(c);
            ch.put(c.key, new JSONObject().put("k", cs.stiffness).put("z", cs.damping).put("delay", cs.delayMs)
                    .put("mvc", cs.minVisibleChange));
        }
        o.put("channels", ch);
        return o;
    }

    private static org.json.JSONArray pair(float[] v) throws JSONException {
        return new org.json.JSONArray().put(v[0]).put(v[1]);
    }

    /**
     * Parses a config; every missing or broken field keeps the value from {@code base}, numbers are clamped to sane
     * ranges.
     */
    public static AnimConfig fromJson(String json, AnimConfig base) throws JSONException {
        final JSONObject o = new JSONObject(json);
        final String profile = o.optString("profile", base.profile);

        final JSONObject t = o.optJSONObject("tuning");
        final Tuning tuning = t == null ? base.tuning : new Tuning(
                clamp(f(t, "speed", base.tuning.speed), 0.25f, 4f),
                clamp(f(t, "bounce", base.tuning.bounce), -1f, 1f));

        final JSONObject b = o.optJSONObject("behavior");
        final Behavior bb = base.behavior;
        final Behavior behavior = b == null ? bb : new Behavior(
                b.optBoolean("reverseOnTap", bb.reverseOnTap),
                b.optBoolean("swipeBreak", bb.swipeBreak),
                b.optBoolean("parallelLaunch", bb.parallelLaunch),
                b.optBoolean("quickSwitchDisabled", bb.quickSwitchDisabled),
                b.optBoolean("contentAnim", bb.contentAnim),
                b.optBoolean("iconBlur", bb.iconBlur),
                b.optBoolean("wallpaperZoom", bb.wallpaperZoom));

        final JSONObject c = o.optJSONObject("content");
        final Content cb = base.content;
        final Content content = c == null ? cb : new Content(
                clamp(f(c, "hiddenScale", cb.hiddenScale), 0.5f, 1.2f),
                clamp(f(c, "hiddenAlpha", cb.hiddenAlpha), 0f, 1f),
                clamp(f(c, "blurMax", cb.blurMax), 0f, 300f),
                clamp(f(c, "zoomAmount", cb.zoomAmount), 0f, 1f));

        final JSONObject fl = o.optJSONObject("fling");
        final Fling fb = base.fling;
        final Fling fling = fl == null ? fb : new Fling(
                clamp(f(fl, "maxWidthV", fb.maxWidthV), 0f, 100f),
                range(fl, "widthStrategy", fb.widthStrategy),
                range(fl, "xScale", fb.xScale),
                range(fl, "maxXV", fb.maxXV),
                range(fl, "yScale", fb.yScale),
                range(fl, "maxYV", fb.maxYV),
                clamp(f(fl, "maxRatioV", fb.maxRatioV), 0f, 100f),
                range(fl, "yExtra", fb.yExtra));

        final Map<Scene, SpringPreset> scenes = new EnumMap<>(Scene.class);
        final JSONObject sc = o.optJSONObject("scenes");
        for (Scene s : Scene.values()) {
            final SpringPreset bp = base.baseScene(s);
            final JSONObject so = sc == null ? null : sc.optJSONObject(s.key);
            scenes.put(s, so == null ? bp : parseScene(so, bp));
        }
        return new AnimConfig(profile, scenes, fling, content, behavior, tuning);
    }

    private static SpringPreset parseScene(JSONObject o, SpringPreset base) {
        SpringPreset.WindowAlphaMode mode = base.windowAlphaMode;
        float[] window = base.windowAlpha;
        final JSONObject wa = o.optJSONObject("windowAlpha");
        if (wa != null) {
            mode = parseEnum(SpringPreset.WindowAlphaMode.class, wa.optString("mode", null), mode);
            if (wa.has("lo") || wa.has("hi")) {
                final float[] w0 = window != null ? window : new float[]{0f, 1f};
                float lo = clamp(f(wa, "lo", w0[0]), 0f, 0.99f);
                float hi = clamp(f(wa, "hi", w0[1]), 0.01f, 1f);
                if (hi <= lo) hi = Math.min(1f, lo + 0.01f);
                window = new float[]{lo, hi};
            }
        }
        final SpringPreset.IconAlphaMode icon = parseEnum(SpringPreset.IconAlphaMode.class,
                o.optString("iconAlpha", null), base.iconAlphaMode);
        final ChannelSpec[] channels = base.channels();
        final JSONObject ch = o.optJSONObject("channels");
        if (ch != null) {
            for (Channel c : Channel.values()) {
                final JSONObject co = ch.optJSONObject(c.key);
                if (co == null) continue;
                final ChannelSpec bc = channels[c.ordinal()];
                channels[c.ordinal()] = new ChannelSpec(
                        clamp(f(co, "k", bc.stiffness), 1f, 20000f),
                        clamp(f(co, "z", bc.damping), 0.05f, 3f),
                        Math.max(0L, Math.min(2000L, co.optLong("delay", bc.delayMs))),
                        clamp(f(co, "mvc", bc.minVisibleChange), 1e-5f, 100f));
            }
        }
        return new SpringPreset(base.name, base.opening, channels, mode, window, icon);
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> cls, String v, E def) {
        if (v == null) return def;
        try {
            return Enum.valueOf(cls, v.toUpperCase());
        } catch (IllegalArgumentException e) {
            return def;
        }
    }

    private static float[] range(JSONObject o, String key, float[] def) {
        final org.json.JSONArray a = o.optJSONArray(key);
        if (a == null || a.length() != 2) return def;
        final float lo = clamp((float) a.optDouble(0, def[0]), 0f, 100f);
        final float hi = clamp((float) a.optDouble(1, def[1]), 0f, 100f);
        return new float[]{Math.min(lo, hi), Math.max(lo, hi)};
    }

    private static float f(JSONObject o, String key, float def) {
        final double v = o.optDouble(key, def);
        return Double.isNaN(v) || Double.isInfinite(v) ? def : (float) v;
    }

    static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}

package io.github.colorosanims.physics;

/**
 * Springs of one animation scene: ColorOS {@code im4} table (window channels) plus the launcher content springs
 * the scene drives ({@code kn5.a} → {@code o7a.z / ym9.z / n7a.z}, wallpaper {@code app_launch / app_exit}).
 *
 * <p>Immutable; built by {@link io.github.colorosanims.config.AnimConfig} from defaults or the user's config.</p>
 */
public final class SpringPreset {

    /** Every value the engine animates with its own spring. */
    public enum Channel {
        // window (ColorOS nj2 / CustomRectFSpringAnim$SpringChannel); minimum visible changes from nj2
        CENTER_X("centerX", 0.1f, true),
        Y("y", 1f, true),
        WIDTH("width", 1f, true),
        RATIO("ratio", 0.005f, true),
        RADIUS("radius", 0.002f, true),
        ALPHA("alpha", 0.05f, true),
        ROTATE("rotate", 0.05f, true),
        // launcher (ColorOS LauncherContentAnimManager / OplusDepthController)
        CONTENT_SCALE("contentScale", 0.0005f, false),
        CONTENT_ALPHA("contentAlpha", 0.002f, false),
        ICON_BLUR("iconBlur", 0.002f, false),
        WALLPAPER_ZOOM("wallpaperZoom", 0.0005f, false);

        public final String key;
        public final float defaultMinVisibleChange;
        public final boolean window;

        Channel(String key, float defaultMinVisibleChange, boolean window) {
            this.key = key;
            this.defaultMinVisibleChange = defaultMinVisibleChange;
            this.window = window;
        }
    }

    /** Where the window alpha comes from. */
    public enum WindowAlphaMode {
        /** ColorOS {@code nf8.a}: linear window over the spring progress. */
        PROGRESS,
        /** The scene's own alpha spring channel (ColorOS uses it for widgets). */
        CHANNEL,
        /** Window stays opaque. */
        OPAQUE
    }

    /** Floating icon under the window. */
    public enum IconAlphaMode {
        /** ColorOS {@code ko4.f}: the icon surface stays opaque under the window. */
        OPAQUE,
        /** Icon = 1 − window alpha (Pixel-like see-through cross-fade). */
        FOLLOW_WINDOW
    }

    /** One spring: stiffness, damping ratio, start delay, rest threshold. */
    public static final class ChannelSpec {
        public final float stiffness;
        public final float damping;
        public final long delayMs;
        public final float minVisibleChange;

        public ChannelSpec(float stiffness, float damping, long delayMs, float minVisibleChange) {
            this.stiffness = stiffness;
            this.damping = damping;
            this.delayMs = delayMs;
            this.minVisibleChange = minVisibleChange;
        }

        public ChannelSpec with(float stiffness, float damping, long delayMs) {
            return new ChannelSpec(stiffness, damping, delayMs, minVisibleChange);
        }

        public ChannelSpec withMinVisibleChange(float mvc) {
            return new ChannelSpec(stiffness, damping, delayMs, mvc);
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof ChannelSpec)) return false;
            final ChannelSpec c = (ChannelSpec) o;
            return c.stiffness == stiffness && c.damping == damping && c.delayMs == delayMs
                    && c.minVisibleChange == minVisibleChange;
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(stiffness, damping, delayMs, minVisibleChange);
        }

        @Override
        public String toString() {
            return stiffness + "/" + damping + (delayMs > 0 ? "+" + delayMs + "ms" : "");
        }
    }

    public final String name;
    /** Window alpha follows the open progress ({@code nf8.a(…, true, …)}); otherwise the remaining close progress. */
    public final boolean opening;
    private final ChannelSpec[] channels;
    public final WindowAlphaMode windowAlphaMode;
    /** {lo, hi} window of {@link WindowAlphaMode#PROGRESS}. */
    public final float[] windowAlpha;
    public final IconAlphaMode iconAlphaMode;

    public SpringPreset(String name, boolean opening, ChannelSpec[] channels, WindowAlphaMode windowAlphaMode,
                        float[] windowAlpha, IconAlphaMode iconAlphaMode) {
        if (channels.length != Channel.values().length) throw new IllegalArgumentException("channels");
        this.name = name;
        this.opening = opening;
        this.channels = channels.clone();
        this.windowAlphaMode = windowAlphaMode;
        this.windowAlpha = windowAlpha == null ? null : windowAlpha.clone();
        this.iconAlphaMode = iconAlphaMode;
    }

    public ChannelSpec get(Channel c) {
        return channels[c.ordinal()];
    }

    /** Copy with every channel changed by {@code f}. */
    public SpringPreset map(java.util.function.BiFunction<Channel, ChannelSpec, ChannelSpec> f) {
        final ChannelSpec[] out = new ChannelSpec[channels.length];
        for (Channel c : Channel.values()) out[c.ordinal()] = f.apply(c, channels[c.ordinal()]);
        return new SpringPreset(name, opening, out, windowAlphaMode, windowAlpha, iconAlphaMode);
    }

    public ChannelSpec[] channels() {
        return channels.clone();
    }

    public SpringPreset withChannel(Channel c, ChannelSpec spec) {
        final ChannelSpec[] out = channels.clone();
        out[c.ordinal()] = spec;
        return new SpringPreset(name, opening, out, windowAlphaMode, windowAlpha, iconAlphaMode);
    }

    public SpringPreset withWindowAlpha(WindowAlphaMode mode, float[] window) {
        return new SpringPreset(name, opening, channels, mode, window, iconAlphaMode);
    }

    public SpringPreset withIconAlpha(IconAlphaMode mode) {
        return new SpringPreset(name, opening, channels, windowAlphaMode, windowAlpha, mode);
    }

    @Override
    public String toString() {
        return name;
    }
}

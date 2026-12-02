package io.github.colorosanims.physics;

/**
 * Window and icon alpha of an app transition, ColorOS style. ColorOS does not fade an app window by time or by an
 * interpolator: the window alpha is a linear window over the rect spring's progress ({@code nf8.a}), and the icon
 * surface under a closing window stays opaque ({@code ko4.f}). The spring's own alpha channel is only used for widgets.
 */
public final class WindowAlpha {

    /** ko4.f: an opening window hides the icon surface once it is more than this opaque. */
    private static final float OPEN_ICON_CUT = 0.15f;

    private WindowAlpha() {}

    /**
     * ColorOS {@code nf8.a(surfaceParams, opening, 1)}.
     *
     * @param preset   scene (its {@link SpringPreset#windowAlpha} window); {@code null} or no window → opaque
     * @param progress     the spring's width progress, 0 at the start rect, 1 at the target ({@code nj2.z0})
     * @param channelAlpha the scene's alpha channel value, used by {@link SpringPreset.WindowAlphaMode#CHANNEL}
     */
    public static float window(SpringPreset preset, float progress, float channelAlpha) {
        if (preset == null) return 1f;
        if (preset.windowAlphaMode == SpringPreset.WindowAlphaMode.CHANNEL) return clamp01(channelAlpha);
        if (preset.windowAlphaMode == SpringPreset.WindowAlphaMode.OPAQUE || preset.windowAlpha == null) return 1f;
        final float p = clamp01(progress);
        final float b = preset.opening ? p : 1f - p;
        final float lo = preset.windowAlpha[0], hi = preset.windowAlpha[1];
        return clamp01((b - lo) / (hi - lo));
    }

    /**
     * ColorOS {@code ko4.f}: the icon surface stays opaque under the window; only an open continued from a break param
     * ({@code ch7}: {@code y2c.m}) hides it once the window is more than 15 % opaque.
     */
    public static float icon(SpringPreset preset, boolean opening, boolean merged, float windowAlpha) {
        if (preset != null && preset.iconAlphaMode == SpringPreset.IconAlphaMode.FOLLOW_WINDOW) return 1f - windowAlpha;
        if (opening && merged) return windowAlpha <= OPEN_ICON_CUT ? 1f : 0f;
        return 1f;
    }

    /**
     * ColorOS {@code ej2} reverseToOpen: the reversed spring keeps its close listener, its progress remapped from
     * {@code A0} (progress at the reverse) down to 0 at the full window ({@code hj2}, {@code D0}).
     */
    public static float reversedProgress(float a0, float width, float widthAtReverse, float fullWidth) {
        if (Math.abs(fullWidth - widthAtReverse) < 0.5f) return 0f;
        return clamp01(a0 * (1f - Math.abs(width - widthAtReverse) / Math.abs(fullWidth - widthAtReverse)));
    }

    /** {@code Utilities.getValidProgress} bounded to 0..1, as {@code hj2} feeds it. */
    public static float progress(float width, float startWidth, float targetWidth) {
        if (Float.compare(startWidth, targetWidth) == 0) return 0f;
        return clamp01(Math.abs(width - startWidth) / Math.abs(targetWidth - startWidth));
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}

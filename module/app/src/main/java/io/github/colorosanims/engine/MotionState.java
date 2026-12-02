package io.github.colorosanims.engine;

import android.graphics.RectF;

/**
 * Live state of a rect spring that another animation can inherit — the ColorOS "break param"
 * ({@code y2c}): current rect, per-channel velocity, tracking pivot, window alpha and radius progress.
 */
public final class MotionState {
    public final RectF rect = new RectF();
    /** px/s */
    public float vCenterX, vY, vWidth;
    /** aspect (h/w) per second */
    public float vRatio;
    /** iconness per second, window alpha per second (ColorOS copyNextAnimState inherits all seven channels) */
    public float vRadius, vAlpha;
    /** Preset of the animation this state comes from (its window-alpha window, ColorOS nf8.a), or null. */
    public io.github.colorosanims.physics.SpringPreset preset;
    /** Width progress of that animation at the snapshot (ColorOS {@code z0}, kept as {@code A0} by a reverse). */
    public float progress;
    public float trackRatio = 0.5f;
    public float alpha = 1f;
    /** 0 = window corners, 1 = icon corners */
    public float iconness;
    public long uptimeMs;

    public void copyFrom(MotionState o) {
        rect.set(o.rect);
        vCenterX = o.vCenterX;
        vY = o.vY;
        vWidth = o.vWidth;
        vRatio = o.vRatio;
        vRadius = o.vRadius;
        vAlpha = o.vAlpha;
        preset = o.preset;
        progress = o.progress;
        trackRatio = o.trackRatio;
        alpha = o.alpha;
        iconness = o.iconness;
        uptimeMs = o.uptimeMs;
    }

    @Override
    public String toString() {
        return rect.toShortString() + " v=(" + (int) vCenterX + "," + (int) vY + ",w" + (int) vWidth
                + ") track=" + trackRatio + " alpha=" + alpha + " icon=" + iconness;
    }
}

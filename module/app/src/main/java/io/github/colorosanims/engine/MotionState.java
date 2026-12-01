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

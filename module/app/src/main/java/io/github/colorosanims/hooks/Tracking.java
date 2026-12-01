package io.github.colorosanims.hooks;

import android.content.res.Resources;
import android.graphics.RectF;

/** ColorOS {@code nf8.getTrackingTopRatio}: which point of the window follows the icon vertically. */
final class Tracking {

    private Tracking() {}

    /**
     * Icon near the top of the workspace → track the window top (0); icon at the hotseat → track the
     * window center (0.5). Workspace bounds are approximated from the display height.
     */
    static float ratioFor(RectF iconRect) {
        final int h = Resources.getSystem().getDisplayMetrics().heightPixels;
        final float top = h * 0.10f;
        final float bottom = h * 0.92f;
        if (bottom <= top) return 0.5f;
        final float f = (iconRect.top - top) / (bottom - top) * 0.5f;
        return Math.max(0f, Math.min(0.5f, f));
    }
}

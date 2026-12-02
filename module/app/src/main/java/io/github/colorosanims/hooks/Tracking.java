package io.github.colorosanims.hooks;

import android.content.res.Resources;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import io.github.colorosanims.engine.ContentEngine;

/** ColorOS {@code nf8.g} getTrackingTopRatio: which point of the window follows the icon vertically. */
final class Tracking {

    /** ColorOS subtracts {@code Const.ERROR_CODE_NON_EXIST} (−200) px from the hotseat bottom. */
    private static final int HOTSEAT_BOTTOM_OFFSET = -200;

    private Tracking() {}

    /**
     * Icon at the top of the first workspace page → track the window top (0); towards the hotseat → the window
     * center (0.5): {@code mapToRange(icon.top, firstScreenTop, hotseatBottom − 200, 0, 0.5)}, clamped
     * ({@code WorkspaceBoundsQueryUtil}).
     */
    static float ratioFor(RectF iconRect) {
        final float[] b = bounds();
        final float top = b[0], bottom = b[1];
        if (bottom - top <= 0f) return 0.5f;
        final float f = (iconRect.top - top) / (bottom - top) * 0.5f;
        return Math.max(0f, Math.min(0.5f, f));
    }

    /** {first workspace page top, hotseat bottom − 200} on screen, untransformed (our content scale ignored). */
    private static float[] bounds() {
        final ContentEngine ce = ContentEngine.get();
        final View[] roots = ce != null ? ce.contentRoots() : new View[0];
        View hotseat = null, workspace = null;
        if (roots.length == 2) {
            hotseat = roots[0];
            workspace = roots[1];
        }
        final View firstPage = workspace instanceof ViewGroup && ((ViewGroup) workspace).getChildCount() > 0
                ? ((ViewGroup) workspace).getChildAt(0) : null;
        if (firstPage != null && firstPage.isLaidOut() && hotseat != null && hotseat.isLaidOut() && hotseat.getHeight() > 0) {
            return new float[]{layoutTop(firstPage), layoutTop(hotseat) + hotseat.getHeight() + HOTSEAT_BOTTOM_OFFSET};
        }
        // Launcher not attached yet: the usual phone layout.
        final int h = Resources.getSystem().getDisplayMetrics().heightPixels;
        return new float[]{h * 0.10f, h * 0.92f + HOTSEAT_BOTTOM_OFFSET};
    }

    /** Top of the view in its window from layout positions only (no transforms; the launcher window is full screen). */
    private static float layoutTop(View v) {
        float y = 0f;
        View cur = v;
        while (cur != null) {
            y += cur.getTop();
            final ViewParent p = cur.getParent();
            if (!(p instanceof View)) break;
            cur = (View) p;
            y -= cur.getScrollY();
        }
        return y;
    }
}

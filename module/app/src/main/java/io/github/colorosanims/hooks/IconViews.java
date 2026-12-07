package io.github.colorosanims.hooks;

import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayDeque;

import io.github.colorosanims.engine.ContentEngine;

/** The launcher's own icon views (workspace, hotseat) — ColorOS mOriginalIcon. */
final class IconViews {

    private IconViews() {}

    /** Icon view of {@code pkg} on the workspace / hotseat nearest to {@code near}, or null. */
    static View find(String pkg, RectF near) {
        final ContentEngine ce = ContentEngine.get();
        if (ce == null || pkg == null) return null;
        View best = null;
        float bestDist = Float.MAX_VALUE;
        final int[] loc = new int[2];
        final ArrayDeque<View> stack = new ArrayDeque<>();
        for (View root : ce.contentRoots()) if (root != null) stack.push(root);
        while (!stack.isEmpty()) {
            final View v = stack.pop();
            if (v instanceof ViewGroup) {
                final ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) stack.push(g.getChildAt(i));
                continue;
            }
            if (v.getTag() == null || !pkg.equals(IconClickHook.targetPackage(v.getTag()))) continue;
            v.getLocationOnScreen(loc);
            final float cx = loc[0] + v.getWidth() * v.getScaleX() / 2f, cy = loc[1] + v.getHeight() * v.getScaleY() / 2f;
            final float dist = (float) Math.hypot(cx - near.centerX(), cy - near.centerY());
            if (dist < bestDist) {
                bestDist = dist;
                best = v;
            }
        }
        return best;
    }

    /** On-screen bounds of the view (scale included). */
    static void bounds(View v, RectF out) {
        final int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        out.set(loc[0], loc[1], loc[0] + v.getWidth() * v.getScaleX(), loc[1] + v.getHeight() * v.getScaleY());
    }
}

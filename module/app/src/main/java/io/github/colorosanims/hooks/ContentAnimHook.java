package io.github.colorosanims.hooks;

import android.animation.Animator;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.util.Log;
import android.util.Pair;
import android.view.View;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.colorosanims.physics.SpringInterpolator;
import io.github.libxposed.api.XposedModule;

/**
 * Launcher content (the other workspace icons, hotseat, search bar) during app open / close,
 * ColorOS style.
 *
 * <p>ColorOS {@code LauncherContentAnimManager.startLauncherContentAnim} ({@code kn5}): the whole
 * launcher content scales and fades on one spring — open: scale 1 → 0.9, alpha 1 → 0 with
 * {@code o7a.z} (420 / 1.0); close: scale 0.9 → 1, alpha 0 → 1 with {@code ym9.z} / {@code n7a.z}
 * (300 / 1.0); target scale from {@code zqb.g(type).b} = 0.9 on phones.</p>
 *
 * <p>Pixel: open = {@code QuickstepTransitionManager.getLauncherContentAnimator} (Workspace + Hotseat
 * scale to {@code workspaceContentScale}, 350 ms DECELERATE_1_5, no fade); close =
 * {@code ScalingWorkspaceRevealAnim} (scale 0.85 → 1 on a PathInterpolator, alpha in the first 20%,
 * 1000 ms PendingAnimation). Both are re-targeted in place: values, duration and curve become the
 * ColorOS spring ({@link SpringInterpolator}), so no second animator fights over the views.
 * The floating icon lives inside Pixel's DragLayer, so the DragLayer itself is not scaled (ColorOS
 * draws its icon on a separate surface); Workspace + Hotseat get the motion instead.</p>
 */
public final class ContentAnimHook {

    private static final String TAG = "ColorOSAnims";
    private static final float CONTENT_SCALE = 0.9f;

    private final XposedModule xp;
    private final ClassLoader cl;
    private final SpringInterpolator openSpring = new SpringInterpolator(420f, 1.0f);
    private final SpringInterpolator closeSpring = new SpringInterpolator(300f, 1.0f);

    public ContentAnimHook(XposedModule xp, ClassLoader cl) {
        this.xp = xp;
        this.cl = cl;
    }

    public void install() throws Exception {
        final Class<?> qtm = cl.loadClass("com.android.launcher3.QuickstepTransitionManager");
        final Method content = Reflect.methodByArity(qtm, "getLauncherContentAnimator", 3);
        xp.hook(content).intercept(chain -> {
            final Object r = chain.proceed();
            try {
                if (Boolean.TRUE.equals(chain.getArg(1)) && r instanceof Pair) return retargetOpen((Pair<?, ?>) r);
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "content open retarget failed", t);
            }
            return r;
        });

        final Class<?> reveal = cl.loadClass("com.android.quickstep.util.ScalingWorkspaceRevealAnim");
        xp.hook(Reflect.method(reveal, "getAnimators")).intercept(chain -> {
            final Object r = chain.proceed();
            try {
                if (r instanceof AnimatorSet) retargetClose((AnimatorSet) r);
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "content close retarget failed", t);
            }
            return r;
        });
        for (Method m : reveal.getDeclaredMethods()) {
            if (m.getName().equals("start")) xp.deoptimize(m);
        }
        xp.log(Log.INFO, TAG, "Launcher content hooked (open " + openSpring.durationMs() + "ms, close "
                + closeSpring.durationMs() + "ms)");
    }

    /** Open: Workspace/Hotseat/QSB scale → 0.9 and fade → 0 on the ColorOS open spring. */
    private Object retargetOpen(Pair<?, ?> pair) {
        if (!(pair.first instanceof AnimatorSet)) return pair;
        final AnimatorSet set = (AnimatorSet) pair.first;
        final List<View> views = new ArrayList<>();
        for (ObjectAnimator oa : objectAnimators(set)) {
            final Object target = oa.getTarget();
            if (!(target instanceof View) || !isLauncherContent(target)) continue;
            final View v = (View) target;
            oa.setFloatValues(v.getScaleX(), CONTENT_SCALE);
            oa.setDuration(openSpring.durationMs());
            oa.setInterpolator(openSpring);
            if (!views.contains(v)) views.add(v);
        }
        if (views.isEmpty()) return pair; // all-apps / overview launch: keep Pixel's
        for (View v : views) {
            final ObjectAnimator fade = ObjectAnimator.ofFloat(v, View.ALPHA, v.getAlpha(), 0f);
            fade.setDuration(openSpring.durationMs());
            fade.setInterpolator(openSpring);
            set.play(fade);
        }
        final Object reset = pair.second;
        final Runnable wrapped = () -> {
            if (reset instanceof Runnable) ((Runnable) reset).run();
            for (View v : views) v.setAlpha(1f);
        };
        xp.log(Log.DEBUG, TAG, "content open: " + views.size() + " views -> scale " + CONTENT_SCALE + ", alpha 0, "
                + openSpring.durationMs() + "ms");
        return new Pair<>(set, wrapped);
    }

    /** Close: Workspace/Hotseat scale 0.9 → 1 and alpha 0 → 1 on the ColorOS close spring. */
    private void retargetClose(AnimatorSet set) {
        int n = 0;
        for (ObjectAnimator oa : objectAnimators(set)) {
            final Object target = oa.getTarget();
            if (!isLauncherContent(target)) continue;
            final String prop = String.valueOf(oa.getPropertyName()).toLowerCase();
            if (prop.contains("scale")) {
                oa.setFloatValues(CONTENT_SCALE, 1f);
            } else if (prop.contains("alpha")) {
                oa.setFloatValues(0f, 1f);
            } else {
                continue;
            }
            oa.setDuration(closeSpring.durationMs());
            oa.setInterpolator(closeSpring);
            n++;
        }
        xp.log(Log.DEBUG, TAG, "content close: " + n + " animators -> scale " + CONTENT_SCALE + "→1, alpha 0→1, "
                + closeSpring.durationMs() + "ms");
    }

    private static boolean isLauncherContent(Object target) {
        if (target == null) return false;
        final String n = target.getClass().getName();
        return n.endsWith(".Workspace") || n.endsWith(".Hotseat") || n.contains("Qsb") || n.contains("SearchBar")
                || n.endsWith("Workspace") || n.endsWith("Hotseat");
    }

    private static List<ObjectAnimator> objectAnimators(Animator a) {
        final List<ObjectAnimator> out = new ArrayList<>();
        collect(a, out);
        return out;
    }

    private static void collect(Animator a, List<ObjectAnimator> out) {
        if (a instanceof ObjectAnimator) {
            out.add((ObjectAnimator) a);
        } else if (a instanceof AnimatorSet) {
            for (Animator c : ((AnimatorSet) a).getChildAnimations()) collect(c, out);
        }
    }
}

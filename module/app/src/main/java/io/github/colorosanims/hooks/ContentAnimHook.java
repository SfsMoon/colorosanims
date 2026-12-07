package io.github.colorosanims.hooks;

import android.animation.Animator;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.os.Bundle;
import android.util.Log;
import android.util.Pair;
import android.view.View;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.colorosanims.config.AnimConfig;
import io.github.colorosanims.engine.ContentEngine;
import io.github.libxposed.api.XposedModule;

/**
 * Takes Workspace/Hotseat scale and alpha away from Pixel's open/close content animators so that
 * {@link ContentEngine} (our port of ColorOS {@code LauncherContentAnimManager}) is the only writer.
 *
 * <ul>
 *   <li>{@code QuickstepTransitionManager.getLauncherContentAnimator}: runs as usual (it pauses the page
 *       indicator, sets layers, builds its reset runnable) but its animator set is replaced by an empty one;
 *       Pixel's reset runnable is kept.</li>
 *   <li>{@code ScalingWorkspaceRevealAnim.getAnimators}: its Workspace/Hotseat scale animators are pointed
 *       at a detached dummy view; alpha (which also drives visibility), blur and the rest stay Pixel's.</li>
 *   <li>The launcher instance is captured on {@code Launcher.onCreate} for the engine.</li>
 * </ul>
 */
public final class ContentAnimHook {

    private static final String TAG = "ColorOSAnims";

    private final XposedModule xp;
    private final ClassLoader cl;
    private View dummy;

    public ContentAnimHook(XposedModule xp, ClassLoader cl) {
        this.xp = xp;
        this.cl = cl;
    }

    public void install() throws Exception {
        final ContentEngine engine = ContentEngine.init(xp);

        final Class<?> launcher = cl.loadClass("com.android.launcher3.Launcher");
        xp.hook(Reflect.method(launcher, "onCreate", Bundle.class)).intercept(chain -> {
            final Object r = chain.proceed();
            engine.setLauncher(chain.getThisObject());
            dummy = new View((android.content.Context) chain.getThisObject());
            // Logged here too: the onPackageReady line is often only in the LSPosed journal, not in logcat.
            xp.log(Log.INFO, TAG, "ColorOSAnims " + io.github.colorosanims.BuildConfig.VERSION_NAME + " ("
                    + io.github.colorosanims.BuildConfig.VERSION_CODE + "): launcher attached, CONFIG "
                    + io.github.colorosanims.ConfigStore.status());
            return r;
        });

        final Class<?> qtm = cl.loadClass("com.android.launcher3.QuickstepTransitionManager");
        xp.hook(Reflect.methodByArity(qtm, "getLauncherContentAnimator", 3)).intercept(chain -> {
            final Object r = chain.proceed();
            if (!(r instanceof Pair) || !touchesWorkspace(((Pair<?, ?>) r).first)) return r; // all-apps / overview: Pixel's
            if (!AnimConfig.get().behavior.contentAnim) return r; // content engine off: Pixel animates the icons
            xp.log(Log.DEBUG, TAG, "CONTENT Pixel content animator (opening=" + chain.getArg(1) + ") replaced by engine");
            return new Pair<>(new AnimatorSet(), ((Pair<?, ?>) r).second);
        });

        final Class<?> reveal = cl.loadClass("com.android.quickstep.util.ScalingWorkspaceRevealAnim");
        xp.hook(Reflect.method(reveal, "getAnimators")).intercept(chain -> {
            final Object r = chain.proceed();
            if (r instanceof AnimatorSet && dummy != null && AnimConfig.get().behavior.contentAnim) {
                int n = 0;
                for (ObjectAnimator oa : objectAnimators((AnimatorSet) r)) {
                    if (!isLauncherContent(oa.getTarget())) continue;
                    // Only scale is ours. Pixel's alpha animators also drive view VISIBILITY (setViewAlpha:
                    // alpha 0 → INVISIBLE, back to VISIBLE as it rises); muting them left the hotseat hidden.
                    // Our alpha lives in View.transitionAlpha, which multiplies with theirs, so no conflict.
                    final String p = String.valueOf(oa.getPropertyName()).toLowerCase();
                    if (p.contains("scale")) {
                        oa.setTarget(dummy);
                        n++;
                    }
                }
                xp.log(Log.DEBUG, TAG, "CONTENT Pixel reveal: " + n + " workspace animators muted");
            }
            return r;
        });
        for (Method m : reveal.getDeclaredMethods()) {
            if (m.getName().equals("start")) xp.deoptimize(m);
        }
        // Wallpaper zoom: while the engine owns it (ColorOS app_launch / app_exit wallpaper spring) Pixel's depth
        // controller writes are replaced by the engine's value.
        try {
            final Method setZoom = android.app.WallpaperManager.class.getMethod("setWallpaperZoomOut", android.os.IBinder.class, float.class);
            xp.hook(setZoom).intercept(chain -> {
                if (engine.ownsWallpaperZoom() && !Boolean.TRUE.equals(ContentEngine.ZOOM_SELF.get())) {
                    return chain.proceed(new Object[]{chain.getArg(0), engine.wallpaperZoom()});
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "CONTENT wallpaper zoom hook unavailable", t);
        }
        // Pixel moving the launcher to all apps / overview owns the content from then on.
        try {
            final Class<?> sm = cl.loadClass("com.android.launcher3.statemanager.StateManager");
            for (Method m : sm.getDeclaredMethods()) {
                if (!m.getName().equals("onStateTransitionStart") || m.getParameterCount() != 1) continue;
                xp.hook(m).intercept(chain -> {
                    final Object state = chain.getArg(0);
                    final String n = state == null ? "" : state.getClass().getSimpleName();
                    if (n.contains("AllApps") || n.contains("Overview") || n.contains("QuickSwitch")) {
                        engine.yieldToPixel("launcher state " + n);
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "CONTENT state hook unavailable", t);
        }
        // Workspace RenderEffect: Pixel and the engine both write it; see ContentEngine.onPixelBlurTargets.
        try {
            final Class<?> depth = cl.loadClass("com.android.launcher3.statehandlers.LauncherDepthController");
            xp.hook(Reflect.method(depth, "blurWorkspaceDepthTargets")).intercept(chain -> {
                final Object r = chain.proceed();
                engine.onPixelBlurTargets(chain.getThisObject());
                return r;
            });
            for (Method m : depth.getDeclaredMethods()) {
                if (m.getName().equals("onDepthAndBlurApplied")) xp.deoptimize(m);
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "CONTENT workspace blur hook unavailable", t);
        }
        // Not suppressed: Pixel's depth blur behind the launcher (the wallpaper blur Pixel Launcher Evolved users rely
        // on). ColorOS has none in app transitions, but the user keeps it.
        xp.log(Log.INFO, TAG, "Launcher content engine hooked");
    }

    private static boolean touchesWorkspace(Object anim) {
        if (!(anim instanceof Animator)) return false;
        for (ObjectAnimator oa : objectAnimators((Animator) anim)) {
            if (isLauncherContent(oa.getTarget())) return true;
        }
        return false;
    }

    static boolean isLauncherContent(Object target) {
        if (target == null) return false;
        final String n = target.getClass().getName();
        return n.endsWith("Workspace") || n.endsWith("Hotseat") || n.contains("Qsb") || n.contains("SearchBar");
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

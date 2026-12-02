package io.github.colorosanims.hooks;

import android.graphics.RectF;
import android.util.Log;
import android.view.SurfaceControl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;

import io.github.colorosanims.physics.WindowAlpha;
import io.github.libxposed.api.XposedModule;

/**
 * Window and icon alpha of app transitions, ColorOS style ({@link WindowAlpha}). Pixel computes them inside its own
 * per-frame listeners from interpolators ({@code HomeAnimationFactory.getWindowAlpha}: ACCELERATE_1_5;
 * {@code SpringAnimRunner}: the same inline; floating icon: {@code clampToProgress(LINEAR, …)}); while one of our springs
 * dispatches a frame to such a listener, the values are replaced by ColorOS {@code nf8.a} / {@code ko4.f}.
 *
 * <p>The listeners keep drawing (matrix, crop, corner radius, floating icon clip); only the alpha numbers change. All
 * overrides are thread-local and set only around our own dispatch, so any other Pixel animation is untouched.</p>
 */
public final class AlphaHook {

    private static final String TAG = "ColorOSAnims";

    /** Floating icon alpha for the frame being dispatched (ColorOS ko4.f), or null. */
    static final ThreadLocal<Float> ICON = new ThreadLocal<>();
    /** Window alpha of the swipe-home frame being dispatched (ColorOS nf8.a), or null. */
    static final ThreadLocal<Float> HOME_ALPHA = new ThreadLocal<>();
    /** Remote close frame being dispatched: closing leashes and their alpha, or null. */
    static final ThreadLocal<Remote> REMOTE = new ThreadLocal<>();

    static final class Remote {
        final Set<SurfaceControl> leashes;
        final float alpha;

        Remote(Set<SurfaceControl> leashes, float alpha) {
            this.leashes = leashes;
            this.alpha = alpha;
        }
    }

    private final XposedModule xp;
    private final ClassLoader cl;
    private Field fFloatingView;
    private Class<?> floatingIconCls;
    private Field fPropsSurface;

    public AlphaHook(XposedModule xp, ClassLoader cl) {
        this.xp = xp;
        this.cl = cl;
    }

    public void install() throws Exception {
        floatingIconCls = cl.loadClass("com.android.launcher3.views.FloatingIconView");
        final Method update = Reflect.method(floatingIconCls, "update", float.class, RectF.class, float.class,
                float.class, float.class, boolean.class, int.class);
        xp.hook(update).intercept(chain -> {
            final Float a = ICON.get();
            if (a == null) return chain.proceed();
            final Object[] args = chain.getArgs().toArray();
            args[0] = a;
            return chain.proceed(args);
        });

        // Swipe home: the window alpha of SwipeUpAnimationLogic.SpringAnimationRunner.
        final Class<?> factory = cl.loadClass("com.android.quickstep.SwipeUpAnimationLogic$HomeAnimationFactory");
        xp.hook(Reflect.method(factory, "getWindowAlpha", float.class)).intercept(chain -> {
            final Float alpha = HOME_ALPHA.get();
            if (alpha == null) return chain.proceed();
            final float p = (Float) chain.getArg(0);
            // ColorOS SwipeToHomeAnimCreator: an icon target fades by nf8.a; no target (e() false) by 1 − progress.
            return intoIcon(chain.getThisObject()) ? alpha : 1f - Math.max(0f, Math.min(1f, p));
        });

        // Remote close (back): SpringAnimRunner computes the closing window alpha inline and sets it on its leash.
        final Class<?> props = cl.loadClass("com.android.quickstep.util.SurfaceTransaction$SurfaceProperties");
        fPropsSurface = Reflect.field(props, "mSurface");
        xp.hook(Reflect.method(props, "setAlpha", float.class)).intercept(chain -> {
            final Remote r = REMOTE.get();
            if (r == null) return chain.proceed();
            final Object sc = fPropsSurface.get(chain.getThisObject());
            if (!r.leashes.contains(sc)) return chain.proceed();
            return chain.proceed(new Object[]{r.alpha});
        });

        // The overridden calls are small; make sure their callers do not run an inlined copy.
        deoptimize("com.android.quickstep.SwipeUpAnimationLogic$SpringAnimationRunner", "onUpdate");
        deoptimize("com.android.launcher3.remoteanimations.SpringAnimRunner", "onUpdate");
        for (int i = 1; i <= 24; i++) {
            deoptimize("com.android.launcher3.QuickstepTransitionManager$" + i, "onUpdate");
            deoptimize("com.android.quickstep.LauncherSwipeHandlerV2$" + i, "update");
        }
        xp.log(Log.INFO, TAG, "Transition alpha (ColorOS nf8.a / ko4.f) hooked");
    }

    /** The home animation flies into a FloatingIconView (ColorOS homeAnimationFactory.e()). */
    private boolean intoIcon(Object factory) {
        try {
            if (fFloatingView == null) fFloatingView = Reflect.field(factory.getClass(), "mFloatingView");
            return floatingIconCls.isInstance(fFloatingView.get(factory));
        } catch (Throwable t) {
            return false;
        }
    }

    private void deoptimize(String cls, String method) {
        try {
            for (Method m : cl.loadClass(cls).getDeclaredMethods()) {
                if (m.getName().equals(method)) xp.deoptimize(m);
            }
        } catch (ClassNotFoundException ignored) {
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "deoptimize " + cls + "." + method + " failed", t);
        }
    }
}

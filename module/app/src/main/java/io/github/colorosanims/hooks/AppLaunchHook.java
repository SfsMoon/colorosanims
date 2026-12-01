package io.github.colorosanims.hooks;

import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.colorosanims.physics.RectSpringModel;
import io.github.colorosanims.physics.SpringPreset;
import io.github.libxposed.api.XposedModule;

/**
 * App launch from a home-screen / hotseat / all-apps icon, ColorOS style.
 *
 * <p>Pixel builds the launch in {@code QuickstepTransitionManager$AppLaunchAnimationRunner} as one
 * 500 ms LINEAR {@code ValueAnimator} feeding {@code QuickstepTransitionManager$7}
 * (a {@code MultiValueUpdateListener}) whose {@code FloatProp}s each map that progress through
 * their own interpolator. We keep the surrounding plumbing (floating icon, splash, taskbar, scrim,
 * launcher content animation, finish callbacks) but replace the motion itself:</p>
 *
 * <ol>
 *   <li>When the listener is attached to its animator we build the ColorOS open spring
 *       ({@code o7a}) from the icon rect to the window bounds and set the animator duration to the
 *       springs' settle time.</li>
 *   <li>Before every {@code onUpdate} we evaluate the springs at the elapsed time and overwrite the
 *       geometry {@code FloatProp}s (offset, icon scale, window crop, corner radius, icon/window
 *       crossfade), so Google's interpolators never touch the geometry.</li>
 * </ol>
 */
public final class AppLaunchHook {

    private static final String TAG = "ColorOSAnims";
    private static final String QTM = "com.android.launcher3.QuickstepTransitionManager";
    private static final String LISTENER = QTM + "$7";
    private static final String RUNNER = QTM + "$AppLaunchAnimationRunner";

    private final XposedModule xp;
    private final ClassLoader cl;
    private final Map<Object, State> states = Collections.synchronizedMap(new WeakHashMap<>());

    private Class<?> listenerCls;
    private Field fDx, fDy, fIconScale, fCropCx, fCropCy, fCropW, fCropH, fWindowRadius, fIconAlpha;
    private Field fLauncherIconBounds, fDragLayerBounds, fWindowTargetBounds, fRotationChange;
    private Field fPropValue, fPropStart, fPropEnd;

    public AppLaunchHook(XposedModule xp, ClassLoader cl) {
        this.xp = xp;
        this.cl = cl;
    }

    public void install() throws Exception {
        listenerCls = cl.loadClass(LISTENER);
        if (!listenerCls.getSuperclass().getName().endsWith("MultiValueUpdateListener")) {
            throw new IllegalStateException(LISTENER + " is not the launch MultiValueUpdateListener");
        }
        fDx = Reflect.field(listenerCls, "mDx");
        fDy = Reflect.field(listenerCls, "mDy");
        fIconScale = Reflect.field(listenerCls, "mIconScaleToFitScreen");
        fCropCx = Reflect.field(listenerCls, "mCropRectCenterX");
        fCropCy = Reflect.field(listenerCls, "mCropRectCenterY");
        fCropW = Reflect.field(listenerCls, "mCropRectWidth");
        fCropH = Reflect.field(listenerCls, "mCropRectHeight");
        fWindowRadius = Reflect.field(listenerCls, "mWindowRadius");
        fIconAlpha = Reflect.field(listenerCls, "mIconAlpha");
        fLauncherIconBounds = Reflect.field(listenerCls, "val$launcherIconBounds");
        fDragLayerBounds = Reflect.field(listenerCls, "val$dragLayerBounds");
        fWindowTargetBounds = Reflect.field(listenerCls, "val$windowTargetBounds");
        fRotationChange = Reflect.field(listenerCls, "val$rotationChange");

        final Class<?> prop = fDx.getType();
        fPropValue = Reflect.field(prop, "value");
        fPropStart = Reflect.field(prop, "startValue");
        fPropEnd = Reflect.field(prop, "endValue");

        // 1) attach: build the spring model and stretch the animator to its settle time
        final Method addUpdateListener = ValueAnimator.class.getDeclaredMethod(
                "addUpdateListener", ValueAnimator.AnimatorUpdateListener.class);
        xp.hook(addUpdateListener).intercept(chain -> {
            final Object l = chain.getArg(0);
            if (listenerCls.isInstance(l)) {
                try {
                    final State s = createState(l);
                    if (s != null) {
                        states.put(l, s);
                        ((ValueAnimator) chain.getThisObject()).setDuration(s.model.settleTimeMs());
                        xp.log(Log.DEBUG, TAG, "launch " + s.model.preset() + " icon=" + s.iconScreen.toShortString()
                                + " window=" + s.window.toShortString() + " T=" + s.model.settleTimeMs() + "ms");
                    }
                } catch (Throwable t) {
                    xp.log(Log.ERROR, TAG, "launch setup failed, Pixel motion kept", t);
                }
            }
            return chain.proceed();
        });

        // 2) every frame: overwrite geometry props, then let Pixel render them
        final Method onUpdate = Reflect.method(listenerCls, "onUpdate", float.class, boolean.class);
        xp.hook(onUpdate).intercept(chain -> {
            final State s = states.get(chain.getThisObject());
            if (s != null) {
                try {
                    final float percent = (Float) chain.getArg(0);
                    final boolean initial = (Boolean) chain.getArg(1);
                    final long t = initial ? 0 : (long) (percent * s.model.settleTimeMs());
                    applyFrame(chain.getThisObject(), s, t);
                } catch (Throwable t) {
                    xp.log(Log.ERROR, TAG, "launch frame failed", t);
                    states.remove(chain.getThisObject());
                }
            }
            return chain.proceed();
        });

        // Make sure the direct calls inside the runner go through our hooks.
        try {
            final Class<?> runner = cl.loadClass(RUNNER);
            for (Method m : runner.getDeclaredMethods()) {
                if (m.getName().equals("onAnimationStart")) xp.deoptimize(m);
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "deoptimize launch runner failed", t);
        }

        xp.log(Log.INFO, TAG, "App launch hooked");
    }

    private State createState(Object l) throws Exception {
        if (fRotationChange.getInt(l) != 0) return null; // let Pixel handle rotation launches

        final RectF icon = (RectF) fLauncherIconBounds.get(l);
        final int[] dl = (int[]) fDragLayerBounds.get(l);
        final Rect window = (Rect) fWindowTargetBounds.get(l);
        if (icon == null || window == null || icon.isEmpty() || window.isEmpty()) return null;

        final State s = new State();
        s.iconSide = Math.max(1f, Math.min(icon.width(), icon.height()));
        s.dragLayerX = dl != null ? dl[0] : 0;
        s.dragLayerY = dl != null ? dl[1] : 0;
        s.iconScreen.set(icon);
        s.iconScreen.offset(s.dragLayerX, s.dragLayerY);
        s.window.set(window);

        // Start radius in screen px as Pixel would draw it at t=0 (prop value * window scale).
        final float startIconScale = fPropStart.getFloat(fIconScale.get(l));
        final float startCropW = fPropStart.getFloat(fCropW.get(l));
        final float startCropH = fPropStart.getFloat(fCropH.get(l));
        final float startScale = Math.min(1f, Math.max(
                icon.width() * startIconScale / Math.max(1f, startCropW),
                icon.height() * startIconScale / Math.max(1f, startCropH)));
        s.radiusStartScreen = fPropStart.getFloat(fWindowRadius.get(l)) * startScale;
        s.radiusEndScreen = fPropEnd.getFloat(fWindowRadius.get(l));
        s.iconAlphaStart = fPropStart.getFloat(fIconAlpha.get(l));

        s.model = new RectSpringModel(s.iconScreen, new RectF(window), 0f, 0f, SpringPreset.OPEN,
                Tracking.ratioFor(s.iconScreen), 0f, 1f);
        return s;
    }

    private void applyFrame(Object l, State s, long tMs) throws IllegalAccessException {
        s.model.evaluate(tMs, s.frame);
        final RectF r = s.frame.rect;
        final float winW = s.window.width();
        final float winH = s.window.height();

        // Window crop with the aspect of the current rect, centered in the window (like Pixel's start crop).
        final float ratio = r.height() / Math.max(1f, r.width());
        float cropW, cropH;
        if (ratio >= winH / winW) {
            cropH = winH;
            cropW = winH / ratio;
        } else {
            cropW = winW;
            cropH = winW * ratio;
        }

        // Pixel draws the window so that the crop fills the (scaled) icon rect; pick the icon scale
        // that makes that rect exactly r.
        final float iconScale = Math.min(r.width(), r.height()) / s.iconSide;
        final float windowScale = Math.min(1f, s.iconSide * iconScale / Math.min(cropW, cropH));

        final float radiusScreen = s.radiusStartScreen
                + (s.radiusEndScreen - s.radiusStartScreen) * s.frame.radiusProgress;

        set(l, fDx, r.centerX() - s.iconScreen.centerX());
        set(l, fDy, r.centerY() - s.iconScreen.centerY());
        set(l, fIconScale, iconScale);
        set(l, fCropCx, s.window.centerX());
        set(l, fCropCy, s.window.centerY());
        set(l, fCropW, cropW);
        set(l, fCropH, cropH);
        set(l, fWindowRadius, radiusScreen / Math.max(0.001f, windowScale));
        set(l, fIconAlpha, s.iconAlphaStart * (1f - s.frame.alpha));
    }

    private void set(Object listener, Field propField, float v) throws IllegalAccessException {
        fPropValue.setFloat(propField.get(listener), v);
    }

    private static final class State {
        RectSpringModel model;
        final RectSpringModel.Frame frame = new RectSpringModel.Frame();
        final RectF iconScreen = new RectF();
        final Rect window = new Rect();
        float iconSide;
        int dragLayerX, dragLayerY;
        float radiusStartScreen, radiusEndScreen;
        float iconAlphaStart;
    }
}

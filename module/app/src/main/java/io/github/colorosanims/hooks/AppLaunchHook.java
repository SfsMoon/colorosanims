package io.github.colorosanims.hooks;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.colorosanims.config.AnimConfig;
import io.github.colorosanims.engine.AnimEngine;
import io.github.colorosanims.engine.MotionState;
import io.github.colorosanims.physics.RectSpringModel;
import io.github.colorosanims.physics.SpringPreset;
import io.github.colorosanims.physics.WindowAlpha;
import io.github.libxposed.api.XposedModule;

/**
 * App launch from an icon, ColorOS engine style.
 *
 * <p>Pixel builds the launch in {@code QuickstepTransitionManager$AppLaunchAnimationRunner} as one
 * 500 ms LINEAR {@code ValueAnimator} feeding {@code QuickstepTransitionManager$7}
 * (a {@code MultiValueUpdateListener}). We keep that plumbing (floating icon, splash, taskbar, scrim,
 * workspace animation, finish callbacks) but own the motion: the animator's duration becomes the
 * ColorOS spring's settle time and, before every frame, the geometry {@code FloatProp}s are overwritten
 * with the spring state.</p>
 *
 * <p>Interruption ({@link AnimEngine}): if a close of the same app is still on screen, the launch
 * starts from that close's current rect and velocities instead of from the icon (ColorOS reverse /
 * merge). The launch itself registers so a back-press can inherit it.</p>
 */
public final class AppLaunchHook {

    private static final String TAG = "ColorOSAnims";
    private static final String QTM = "com.android.launcher3.QuickstepTransitionManager";
    private static final String LISTENER = QTM + "$7";
    private static final String RUNNER = QTM + "$AppLaunchAnimationRunner";
    private static final long STALE_FRAME_MS = 100;

    private final XposedModule xp;
    private final ClassLoader cl;
    private final Map<Object, Launch> launches = Collections.synchronizedMap(new WeakHashMap<>());

    private Class<?> listenerCls;
    private Field fDx, fDy, fIconScale, fCropCx, fCropCy, fCropW, fCropH, fWindowRadius, fIconAlpha;
    private Field fLauncherIconBounds, fDragLayerBounds, fWindowTargetBounds, fRotationChange, fView;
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
        fView = Reflect.field(listenerCls, "val$v");

        final Class<?> prop = fDx.getType();
        fPropValue = Reflect.field(prop, "value");
        fPropStart = Reflect.field(prop, "startValue");
        fPropEnd = Reflect.field(prop, "endValue");

        // 1) attach: build the spring (possibly inheriting a running close) and stretch the animator
        final Method addUpdateListener = ValueAnimator.class.getDeclaredMethod(
                "addUpdateListener", ValueAnimator.AnimatorUpdateListener.class);
        xp.hook(addUpdateListener).intercept(chain -> {
            final Object l = chain.getArg(0);
            if (listenerCls.isInstance(l)) {
                try {
                    final ValueAnimator va = (ValueAnimator) chain.getThisObject();
                    final Launch launch = createLaunch(l, va);
                    if (launch != null) {
                        launches.put(l, launch);
                        va.setDuration(launch.model.settleTimeMs());
                        va.addListener(launch);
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
            final Launch launch = launches.get(chain.getThisObject());
            if (launch != null && !launch.detached) {
                try {
                    final float percent = (Float) chain.getArg(0);
                    final boolean initial = (Boolean) chain.getArg(1);
                    final long t = initial ? 0 : (long) (percent * launch.model.settleTimeMs());
                    final float icon = launch.apply(chain.getThisObject(), t);
                    // Pixel couples the floating icon to the window (icon = 1 − window); ColorOS does not (ko4.f).
                    AlphaHook.ICON.set(icon);
                    try {
                        return chain.proceed();
                    } finally {
                        AlphaHook.ICON.remove();
                    }
                } catch (Throwable t) {
                    xp.log(Log.ERROR, TAG, "launch frame failed", t);
                    launches.remove(chain.getThisObject());
                }
            }
            return chain.proceed();
        });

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

    private Launch createLaunch(Object l, ValueAnimator va) throws Exception {
        if (fRotationChange.getInt(l) != 0) return null; // rotation launches keep Pixel motion

        final RectF icon = (RectF) fLauncherIconBounds.get(l);
        final int[] dl = (int[]) fDragLayerBounds.get(l);
        final Rect window = (Rect) fWindowTargetBounds.get(l);
        if (icon == null || window == null || icon.isEmpty() || window.isEmpty()) return null;

        final Launch s = new Launch(va, packageOf((View) fView.get(l)));
        s.iconSide = Math.max(1f, Math.min(icon.width(), icon.height()));
        s.iconScreen.set(icon);
        s.iconScreen.offset(dl != null ? dl[0] : 0, dl != null ? dl[1] : 0);
        s.window.set(window);

        // Corner radius in screen px as Pixel draws it at t=0 (prop value × window scale) and at the end.
        final float startIconScale = fPropStart.getFloat(fIconScale.get(l));
        final float startCropW = fPropStart.getFloat(fCropW.get(l));
        final float startCropH = fPropStart.getFloat(fCropH.get(l));
        final float startScale = Math.min(1f, Math.max(
                icon.width() * startIconScale / Math.max(1f, startCropW),
                icon.height() * startIconScale / Math.max(1f, startCropH)));
        final float iconRadius = fPropStart.getFloat(fWindowRadius.get(l)) * startScale;
        s.radiusEndScreen = fPropEnd.getFloat(fWindowRadius.get(l));
        s.iconAlphaStart = fPropStart.getFloat(fIconAlpha.get(l));

        final AnimEngine engine = AnimEngine.get();
        final MotionState inherited = engine != null ? engine.takeOver(s.pkg, AnimEngine.Kind.OPEN) : null;
        final AnimConfig cfg = AnimConfig.get();
        // An open taking over a close is a ColorOS reverse-to-open; a fresh one is LAUNCH_FROM_HOME (o7a).
        s.scene = cfg.scene(inherited != null ? AnimConfig.Scene.REVERSE : AnimConfig.Scene.OPEN);
        final RectF windowF = new RectF(window);
        if (inherited != null) {
            // The closing window is fully visible on screen (Pixel fades it by its own progress curve,
            // not by our alpha channel), so the open starts opaque: no icon flash at the handoff.
            inherited.alpha = 1f;
            s.model = new RectSpringModel(inherited, windowF, s.scene, 1f);
            s.startIconness = inherited.iconness;
            // ColorOS reverses the interrupted close (ReverseToOpenRequest → ej2): the window keeps the close's nf8.a
            // window on the remapped progress, the icon stays under it.
            if (inherited.preset != null && !inherited.preset.opening) {
                s.reversedPreset = inherited.preset;
                s.reversedA0 = inherited.progress;
                s.reversedFromWidth = inherited.rect.width();
            }
            s.radiusStartScreen = s.radiusEndScreen + (iconRadius - s.radiusEndScreen) * inherited.iconness;
        } else {
            s.model = new RectSpringModel(s.iconScreen, windowF, s.scene,
                    Tracking.ratioFor(s.iconScreen), 0f, 1f);
            s.startIconness = 1f;
            s.radiusStartScreen = iconRadius;
        }
        if (engine != null) engine.register(s);
        final io.github.colorosanims.engine.ContentEngine content = io.github.colorosanims.engine.ContentEngine.get();
        if (content != null) content.open("launch " + s.pkg, s.scene);
        xp.log(Log.DEBUG, TAG, "open " + s.pkg + " T=" + s.model.settleTimeMs() + "ms"
                + (inherited != null ? " (inherited)" : " from icon " + s.iconScreen.toShortString()));
        return s;
    }

    private static String packageOf(View v) {
        if (v == null) return null;
        final Object tag = v.getTag();
        if (tag == null) return null;
        try {
            final Object pkg = Reflect.method(tag.getClass(), "getTargetPackage").invoke(tag);
            return pkg instanceof String ? (String) pkg : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private void set(Object listener, Field propField, float v) throws IllegalAccessException {
        fPropValue.setFloat(propField.get(listener), v);
    }

    /** One launch: spring model + engine handle + animator lifecycle listener. */
    private final class Launch extends AnimatorListenerAdapter implements AnimEngine.Handle {
        final ValueAnimator va;
        final String pkg;
        RectSpringModel model;
        /** Springs this launch runs with (config snapshot at start). */
        SpringPreset scene;
        final RectSpringModel.Frame frame = new RectSpringModel.Frame();
        final RectF iconScreen = new RectF();
        final Rect window = new Rect();
        float iconSide;
        float radiusStartScreen, radiusEndScreen, startIconness;
        float iconAlphaStart;
        /** Close this launch reverses (window alpha continues on its scene), else null. */
        SpringPreset reversedPreset;
        float reversedA0, reversedFromWidth;

        long lastT;
        long lastFrameUptime;
        /** Measured frame interval, ms (ColorOS RefreshRateTracker.getSingleFrameMs). */
        long frameMs = 8;
        /** Taken over by another animation: stop writing geometry. */
        boolean detached;
        private boolean unregistered;
        private boolean cancelled;

        Launch(ValueAnimator va, String pkg) {
            this.va = va;
            this.pkg = pkg;
        }

        /** Writes the frame's geometry into Pixel's props; returns the floating icon alpha (ColorOS ko4.f). */
        float apply(Object l, long tMs) throws IllegalAccessException {
            final long now = SystemClock.uptimeMillis();
            if (lastFrameUptime > 0 && now > lastFrameUptime && now - lastFrameUptime < STALE_FRAME_MS) {
                frameMs = now - lastFrameUptime;
            }
            lastT = tMs;
            lastFrameUptime = now;
            model.evaluate(tMs, frame);
            final RectF r = frame.rect;
            final float winW = window.width();
            final float winH = window.height();

            // Window crop with the aspect of the current rect, centered in the window.
            final float ratio = r.height() / Math.max(1f, r.width());
            final float cropW, cropH;
            if (ratio >= winH / winW) {
                cropH = winH;
                cropW = winH / ratio;
            } else {
                cropW = winW;
                cropH = winW * ratio;
            }
            // Pixel draws the window so that the crop fills the scaled icon rect: pick the icon scale
            // that makes that rect exactly r.
            final float iconScale = Math.min(r.width(), r.height()) / iconSide;
            final float windowScale = Math.min(1f, iconSide * iconScale / Math.min(cropW, cropH));
            final float radiusScreen = radiusStartScreen + (radiusEndScreen - radiusStartScreen) * frame.radiusProgress;

            set(l, fDx, r.centerX() - iconScreen.centerX());
            set(l, fDy, r.centerY() - iconScreen.centerY());
            set(l, fIconScale, iconScale);
            set(l, fCropCx, window.centerX());
            set(l, fCropCy, window.centerY());
            set(l, fCropW, cropW);
            set(l, fCropH, cropH);
            set(l, fWindowRadius, radiusScreen / Math.max(0.001f, windowScale));
            // ColorOS open listener: window alpha by nf8.a over the progress (o7a.x), not the spring's alpha channel.
            // Pixel draws the window with 1 − mIconAlpha.
            final float windowAlpha = windowAlpha(r.width(), frame.alpha);
            set(l, fIconAlpha, 1f - windowAlpha);
            return iconAlphaStart * (reversedPreset != null
                    ? WindowAlpha.icon(reversedPreset, false, false, windowAlpha)
                    : WindowAlpha.icon(scene, true, false, windowAlpha));
        }

        float windowAlpha(float width, float channelAlpha) {
            if (reversedPreset != null) {
                return WindowAlpha.window(reversedPreset,
                        WindowAlpha.reversedProgress(reversedA0, width, reversedFromWidth, window.width()), channelAlpha);
            }
            return WindowAlpha.window(scene, openProgress(width), channelAlpha);
        }

        float openProgress(float width) {
            return WindowAlpha.progress(width, model.startWidth(), model.targetWidth());
        }

        // ---- AnimEngine.Handle

        @Override public String pkg() { return pkg; }

        @Override public AnimEngine.Kind kind() { return AnimEngine.Kind.OPEN; }

        @Override
        public boolean isActive() {
            return !detached && !unregistered && lastT < model.settleTimeMs()
                    && SystemClock.uptimeMillis() - lastFrameUptime < STALE_FRAME_MS;
        }

        /** ColorOS copyNextAnimState: every channel one frame ahead. */
        @Override
        public void snapshot(MotionState out) {
            model.evaluate(Math.min(model.settleTimeMs(), lastT + frameMs), frame);
            out.rect.set(frame.rect);
            out.vCenterX = frame.vCenterX;
            out.vY = frame.vY;
            out.vWidth = frame.vWidth;
            out.vRatio = frame.vRatio;
            out.vRadius = -startIconness * frame.vRadiusProgress;
            out.vAlpha = frame.vAlpha;
            out.trackRatio = model.trackRatio();
            out.alpha = frame.alpha;
            out.iconness = startIconness * (1f - Math.max(0f, Math.min(1f, frame.radiusProgress)));
            out.preset = scene;
            out.progress = openProgress(frame.rect.width());
        }

        @Override
        public void interrupt() {
            detached = true;
            unregistered = true;
            va.cancel();
        }

        @Override
        public String describe() {
            return model.preset() + " T=" + model.settleTimeMs() + "ms";
        }

        // ---- animator lifecycle

        @Override
        public void onAnimationCancel(Animator animation) {
            cancelled = true;
        }

        @Override
        public void onAnimationEnd(Animator animation) {
            if (unregistered) return;
            unregistered = true;
            final AnimEngine engine = AnimEngine.get();
            if (engine == null) return;
            final boolean interrupted = cancelled || lastT < model.settleTimeMs();
            MotionState last = null;
            if (interrupted) {
                last = new MotionState();
                snapshot(last);
            }
            engine.unregister(this, last, interrupted);
            final io.github.colorosanims.engine.ContentEngine content = io.github.colorosanims.engine.ContentEngine.get();
            if (content != null && !interrupted) content.settleBehindApp("launch done " + pkg);
        }
    }
}

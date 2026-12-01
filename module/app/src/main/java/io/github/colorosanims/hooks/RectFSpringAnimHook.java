package io.github.colorosanims.hooks;

import android.animation.Animator;
import android.content.res.Resources;
import android.graphics.PointF;
import android.graphics.RectF;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.colorosanims.physics.RectSpringAnimator;
import io.github.colorosanims.physics.SpringPreset;
import io.github.libxposed.api.XposedModule;

/**
 * Replaces the physics of Pixel Launcher's {@code com.android.quickstep.util.RectFSpringAnim}
 * (window → icon on swipe-home and on remote close) with the ColorOS seven-channel spring.
 *
 * <p>Google's three springs are never created: {@code start/end/cancel/onTargetPositionChanged}
 * are fully intercepted while an animation is driven by us. The public contract stays the same
 * ({@code OnUpdateListener.onUpdate(RectF, progress)}, {@code AnimatorListener} start/end,
 * {@code SurfaceReleaseCheck.setCanRelease}) so the rest of the launcher keeps rendering.</p>
 */
public final class RectFSpringAnimHook {

    private static final String TAG = "ColorOSAnims";
    private static final String CLS = "com.android.quickstep.util.RectFSpringAnim";

    private final XposedModule xp;
    private final ClassLoader cl;
    private final Map<Object, Driver> drivers = Collections.synchronizedMap(new WeakHashMap<>());

    private Field fStartRect, fTargetRect, fCurrentRect, fOnUpdateListeners, fAnimatorListeners, fAnimsStarted;
    private Method mSetCanRelease, mListenerOnUpdate, mListenerOnCancel;

    public RectFSpringAnimHook(XposedModule xp, ClassLoader cl) {
        this.xp = xp;
        this.cl = cl;
    }

    public void install() throws Exception {
        final Class<?> anim = cl.loadClass(CLS);
        final Class<?> listener = cl.loadClass(CLS + "$OnUpdateListener");

        fStartRect = Reflect.field(anim, "mStartRect");
        fTargetRect = Reflect.field(anim, "mTargetRect");
        fCurrentRect = Reflect.field(anim, "mCurrentRect");
        fOnUpdateListeners = Reflect.field(anim, "mOnUpdateListeners");
        fAnimatorListeners = Reflect.field(anim, "mAnimatorListeners");
        fAnimsStarted = Reflect.field(anim, "mAnimsStarted");
        mSetCanRelease = Reflect.method(anim, "setCanRelease", boolean.class);
        mListenerOnUpdate = Reflect.method(listener, "onUpdate", RectF.class, float.class);
        mListenerOnCancel = Reflect.method(listener, "onCancel");

        final Method start = Reflect.methodByArity(anim, "start", 3);
        final Method end = Reflect.method(anim, "end");
        final Method cancel = Reflect.method(anim, "cancel");
        final Method retarget = Reflect.method(anim, "onTargetPositionChanged");

        xp.hook(start).intercept(chain -> {
            final Object self = chain.getThisObject();
            try {
                startDriver(self, (PointF) chain.getArg(2));
                return null;
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "start() takeover failed, falling back to Pixel physics", t);
                drivers.remove(self);
                return chain.proceed();
            }
        });

        xp.hook(end).intercept(chain -> {
            final Driver d = drivers.get(chain.getThisObject());
            if (d == null) return chain.proceed();
            d.animator.end();
            return null;
        });

        xp.hook(cancel).intercept(chain -> {
            final Driver d = drivers.get(chain.getThisObject());
            if (d == null) return chain.proceed();
            if (d.animator.isRunning()) {
                for (Object l : snapshot(fOnUpdateListeners, d.anim)) {
                    invokeQuietly(mListenerOnCancel, l);
                }
            }
            d.animator.end();
            return null;
        });

        xp.hook(retarget).intercept(chain -> {
            final Driver d = drivers.get(chain.getThisObject());
            if (d == null) return chain.proceed();
            d.animator.retarget(d.targetRef);
            return null;
        });

        xp.log(Log.INFO, TAG, "RectFSpringAnim hooked");
    }

    private void startDriver(Object anim, PointF velocityPxPerMs) throws Exception {
        final Driver old = drivers.remove(anim);
        if (old != null) old.animator.stop();

        final SpringPreset preset = presetForCaller();
        final RectF start = new RectF((RectF) fStartRect.get(anim));
        final RectF target = (RectF) fTargetRect.get(anim);
        final Driver d = new Driver(anim, target);
        drivers.put(anim, d);

        mSetCanRelease.invoke(anim, false);
        fAnimsStarted.setBoolean(anim, true);
        for (Object l : snapshot(fAnimatorListeners, anim)) {
            ((Animator.AnimatorListener) l).onAnimationStart(null);
        }

        final PointF v = velocityPxPerMs == null ? new PointF()
                : new PointF(velocityPxPerMs.x * 1000f, velocityPxPerMs.y * 1000f);
        d.animator.setTrackRatio(trackRatioFor(target));
        xp.log(Log.DEBUG, TAG, "start " + preset + " " + start.toShortString() + " -> "
                + target.toShortString() + " v=" + v);
        d.animator.start(start, target, v, preset);
    }

    /**
     * ColorOS tracks the window at a point between its top (icon high on the screen) and its center
     * (icon at the hotseat): {@code nf8.getTrackingTopRatio}. Workspace bounds are approximated from
     * the display height.
     */
    private static float trackRatioFor(RectF iconRect) {
        final int h = Resources.getSystem().getDisplayMetrics().heightPixels;
        final float top = h * 0.10f;
        final float bottom = h * 0.92f;
        if (bottom <= top) return 0.5f;
        final float f = (iconRect.top - top) / (bottom - top) * 0.5f;
        return Math.max(0f, Math.min(0.5f, f));
    }

    private static SpringPreset presetForCaller() {
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            final String c = e.getClassName();
            if (c.startsWith("com.android.launcher3.QuickstepTransitionManager")) {
                return SpringPreset.REMOTE_CLOSE;
            }
            if (c.startsWith("com.android.quickstep.AbsSwipeUpHandler")
                    || c.startsWith("com.android.quickstep.LauncherSwipeHandler")
                    || c.startsWith("com.android.quickstep.SwipeUpAnimationLogic")) {
                return SpringPreset.SWIPE_TO_HOME;
            }
        }
        return SpringPreset.SWIPE_TO_HOME;
    }

    private static List<Object> snapshot(Field listField, Object owner) {
        try {
            final List<?> src = (List<?>) listField.get(owner);
            return src == null ? Collections.emptyList() : new ArrayList<>(src);
        } catch (IllegalAccessException e) {
            return Collections.emptyList();
        }
    }

    private void invokeQuietly(Method m, Object target, Object... args) {
        try {
            m.invoke(target, args);
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "listener " + m.getName() + " threw", t);
        }
    }

    /** Binds one Pixel {@code RectFSpringAnim} instance to one ColorOS spring animator. */
    private final class Driver implements RectSpringAnimator.Listener {
        final Object anim;
        /** Pixel mutates its target rect in place before calling onTargetPositionChanged(). */
        final RectF targetRef;
        final RectSpringAnimator animator = new RectSpringAnimator(this);
        final RectF pixelCurrentRect;

        Driver(Object anim, RectF targetRef) throws IllegalAccessException {
            this.anim = anim;
            this.targetRef = targetRef;
            this.pixelCurrentRect = (RectF) fCurrentRect.get(anim);
        }

        @Override
        public void onUpdate(RectSpringAnimator a, RectF rect, float progress) {
            pixelCurrentRect.set(rect);
            for (Object l : snapshot(fOnUpdateListeners, anim)) {
                invokeQuietly(mListenerOnUpdate, l, pixelCurrentRect, progress);
            }
        }

        @Override
        public void onEnd(RectSpringAnimator a, boolean finishedNaturally) {
            drivers.remove(anim);
            try {
                fAnimsStarted.setBoolean(anim, false);
                mSetCanRelease.invoke(anim, true);
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "release state update failed", t);
            }
            for (Object l : snapshot(fAnimatorListeners, anim)) {
                try {
                    ((Animator.AnimatorListener) l).onAnimationEnd(null);
                } catch (Throwable t) {
                    xp.log(Log.WARN, TAG, "onAnimationEnd threw", t);
                }
            }
        }
    }
}

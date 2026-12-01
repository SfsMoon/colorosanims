package io.github.colorosanims.hooks;

import android.animation.Animator;
import android.content.Context;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Log;
import android.view.WindowManager;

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
 * (window → icon on swipe-home and on remote close) with the ColorOS seven-channel spring, and
 * implements ColorOS reverse-to-open for the swipe-home case.
 *
 * <p>Google's three springs are never created: {@code start/end/cancel/onTargetPositionChanged}
 * are fully intercepted while an animation is driven by us. The public contract stays the same
 * ({@code OnUpdateListener.onUpdate(RectF, progress)}, {@code AnimatorListener} start/end,
 * {@code SurfaceReleaseCheck.setCanRelease}) so the rest of the launcher keeps rendering.</p>
 *
 * <p><b>Reverse-to-open</b> (ColorOS {@code ReverseSource.ICON_CLICK} → {@code LAST_TASK}): while the
 * window still flies home and the recents transition is alive, a tap on that app's icon re-targets
 * the running spring to the full window with the open preset, keeping its velocity. When it lands
 * we finish the gesture with {@code AbsSwipeUpHandler.resumeLastTask()} (recents finish
 * {@code toHome=false}) instead of letting the home listeners run — no new activity start, no
 * new Shell transition, nothing to tear.</p>
 */
public final class RectFSpringAnimHook {

    private static final String TAG = "ColorOSAnims";
    private static final String CLS = "com.android.quickstep.util.RectFSpringAnim";
    private static final String SWIPE_HANDLER = "com.android.quickstep.AbsSwipeUpHandler";

    private final XposedModule xp;
    private final ClassLoader cl;
    private final Map<Object, Driver> drivers = Collections.synchronizedMap(new WeakHashMap<>());
    /** RectFSpringAnim → the AbsSwipeUpHandler that created it (swipe-home only). */
    private final Map<Object, Object> animHandlers = Collections.synchronizedMap(new WeakHashMap<>());

    private Field fStartRect, fTargetRect, fCurrentRect, fOnUpdateListeners, fAnimatorListeners, fAnimsStarted;
    private Method mSetCanRelease, mListenerOnUpdate, mListenerOnCancel;

    // AbsSwipeUpHandler / GestureState access (reverse-to-open)
    private Field fGestureState, fRecentsController, fAnimationCanceled, fHandlerContext;
    private Method mGetRunningTask, mResumeLastTask;
    private boolean reverseSupported;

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
            if (d.animator.isRunning() && !d.reversing) {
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
            if (!d.reversing) d.animator.retarget(d.targetRef);
            return null;
        });

        try {
            installSwipeHandlerTracking();
            reverseSupported = true;
        } catch (Throwable t) {
            xp.log(Log.ERROR, TAG, "swipe handler tracking failed, reverse-to-open disabled", t);
        }

        xp.log(Log.INFO, TAG, "RectFSpringAnim hooked (reverse-to-open " + (reverseSupported ? "on" : "off") + ")");
    }

    private void installSwipeHandlerTracking() throws Exception {
        final Class<?> handler = cl.loadClass(SWIPE_HANDLER);
        fGestureState = Reflect.field(handler, "mGestureState");
        fRecentsController = Reflect.field(handler, "mRecentsAnimationController");
        fAnimationCanceled = Reflect.field(handler, "mAnimationCanceled");
        fHandlerContext = Reflect.field(handler, "mContext");
        mGetRunningTask = Reflect.method(fGestureState.getType(), "getRunningTask");
        mResumeLastTask = Reflect.method(handler, "resumeLastTask");

        final Method create = Reflect.methodByArity(handler, "createWindowAnimationToHome", 2);
        xp.hook(create).intercept(chain -> {
            final Object result = chain.proceed();
            if (result instanceof Object[] && ((Object[]) result).length > 0 && ((Object[]) result)[0] != null) {
                animHandlers.put(((Object[]) result)[0], chain.getThisObject());
            }
            return result;
        });
        // the caller creates and immediately starts the spring; keep it interpreted so both hooks fire
        for (Method m : handler.getDeclaredMethods()) {
            if (m.getName().equals("animateToProgressInternal")) xp.deoptimize(m);
        }
    }

    /**
     * Called on an app icon tap. If that app's window is still flying home after a swipe, turn the
     * animation around and return to the app.
     *
     * @return {@code true} when the tap was consumed (do not start the activity).
     */
    public boolean tryReverseToOpen(String packageName) {
        if (!reverseSupported || packageName == null) return false;
        final List<Driver> candidates;
        synchronized (drivers) {
            candidates = new ArrayList<>(drivers.values());
        }
        for (Driver d : candidates) {
            if (d.handler == null || d.reversing || !d.animator.isRunning()) continue;
            try {
                if (!packageName.equals(runningPackage(d.handler))) continue;
                if (fRecentsController.get(d.handler) == null || fAnimationCanceled.getBoolean(d.handler)) {
                    xp.log(Log.DEBUG, TAG, "reverse skipped: recents transition already finished");
                    return false;
                }
                final RectF full = fullWindowRect((Context) fHandlerContext.get(d.handler));
                d.reversing = true;
                xp.log(Log.DEBUG, TAG, "reverse-to-open " + packageName + " from "
                        + d.animator.getCurrentRect().toShortString() + " to " + full.toShortString());
                d.animator.reverse(full, SpringPreset.OPEN);
                return true;
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "reverse-to-open failed", t);
                return false;
            }
        }
        return false;
    }

    private String runningPackage(Object handler) throws Exception {
        final Object gestureState = fGestureState.get(handler);
        if (gestureState == null) return null;
        final Object task = mGetRunningTask.invoke(gestureState);
        if (task == null) return null;
        return (String) Reflect.method(task.getClass(), "getPackageName").invoke(task);
    }

    private static RectF fullWindowRect(Context context) {
        final Rect b = context.getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        return new RectF(0, 0, b.width(), b.height());
    }

    private void startDriver(Object anim, PointF velocityPxPerMs) throws Exception {
        final Driver old = drivers.remove(anim);
        if (old != null) old.animator.stop();

        final SpringPreset preset = presetForCaller();
        final RectF start = new RectF((RectF) fStartRect.get(anim));
        final RectF target = (RectF) fTargetRect.get(anim);
        final Driver d = new Driver(anim, target, animHandlers.get(anim));
        drivers.put(anim, d);

        mSetCanRelease.invoke(anim, false);
        fAnimsStarted.setBoolean(anim, true);
        for (Object l : snapshot(fAnimatorListeners, anim)) {
            ((Animator.AnimatorListener) l).onAnimationStart(null);
        }

        final PointF v = velocityPxPerMs == null ? new PointF()
                : new PointF(velocityPxPerMs.x * 1000f, velocityPxPerMs.y * 1000f);
        d.animator.setTrackRatio(Tracking.ratioFor(target));
        xp.log(Log.DEBUG, TAG, "start " + preset + " " + start.toShortString() + " -> "
                + target.toShortString() + " v=" + v + (d.handler != null ? " (gesture)" : ""));
        d.animator.start(start, target, v, preset);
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
        /** Owning swipe handler, or null for non-gesture closes. */
        final Object handler;
        final RectSpringAnimator animator = new RectSpringAnimator(this);
        final RectF pixelCurrentRect;
        boolean reversing;
        private boolean ended;

        Driver(Object anim, RectF targetRef, Object handler) throws IllegalAccessException {
            this.anim = anim;
            this.targetRef = targetRef;
            this.handler = handler;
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
            if (ended) return;
            ended = true;
            drivers.remove(anim);
            if (reversing) {
                completeReverse();
            } else {
                completeHome();
            }
        }

        private void completeHome() {
            releaseState();
            for (Object l : snapshot(fAnimatorListeners, anim)) {
                try {
                    ((Animator.AnimatorListener) l).onAnimationEnd(null);
                } catch (Throwable t) {
                    xp.log(Log.WARN, TAG, "onAnimationEnd threw", t);
                }
            }
        }

        /**
         * The window is back at full size: hand the task back (recents finish toHome=false), then let
         * every listener clean up through its cancel path so no "arrived home" logic runs.
         */
        private void completeReverse() {
            try {
                mResumeLastTask.invoke(handler);
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "resumeLastTask failed", t);
            }
            for (Object l : snapshot(fOnUpdateListeners, anim)) {
                invokeQuietly(mListenerOnCancel, l);
            }
            releaseState();
            for (Object l : snapshot(fAnimatorListeners, anim)) {
                try {
                    final Animator.AnimatorListener al = (Animator.AnimatorListener) l;
                    al.onAnimationCancel(null);
                    al.onAnimationEnd(null);
                } catch (Throwable t) {
                    xp.log(Log.WARN, TAG, "listener cancel/end threw", t);
                }
            }
            xp.log(Log.DEBUG, TAG, "reverse-to-open done");
        }

        private void releaseState() {
            try {
                fAnimsStarted.setBoolean(anim, false);
                mSetCanRelease.invoke(anim, true);
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "release state update failed", t);
            }
        }
    }
}

package io.github.colorosanims.hooks;

import android.animation.Animator;
import android.graphics.PointF;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.colorosanims.engine.AnimEngine;
import io.github.colorosanims.engine.MotionState;
import io.github.colorosanims.physics.RectSpringAnimator;
import io.github.colorosanims.physics.SpringPreset;
import io.github.libxposed.api.XposedModule;

/**
 * Close animations (window → icon), ColorOS engine style.
 *
 * <p>Pixel's {@code com.android.quickstep.util.RectFSpringAnim} is used by both the swipe-home gesture
 * and the remote close (back / predictive back). Its physics is fully replaced: Google's springs are
 * never created, {@code start/end/cancel/onTargetPositionChanged} are intercepted, and the window is
 * driven by the ColorOS seven-channel spring. Only the public contract is kept
 * ({@code OnUpdateListener}, {@code AnimatorListener}, {@code setCanRelease}) so Pixel still renders.</p>
 *
 * <p>Every close registers in {@link AnimEngine}. A launch of the same app takes the running close
 * over (and vice versa for remote closes), so interrupting never restarts from scratch.</p>
 */
public final class RectFSpringAnimHook {

    private static final String TAG = "ColorOSAnims";
    private static final String CLS = "com.android.quickstep.util.RectFSpringAnim";
    private static final String SWIPE_HANDLER = "com.android.quickstep.AbsSwipeUpHandler";
    private static final String QTM = "com.android.launcher3.QuickstepTransitionManager";

    /** Package of the app being closed by the remote-close path, set while Pixel builds that animation. */
    private static final ThreadLocal<String> REMOTE_CLOSE_PKG = new ThreadLocal<>();
    /** How long a close Pixel wants dead stays on screen waiting for a launch to take it over. */
    private static final long TAKEOVER_WINDOW_MS = 220;

    private final XposedModule xp;
    private final ClassLoader cl;
    private final Map<Object, Driver> drivers = Collections.synchronizedMap(new WeakHashMap<>());
    /** RectFSpringAnim → the AbsSwipeUpHandler that created it (swipe-home). */
    private final Map<Object, Object> animHandlers = Collections.synchronizedMap(new WeakHashMap<>());
    /** RectFSpringAnim → closing package (remote close). */
    private final Map<Object, String> animPackages = Collections.synchronizedMap(new WeakHashMap<>());

    private Field fStartRect, fTargetRect, fCurrentRect, fOnUpdateListeners, fAnimatorListeners, fAnimsStarted;
    private Method mSetCanRelease, mListenerOnUpdate, mListenerOnCancel;
    private Field fGestureState;
    private Method mGetRunningTask;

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

        xp.hook(Reflect.methodByArity(anim, "start", 3)).intercept(chain -> {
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

        xp.hook(Reflect.method(anim, "end")).intercept(chain -> {
            final Driver d = drivers.get(chain.getThisObject());
            if (d == null) return chain.proceed();
            d.pixelWantsEnd("end()", false);
            return null;
        });

        xp.hook(Reflect.method(anim, "cancel")).intercept(chain -> {
            final Driver d = drivers.get(chain.getThisObject());
            if (d == null) return chain.proceed();
            d.pixelWantsEnd("cancel()", true);
            return null;
        });

        xp.hook(Reflect.method(anim, "onTargetPositionChanged")).intercept(chain -> {
            final Driver d = drivers.get(chain.getThisObject());
            if (d == null) return chain.proceed();
            d.animator.retarget(d.targetRef);
            return null;
        });

        // Remember which package a remote-close animation belongs to.
        for (Constructor<?> c : anim.getDeclaredConstructors()) {
            xp.hook(c).intercept(chain -> {
                final Object r = chain.proceed();
                final String pkg = REMOTE_CLOSE_PKG.get();
                if (pkg != null) animPackages.put(chain.getThisObject(), pkg);
                return r;
            });
        }
        try {
            final Class<?> qtm = cl.loadClass(QTM);
            final Method open = Reflect.methodByArity(qtm, "createWallpaperOpenAnimations", 6);
            xp.hook(open).intercept(chain -> {
                final String prev = REMOTE_CLOSE_PKG.get();
                REMOTE_CLOSE_PKG.set(Targets.packageOf((Object[]) chain.getArg(0), Targets.MODE_CLOSING));
                try {
                    return chain.proceed();
                } finally {
                    REMOTE_CLOSE_PKG.set(prev);
                }
            });
            xp.deoptimize(open);
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "remote close package tracking unavailable", t);
        }

        // Swipe-home: remember the gesture handler (for the app's package).
        try {
            final Class<?> handler = cl.loadClass(SWIPE_HANDLER);
            fGestureState = Reflect.field(handler, "mGestureState");
            mGetRunningTask = Reflect.method(fGestureState.getType(), "getRunningTask");
            xp.hook(Reflect.methodByArity(handler, "createWindowAnimationToHome", 2)).intercept(chain -> {
                final Object result = chain.proceed();
                if (result instanceof Object[] && ((Object[]) result).length > 0 && ((Object[]) result)[0] != null) {
                    animHandlers.put(((Object[]) result)[0], chain.getThisObject());
                }
                return result;
            });
            for (Method m : handler.getDeclaredMethods()) {
                if (m.getName().equals("animateToProgressInternal")) xp.deoptimize(m);
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "swipe handler tracking unavailable", t);
        }

        xp.log(Log.INFO, TAG, "RectFSpringAnim hooked");
    }

    private String gesturePackage(Object handler) {
        if (handler == null || fGestureState == null) return null;
        try {
            final Object gs = fGestureState.get(handler);
            final Object task = gs == null ? null : mGetRunningTask.invoke(gs);
            return task == null ? null : (String) Reflect.method(task.getClass(), "getPackageName").invoke(task);
        } catch (Throwable t) {
            return null;
        }
    }

    private void startDriver(Object anim, PointF velocityPxPerMs) throws Exception {
        final Driver old = drivers.remove(anim);
        if (old != null) old.endExternally("restart");

        final Object handler = animHandlers.get(anim);
        final boolean gesture = handler != null || isGestureCaller();
        final SpringPreset preset = gesture ? SpringPreset.SWIPE_TO_HOME : SpringPreset.REMOTE_CLOSE;
        final String pkg = gesture ? gesturePackage(handler) : animPackages.get(anim);

        final RectF start = new RectF((RectF) fStartRect.get(anim));
        final RectF target = (RectF) fTargetRect.get(anim);
        final Driver d = new Driver(anim, target, pkg);
        drivers.put(anim, d);

        mSetCanRelease.invoke(anim, false);
        fAnimsStarted.setBoolean(anim, true);
        for (Object l : listeners(fAnimatorListeners, anim)) {
            ((Animator.AnimatorListener) l).onAnimationStart(null);
        }

        // A back/remote close while the app is still opening continues from the open's state.
        // (A swipe starts from where the finger left the window, so it never inherits.)
        final AnimEngine engine = AnimEngine.get();
        final MotionState inherited = !gesture && engine != null ? engine.takeOver(pkg, AnimEngine.Kind.CLOSE) : null;
        if (inherited != null) {
            d.animator.startFrom(inherited, target, preset);
        } else {
            final PointF v = velocityPxPerMs == null ? new PointF()
                    : new PointF(velocityPxPerMs.x * 1000f, velocityPxPerMs.y * 1000f);
            d.animator.setTrackRatio(Tracking.ratioFor(target));
            d.animator.start(start, target, v, preset);
        }
        if (engine != null) engine.register(d);
        xp.log(Log.DEBUG, TAG, "close " + preset + " " + pkg + " " + start.toShortString() + " -> "
                + target.toShortString() + (inherited != null ? " (inherited)" : ""));
    }

    private static boolean isGestureCaller() {
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            final String c = e.getClassName();
            if (c.startsWith(QTM)) return false;
            if (c.startsWith(SWIPE_HANDLER) || c.startsWith("com.android.quickstep.LauncherSwipeHandler")
                    || c.startsWith("com.android.quickstep.SwipeUpAnimationLogic")) {
                return true;
            }
        }
        return true;
    }

    private static List<Object> listeners(Field listField, Object owner) {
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

    /** One Pixel {@code RectFSpringAnim} driven by one ColorOS spring; also an engine handle. */
    private final class Driver implements RectSpringAnimator.Listener, AnimEngine.Handle {
        final Object anim;
        /** Pixel mutates its target rect in place before calling onTargetPositionChanged(). */
        final RectF targetRef;
        final String pkg;
        final RectSpringAnimator animator = new RectSpringAnimator(this);
        final RectF pixelCurrentRect;
        private final MotionState last = new MotionState();
        private final Handler mainHandler = new Handler(Looper.getMainLooper());
        private boolean takenOver;
        private boolean interruptedExternally;
        private boolean pendingPixelEnd;
        private boolean pendingCancel;
        private boolean ended;

        Driver(Object anim, RectF targetRef, String pkg) throws IllegalAccessException {
            this.anim = anim;
            this.targetRef = targetRef;
            this.pkg = pkg;
            this.pixelCurrentRect = (RectF) fCurrentRect.get(anim);
        }

        // ---- AnimEngine.Handle

        @Override public String pkg() { return pkg; }

        @Override public AnimEngine.Kind kind() { return AnimEngine.Kind.CLOSE; }

        @Override public boolean isActive() { return animator.isRunning() && !ended; }

        @Override public void snapshot(MotionState out) { animator.snapshot(out); }

        @Override
        public void interrupt() {
            takenOver = true;
            mainHandler.removeCallbacks(deferredEnd);
            animator.stop();
        }

        @Override
        public String describe() {
            return animator.getPreset() + " " + animator.getCurrentRect().toShortString();
        }

        /** Pixel ended/cancelled us before the springs settled. */
        /** Ends now: snaps to the target (Pixel's end() contract). */
        void endExternally(String why) {
            if (ended) return;
            mainHandler.removeCallbacks(deferredEnd);
            if (animator.isRunning()) {
                animator.snapshot(last);
                interruptedExternally = true;
                xp.log(Log.INFO, TAG, "ENGINE close " + pkg + " ended via " + why);
            }
            if (pendingCancel) {
                for (Object l : listeners(fOnUpdateListeners, anim)) invokeQuietly(mListenerOnCancel, l);
            }
            animator.end();
        }

        /**
         * Pixel invalidates the gesture as soon as the launcher pauses (e.g. the user tapped an icon),
         * and ends the window animation with it. ColorOS keeps a close alive until whatever replaces it
         * takes it over, so we do the same: keep flying (and keep the leash) for a short window, and
         * only honour Pixel's end() if nothing took us over by then.
         */
        void pixelWantsEnd(String why, boolean cancel) {
            if (ended) return;
            if (!animator.isRunning()) {
                pendingCancel = cancel;
                endExternally(why);
                return;
            }
            if (pendingPixelEnd) return;
            pendingPixelEnd = true;
            pendingCancel = cancel;
            xp.log(Log.INFO, TAG, "ENGINE close " + pkg + ": Pixel " + why + " — kept alive "
                    + TAKEOVER_WINDOW_MS + "ms for takeover");
            mainHandler.postDelayed(deferredEnd, TAKEOVER_WINDOW_MS);
        }

        private final Runnable deferredEnd = () -> endExternally("deferred Pixel end (no takeover)");

        // ---- RectSpringAnimator.Listener

        @Override
        public void onUpdate(RectSpringAnimator a, RectF rect, float progress) {
            pixelCurrentRect.set(rect);
            for (Object l : listeners(fOnUpdateListeners, anim)) {
                invokeQuietly(mListenerOnUpdate, l, pixelCurrentRect, progress);
            }
        }

        @Override
        public void onEnd(RectSpringAnimator a, boolean natural) {
            if (ended) return;
            ended = true;
            mainHandler.removeCallbacks(deferredEnd);
            drivers.remove(anim);
            final AnimEngine engine = AnimEngine.get();
            if (engine != null && !takenOver) {
                engine.unregister(this, last, interruptedExternally);
            }
            try {
                fAnimsStarted.setBoolean(anim, false);
                mSetCanRelease.invoke(anim, true);
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "release state update failed", t);
            }
            for (Object l : listeners(fAnimatorListeners, anim)) {
                try {
                    ((Animator.AnimatorListener) l).onAnimationEnd(null);
                } catch (Throwable t) {
                    xp.log(Log.WARN, TAG, "onAnimationEnd threw", t);
                }
            }
        }
    }
}

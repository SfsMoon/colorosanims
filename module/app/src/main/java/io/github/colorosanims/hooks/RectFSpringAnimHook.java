package io.github.colorosanims.hooks;

import android.animation.Animator;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.WindowManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.colorosanims.config.AnimConfig;
import io.github.colorosanims.engine.AnimEngine;
import io.github.colorosanims.engine.MotionState;
import io.github.colorosanims.physics.FlingVelocity;
import io.github.colorosanims.physics.RectSpringAnimator;
import io.github.colorosanims.physics.SpringPreset;
import io.github.colorosanims.physics.WindowAlpha;
import io.github.libxposed.api.XposedModule;

/**
 * Close animations (window → icon), ColorOS engine style.
 *
 * <p><b>Physics.</b> Pixel's {@code com.android.quickstep.util.RectFSpringAnim} (swipe-home and remote
 * close) is fully replaced: Google's springs are never created, the window is driven by the ColorOS
 * seven-channel spring; only the public contract ({@code OnUpdateListener}, {@code AnimatorListener},
 * {@code setCanRelease}) is kept so Pixel still renders.</p>
 *
 * <p><b>Gesture lifecycle (ColorOS {@code ICON_CLICK} reverse).</b> On ColorOS the swipe-home gesture
 * stays alive while the close spring flies, and a tap on the flying window / target icon is consumed
 * by the launcher's own handler before any click or activity start; the spring turns around with its
 * velocity and the gesture ends as {@code LAST_TASK}. Pixel instead (1) finishes the recents transition
 * to home early ({@code finishCurrentTransitionToHome}), (2) on touch-down cancels the window animation
 * ({@code InputConsumerProxy} → {@code endRunningWindowAnim}) and (3) forwards the tap as an icon click,
 * which the system turns into {@code startActivityFromRecents(task, null)} — a relaunch without any
 * animation. We restore the ColorOS behaviour:</p>
 * <ul>
 *   <li>{@code finishCurrentTransitionToHome} is deferred until our close spring lands;</li>
 *   <li>a touch-down on the flying window / target icon only arms the reverse (ColorOS {@code ai7}):
 *       Pixel's touch-down {@code endRunningWindowAnim} is skipped, the touch still reaches the launcher;</li>
 *   <li>the icon click is consumed in {@link IconClickHook} (ColorOS {@code OplusItemClickHandler →
 *       clickForRecentAnimReverse}) and reverses the spring to the full window with the open preset,
 *       keeping its velocity;</li>
 *   <li>the gesture end target becomes {@code LAST_TASK} (ColorOS {@code fi7}) and the gesture finishes
 *       through Pixel's own state machine when the spring lands.</li>
 * </ul>
 *
 * <p><b>Engine.</b> Every close registers in {@link AnimEngine} so a launch of the same app can take it
 * over (and a remote close can take over a running launch).</p>
 */
public final class RectFSpringAnimHook {

    private static final String TAG = "ColorOSAnims";
    private static final String CLS = "com.android.quickstep.util.RectFSpringAnim";
    private static final String SWIPE_HANDLER = "com.android.quickstep.AbsSwipeUpHandler";
    private static final String INPUT_PROXY = "com.android.quickstep.util.InputConsumerProxy";
    private static final String QTM = "com.android.launcher3.QuickstepTransitionManager";

    /** Package of the app being closed by the remote-close path, set while Pixel builds that animation. */
    private static final ThreadLocal<String> REMOTE_CLOSE_PKG = new ThreadLocal<>();
    /**
     * How long a close Pixel wants dead stays on screen waiting for a launch to take it over. Plumbing bridge: Pixel
     * ends the remote close before the launch that replaces it starts; ColorOS merges them (REMOTE_MERGE).
     */
    private static final long TAKEOVER_WINDOW_MS = 220;
    /** Set while Pixel's InputConsumerProxy runs its touch-down callback (initInputConsumerIfNeeded(true)). */
    private static final ThreadLocal<Boolean> TOUCH_DOWN = new ThreadLocal<>();
    /** Set while Pixel's FloatingIconView.fastFinish runs (a touch on the launcher during the close). */
    private static final ThreadLocal<Boolean> FAST_FINISH = new ThreadLocal<>();

    private final XposedModule xp;
    private final ClassLoader cl;
    private final Map<Object, Driver> drivers = Collections.synchronizedMap(new WeakHashMap<>());
    /** RectFSpringAnim → the AbsSwipeUpHandler that created it (swipe-home). */
    private final Map<Object, Object> animHandlers = Collections.synchronizedMap(new WeakHashMap<>());
    /** RectFSpringAnim → closing package (remote close). */
    private final Map<Object, String> animPackages = Collections.synchronizedMap(new WeakHashMap<>());

    private Field fStartRect, fTargetRect, fCurrentRect, fOnUpdateListeners, fAnimatorListeners, fAnimsStarted;
    private Method mSetCanRelease, mListenerOnUpdate, mListenerOnCancel;

    // AbsSwipeUpHandler
    private Field fGestureState, fRecentsController, fAnimationCanceled, fHandlerContext, fInputProxy;
    private Field fCurrentShift, fShiftValue;
    /** InputConsumerProxy → touch sequence swallowed because a reverse is in flight. */
    private final Map<Object, Boolean> swallowTouch = Collections.synchronizedMap(new WeakHashMap<>());
    /** Current TouchInteractionHandler touch sequence is kept away from Pixel's gesture detection. */
    private volatile boolean hideFromTis;
    /** A touch on the gesture bar while a window flies home: held until it proves to be a swipe. */
    private MotionEvent heldDown;
    private float heldX, heldY;
    private Method mGetRunningTask, mResumeLastTask, mFinishToHome, mSetEndTarget;
    private Object lastTaskTarget;
    private Method mGetEndTarget;
    /** ColorOS SWIPE_BREAK_LAUNCH: a new gesture that caught an opening window. */
    private SwipeBreakHook breakHook;

    public RectFSpringAnimHook(XposedModule xp, ClassLoader cl) {
        this.xp = xp;
        this.cl = cl;
    }

    // ------------------------------------------------------------------------------------ install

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
            if (!d.reversing) d.animator.retarget(d.targetRef);
            return null;
        });

        installRemoteClosePackageTracking(anim);
        try {
            installGestureLifecycle();
        } catch (Throwable t) {
            xp.log(Log.ERROR, TAG, "gesture lifecycle hooks failed, reverse-on-tap disabled", t);
        }
        xp.log(Log.INFO, TAG, "RectFSpringAnim hooked");
    }

    private void installRemoteClosePackageTracking(Class<?> anim) {
        try {
            for (Constructor<?> c : anim.getDeclaredConstructors()) {
                xp.hook(c).intercept(chain -> {
                    final Object r = chain.proceed();
                    final String pkg = REMOTE_CLOSE_PKG.get();
                    if (pkg != null) animPackages.put(chain.getThisObject(), pkg);
                    return r;
                });
            }
            final Method open = Reflect.methodByArity(cl.loadClass(QTM), "createWallpaperOpenAnimations", 6);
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
    }

    private void installGestureLifecycle() throws Exception {
        final Class<?> handler = cl.loadClass(SWIPE_HANDLER);
        fGestureState = Reflect.field(handler, "mGestureState");
        fRecentsController = Reflect.field(handler, "mRecentsAnimationController");
        fAnimationCanceled = Reflect.field(handler, "mAnimationCanceled");
        fHandlerContext = Reflect.field(handler, "mContext");
        fInputProxy = Reflect.field(handler, "mInputConsumerProxy");
        mGetRunningTask = Reflect.method(fGestureState.getType(), "getRunningTask");
        mResumeLastTask = Reflect.method(handler, "resumeLastTask");
        mFinishToHome = Reflect.method(handler, "finishCurrentTransitionToHome");
        fCurrentShift = Reflect.field(handler, "mCurrentShift");
        fShiftValue = Reflect.field(fCurrentShift.getType(), "value");
        final Class<?> endTargetCls = cl.loadClass("com.android.quickstep.GestureState$GestureEndTarget");
        mSetEndTarget = Reflect.method(fGestureState.getType(), "setEndTarget", endTargetCls, boolean.class);
        mGetEndTarget = Reflect.method(fGestureState.getType(), "getEndTarget");
        for (Object c : endTargetCls.getEnumConstants()) {
            if ("LAST_TASK".equals(((Enum<?>) c).name())) lastTaskTarget = c;
        }
        if (lastTaskTarget == null) throw new IllegalStateException("GestureEndTarget.LAST_TASK missing");

        // which handler created which window animation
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

        // (1) keep the gesture alive while our close spring flies
        xp.hook(mFinishToHome).intercept(chain -> {
            if (parallelOpen.containsKey(chain.getThisObject()) || retired.containsKey(chain.getThisObject())) {
                xp.log(Log.INFO, TAG, "ENGINE finish-to-home held: the recents animation belongs to a parallel launch / newer gesture");
                return null;
            }
            final Driver d = driverFor(chain.getThisObject());
            if (d != null && d.animator.isRunning() && !d.reversing) {
                if (!d.homeFinishDeferred) {
                    d.homeFinishDeferred = true;
                    xp.log(Log.INFO, TAG, "ENGINE gesture " + d.pkg + ": finish-to-home deferred until the spring lands");
                }
                return null;
            }
            if (d != null && d.reversing) return null; // we finish as LAST_TASK instead
            return chain.proceed();
        });

        xp.hook(mResumeLastTask).intercept(chain -> {
            final Object h = chain.getThisObject();
            if (retired.containsKey(h)) {
                // The old gesture of a parallel launch landed its window; the recents animation is the new gesture's.
                xp.log(Log.INFO, TAG, "ENGINE resumeLastTask skipped: handler " + id(h) + " handed its recents animation on");
                return null;
            }
            return chain.proceed();
        });

        // Pixel feeds updateSysUiFlags(max(progress, shiftAtRelease)) every frame, so willFinishToHome and
        // the launcher system-bar flags stay "home" for the whole reverse. ColorOS (i3.x0) derives them from
        // a shift that follows the window, so while reversing we pass the spring's own progress instead.
        final Method updateSysUi = Reflect.method(handler, "updateSysUiFlags", float.class);
        xp.hook(updateSysUi).intercept(chain -> {
            final Driver d = driverFor(chain.getThisObject());
            if (d != null && d.reversing && !d.takenOver) {
                return chain.proceed(new Object[]{Math.max(0f, d.animator.progress())});
            }
            if (parallelOpen.containsKey(chain.getThisObject()) || retired.containsKey(chain.getThisObject())) {
                return chain.proceed(new Object[]{0f}); // ColorOS: the animation now ends in the launching app
            }
            return chain.proceed();
        });
        for (Method m : handler.getDeclaredMethods()) {
            if (m.getName().startsWith("lambda$setupWindowAnimationToHome")) xp.deoptimize(m);
        }

        // ColorOS: a tap on the flying window's target icon is handled by the icon itself (ai7/bi7 on the
        // icon surface) and never becomes a new system gesture. Pixel's TouchInteractionHandler treats a
        // touch near the bottom (hotseat) as the start of a new swipe, resets the running gesture to home
        // and eats the tap. Keep that touch sequence away from it; it still reaches the launcher through
        // the gesture's InputConsumerProxy as a normal click (→ reverse).
        try {
            final Class<?> tis = cl.loadClass("com.android.quickstep.TouchInteractionHandler");
            final Method onInput = Reflect.method(tis, "onInputEvent", android.view.InputEvent.class);
            xp.hook(onInput).intercept(chain -> {
                final Object e = chain.getArg(0);
                if (!(e instanceof MotionEvent)) return chain.proceed();
                final MotionEvent ev = (MotionEvent) e;
                final int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    hideFromTis = false;
                    clearHeld();
                    // Remember gesture-bar touches made while a window flies: the launcher's own state controllers must
                    // never see them (they would open all apps), whichever way the touch reaches the launcher.
                    gestureBarDownTime = anyFlyingHome() != null && inGestureBar(ev, null) ? ev.getDownTime() : -1L;
                    final Driver d = flyingHomeOverIcon(ev.getRawX(), ev.getRawY());
                    if (d != null) {
                        hideFromTis = true;
                        xp.log(Log.INFO, TAG, "ENGINE tap on target icon of " + d.pkg + " kept from gesture detection");
                    } else if (anyFlyingHome() != null) {
                        // ColorOS: touching the gesture bar does not end the flying window. Hold the touch
                        // until it moves past the slop: a tap is dropped (window keeps flying), a swipe is
                        // replayed to Pixel as a new gesture that takes the window over.
                        heldDown = MotionEvent.obtain(ev);
                        heldX = ev.getRawX();
                        heldY = ev.getRawY();
                        return null;
                    }
                }
                if (heldDown != null) {
                    if (a == MotionEvent.ACTION_MOVE) {
                        final float slop = 8f * Resources.getSystem().getDisplayMetrics().density;
                        if (Math.hypot(ev.getRawX() - heldX, ev.getRawY() - heldY) > slop) {
                            final MotionEvent down = heldDown;
                            heldDown = null;
                            xp.log(Log.INFO, TAG, "ENGINE gesture-bar swipe during fly-home -> new gesture");
                            try {
                                xp.getInvoker(onInput).setType(io.github.libxposed.api.XposedInterface.Invoker.Type.ORIGIN)
                                        .invoke(chain.getThisObject(), down);
                            } finally {
                                down.recycle();
                            }
                            return chain.proceed();
                        }
                        return null;
                    }
                    if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                        xp.log(Log.INFO, TAG, "ENGINE tap on gesture bar ignored, window keeps flying");
                        clearHeld();
                        return null;
                    }
                    return null;
                }
                if (hideFromTis) {
                    if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) hideFromTis = false;
                    return null;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "TouchInteractionHandler hook unavailable", t);
        }

        // ColorOS: the launcher never handles a gesture-bar swipe as a workspace swipe. Pixel's state touch controllers
        // (PortraitStatesTouchController → ALL_APPS) get it when it reaches the launcher during a fly-home.
        try {
            final io.github.libxposed.api.XposedInterface.Hooker block = chain -> {
                final Object e = chain.getArg(0);
                if (e instanceof MotionEvent && gestureBarDownTime >= 0
                        && ((MotionEvent) e).getDownTime() == gestureBarDownTime) {
                    return false;
                }
                return chain.proceed();
            };
            for (String c : new String[]{"com.android.launcher3.touch.AbstractStateChangeTouchController",
                    "com.android.launcher3.uioverrides.touchcontrollers.PortraitStatesTouchController"}) {
                xp.hook(Reflect.method(cl.loadClass(c), "onControllerInterceptTouchEvent", MotionEvent.class)).intercept(block);
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "state touch controller guard unavailable", t);
        }

        // A new swipe during a reverse: Pixel switches input consumers and (with LAST_TASK) cancels the old
        // handler's animation so the new gesture continues the same recents animation. Let Pixel do that
        // first (so the old handler is marked canceled and will not resume the task), then yield the window.
        xp.hook(Reflect.method(handler, "onConsumerAboutToBeSwitched")).intercept(chain -> {
            final Driver d = driverFor(chain.getThisObject());
            final Object r = chain.proceed();
            if (parallelOpen.containsKey(chain.getThisObject())) {
                // ColorOS: the appeared app took this recents animation over (LAST_TASK on it); the new gesture
                // continues it on that app, the closing window keeps flying to its icon on its own.
                retired.put(chain.getThisObject(), Boolean.TRUE);
                mergeAppearedIntoTargets(chain.getThisObject());
                xp.log(Log.INFO, TAG, "ENGINE new gesture during a parallel launch: recents animation continues on it"
                        + (d != null ? ", " + d.pkg + " keeps flying" : ""));
                return r;
            }
            if (d != null && !d.ended && d.animator.isRunning()) {
                xp.log(Log.INFO, TAG, "ENGINE new gesture during " + (d.reversing ? "reverse " : "fly-home ") + d.pkg
                        + ": window handed to it at " + d.animator.getCurrentRect().toShortString());
                if (d.reversing && breakHook != null) {
                    // A reversed close is a launch for ColorOS (registry g(): open || reversed): the new
                    // gesture catches it (SWIPE_BREAK_LAUNCH) from its current rect and velocity.
                    final MotionState s = new MotionState();
                    d.animator.snapshot(s);
                    breakHook.offer(d.pkg, s);
                }
                d.interrupt();
            }
            return r;
        });

        // LAST_TASK has recentsAttachedToAppWindow=true (HOME false): Pixel would slide the neighbour task cards
        // in next to the reversing window. ColorOS reverses a single window, so keep the strip detached.
        for (Method m : handler.getDeclaredMethods()) {
            if (!m.getName().equals("maybeUpdateRecentsAttachedState")) continue;
            xp.hook(m).intercept(chain -> {
                final Driver d = driverFor(chain.getThisObject());
                if (d != null && d.reversing && !d.ended) return null;
                if (parallelOpen.containsKey(chain.getThisObject()) || retired.containsKey(chain.getThisObject())) return null;
                return chain.proceed();
            });
        }

        // Pixel's launcher-state guard (mStateListener → onInvalidStateReached) finishes the recents
        // transition and resets the handler mid-flight; ColorOS has no such reset during a reverse.
        for (Method m : handler.getDeclaredMethods()) {
            if (!m.getName().equals("onInvalidStateReached")) continue;
            xp.hook(m).intercept(chain -> {
                final Driver d = driverFor(chain.getThisObject());
                if (d != null && d.reversing && !d.ended) {
                    xp.log(Log.INFO, TAG, "ENGINE suppress onInvalidStateReached(" + chain.getArg(0) + ", " + chain.getArg(1)
                            + ") during reverse " + d.pkg);
                    return null;
                }
                if (parallelOpen.containsKey(chain.getThisObject()) || retired.containsKey(chain.getThisObject())) {
                    xp.log(Log.INFO, TAG, "ENGINE suppress onInvalidStateReached during a parallel launch");
                    return null;
                }
                return chain.proceed();
            });
        }

        // (2) ColorOS ai7: a touch-down on the flying window / target icon only marks the gesture,
        //     so Pixel's touch-down callback must not cancel the window animation. The touch itself
        //     still reaches the launcher; the click decides (see onIconClick).
        final Class<?> proxy = cl.loadClass(INPUT_PROXY);
        final Method onMotion = Reflect.method(proxy, "onInputConsumerMotionEvent", MotionEvent.class);
        xp.hook(onMotion).intercept(chain -> {
            final MotionEvent ev = (MotionEvent) chain.getArg(0);
            final Object proxyObj = chain.getThisObject();
            if (Boolean.TRUE.equals(swallowTouch.get(proxyObj))) {
                final int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) swallowTouch.remove(proxyObj);
                return true;
            }
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && anyFlyingHome() != null && inGestureBar(ev, proxyObj)) {
                // ColorOS: a touch on the gesture bar belongs to the system gesture only. Pixel would also feed it to the
                // launcher through this proxy (LauncherInputConsumer) — a swipe up there opens all apps when the system
                // gesture does not pilfer it. The new gesture is started from TouchInteractionHandler (held/replayed).
                xp.log(Log.INFO, TAG, "ENGINE gesture-bar touch kept from the launcher while a window flies home");
                swallowTouch.put(proxyObj, Boolean.TRUE);
                return true;
            }
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                final Driver rd = driverForProxy(proxyObj);
                if (rd != null && rd.reversing && !rd.ended) {
                    // ColorOS: a touch during a reverse does not kill it. Pixel would invalidate the gesture
                    // and finish it to home, so the whole touch sequence is swallowed here.
                    xp.log(Log.INFO, TAG, "ENGINE swallow touch during reverse " + rd.pkg);
                    swallowTouch.put(proxyObj, Boolean.TRUE);
                    return true;
                }
                final Driver d = driverForProxy(chain.getThisObject());
                if (d != null && !d.ended) {
                    // ColorOS arms the reverse on the ORIGINAL icon the window flies into (OplusFloatingIconView
                    // .prepareForRecentAnimReverse → mOriginalIcon → OplusBubbleTextView), not on the flying window: a
                    // tap anywhere else goes to whatever is under the finger (another icon → launch).
                    if (!d.reversing && d.animator.isRunning()) d.findOriginalIcon(); // live bounds (content is scaling)
                    d.downForReverse = d.reversing || (d.animator.isRunning() && d.hitIcon(ev.getRawX(), ev.getRawY()));
                    d.downX = ev.getRawX();
                    d.downY = ev.getRawY();
                    if (d.downForReverse) xp.log(Log.INFO, TAG, "ENGINE down on the original icon of " + d.pkg + " (ai7): armed");
                }
            } else {
                final Driver d = driverForProxy(proxyObj);
                if (d != null && !d.ended && d.downForReverse && !d.reversing) {
                    final int a = ev.getActionMasked();
                    final float slop = android.view.ViewConfiguration.get((Context) fHandlerContext.get(d.handler)).getScaledTouchSlop();
                    if (a == MotionEvent.ACTION_MOVE && Math.hypot(ev.getRawX() - d.downX, ev.getRawY() - d.downY) > slop) {
                        d.downForReverse = false;
                    } else if (a == MotionEvent.ACTION_CANCEL) {
                        d.downForReverse = false;
                    } else if (a == MotionEvent.ACTION_UP) {
                        d.downForReverse = false;
                        if (d.animator.isRunning() && d.hitIcon(ev.getRawX(), ev.getRawY())) {
                            // ColorOS zh7: a CLICK on the original icon reverses the flying window.
                            xp.log(Log.INFO, TAG, "ENGINE click on the original icon of " + d.pkg + " (zh7) -> reverse");
                            d.tryReverse();
                        }
                    }
                }
            }
            return chain.proceed();
        });
        for (Method m : proxy.getDeclaredMethods()) {
            if (m.getName().equals("onInputConsumerEvent")) xp.deoptimize(m);
        }
        // Pixel's touch-down callback (AbsSwipeUpHandler → endRunningWindowAnim) runs from here on ACTION_DOWN.
        xp.hook(Reflect.method(proxy, "initInputConsumerIfNeeded", boolean.class)).intercept(chain -> {
            if (!Boolean.TRUE.equals(chain.getArg(0))) return chain.proceed();
            TOUCH_DOWN.set(Boolean.TRUE);
            try {
                return chain.proceed();
            } finally {
                TOUCH_DOWN.set(Boolean.FALSE);
            }
        });
        // Pixel's ListenerView: any touch on the launcher fast-finishes the floating icon (→ RectFSpringAnim.end()).
        final Class<?> floatingIcon = cl.loadClass("com.android.launcher3.views.FloatingIconView");
        xp.hook(Reflect.method(floatingIcon, "fastFinish")).intercept(chain -> {
            FAST_FINISH.set(Boolean.TRUE);
            try {
                return chain.proceed();
            } finally {
                FAST_FINISH.set(Boolean.FALSE);
            }
        });
        final Method endRunning = Reflect.method(handler, "endRunningWindowAnim", boolean.class);
        xp.hook(endRunning).intercept(chain -> {
            final Driver d = driverFor(chain.getThisObject());
            if (d != null && !d.ended && d.animator.isRunning() && Boolean.TRUE.equals(TOUCH_DOWN.get())) {
                // ColorOS: a touch never ends the running window animation (i3.R); Pixel's touch-down
                // callback does. Let the spring fly on; the touch itself still reaches the launcher.
                xp.log(Log.INFO, TAG, "ENGINE keep window anim on touch-down (" + (d.reversing ? "reversing"
                        : d.downForReverse ? "down for reverse" : "touch elsewhere") + ")");
                return null;
            }
            return chain.proceed();
        });
        for (Method m : handler.getDeclaredMethods()) {
            final String n = m.getName();
            if (n.startsWith("lambda$new$") || n.equals("invalidateHandler") || n.equals("onActivityRestartAttempt")) {
                xp.deoptimize(m);
            }
        }
        xp.log(Log.INFO, TAG, "gesture lifecycle hooked (reverse-on-tap on)");
    }

    /**
     * ColorOS {@code OplusItemClickHandler} → {@code clickForRecentAnimReverse()}: a click on the icon of
     * the app whose window is flying home reverses that animation instead of starting the activity.
     *
     * @return {@code true} if the click was consumed.
     */
    public boolean onIconClick(String pkg) {
        if (pkg == null) return false;
        final List<Driver> all;
        synchronized (drivers) {
            all = new ArrayList<>(drivers.values());
        }
        for (Driver d : all) {
            if (d.handler == null || d.ended || !pkg.equals(d.pkg)) continue;
            if (d.reversing) {
                xp.log(Log.INFO, TAG, "ENGINE icon click " + pkg + " consumed (already reversing)");
                return true;
            }
            if (d.animator.isRunning() && d.tryReverse()) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------------------------ helpers

    private Driver driverFor(Object handler) {
        if (handler == null) return null;
        synchronized (drivers) {
            for (Driver d : drivers.values()) {
                if (d.handler == handler && !d.ended) return d;
            }
        }
        return null;
    }

    /** Gesture handlers whose recents animation was handed to a newer gesture during a parallel launch. */
    private final Map<Object, Boolean> retired = Collections.synchronizedMap(new WeakHashMap<>());

    private void clearHeld() {
        if (heldDown != null) {
            heldDown.recycle();
            heldDown = null;
        }
    }

    private int gestureBarHeight = -1;
    /** Down time of a gesture-bar touch started while a window flew home, else -1. */
    private volatile long gestureBarDownTime = -1L;


    private Field fRotationTouchHelper;
    private Method mInSwipeUpRegion;

    /** The touch starts in the gesture navigation bar: Pixel's own swipe-up region (RotationTouchHelper). */
    private boolean inGestureBar(MotionEvent ev, Object proxy) {
        final Driver fd = anyFlyingHome();
        if (fd != null && fd.handler != null) {
            try {
                if (fRotationTouchHelper == null) {
                    fRotationTouchHelper = Reflect.field(fd.handler.getClass(), "mRotationTouchHelper");
                }
                final Object rth = fRotationTouchHelper.get(fd.handler);
                if (mInSwipeUpRegion == null) {
                    mInSwipeUpRegion = Reflect.method(rth.getClass(), "isInSwipeUpTouchRegion", MotionEvent.class);
                }
                return (Boolean) mInSwipeUpRegion.invoke(rth, ev);
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "swipe-up region check failed, using the bar height", t);
            }
        }
        if (gestureBarHeight < 0) {
            final Resources res = Resources.getSystem();
            final int id = res.getIdentifier("navigation_bar_gesture_height", "dimen", "android");
            gestureBarHeight = id > 0 ? res.getDimensionPixelSize(id) : Math.round(48f * res.getDisplayMetrics().density);
        }
        final Driver d = anyFlyingHome();
        float screenH = Resources.getSystem().getDisplayMetrics().heightPixels;
        try {
            if (d != null && d.handler != null) screenH = fullWindowRect((Context) fHandlerContext.get(d.handler)).height();
        } catch (Throwable ignored) {
        }
        return ev.getRawY() >= screenH - gestureBarHeight;
    }

    /** Any gesture close still flying home (not reversing). */
    private Driver anyFlyingHome() {
        synchronized (drivers) {
            for (Driver d : drivers.values()) {
                if (d.handler != null && !d.ended && !d.reversing && d.animator.isRunning()) return d;
            }
        }
        return null;
    }

    /** A gesture close still flying home whose target icon contains the point. */
    private Driver flyingHomeOverIcon(float x, float y) {
        synchronized (drivers) {
            for (Driver d : drivers.values()) {
                if (d.handler != null && !d.ended && !d.reversing && d.animator.isRunning()) {
                    d.findOriginalIcon();
                    if (d.hitIcon(x, y)) return d;
                }
            }
        }
        return null;
    }

    private Driver driverForProxy(Object proxy) {
        synchronized (drivers) {
            for (Driver d : drivers.values()) {
                if (d.handler == null || d.ended) continue;
                try {
                    if (fInputProxy.get(d.handler) == proxy) return d;
                } catch (IllegalAccessException ignored) {
                }
            }
        }
        return null;
    }

    static String id(Object o) {
        return o == null ? "null" : Integer.toHexString(System.identityHashCode(o));
    }

    /** Handlers whose recents animation now also carries a parallel launch (ParallelOpenHook). */
    private final Map<Object, Boolean> parallelOpen = Collections.synchronizedMap(new WeakHashMap<>());

    void setParallelOpen(Object handler, boolean on) {
        if (on) parallelOpen.put(handler, Boolean.TRUE);
        else parallelOpen.remove(handler);
    }

    /**
     * ColorOS task-appeared during a HOME gesture ({@code multiInterruptionHandle}): the old gesture now ends in the
     * appeared app B — end target LAST_TASK, B is the gesture's task ({@code z74.n}), willFinishToHome false — and B's
     * target joins the recents targets, so a new swipe continues this recents animation on B.
     */
    void retargetToAppeared(Object handler, Object target) {
        try {
            final Object controller = fRecentsController.get(handler);
            if (controller != null) {
                Reflect.method(controller.getClass(), "setWillFinishToHome", boolean.class).invoke(controller, false);
            }
            final Object gs = fGestureState.get(handler);
            mSetEndTarget.invoke(gs, lastTaskTarget, false);
            // Running task of the old gesture = B: a continued gesture takes it over (createGestureState).
            final Object taskInfo = Reflect.field(target.getClass(), "taskInfo").get(target);
            final Object oldRunning = mGetRunningTask.invoke(gs);
            final Class<?> cachedCls = mGetRunningTask.getReturnType();
            final java.util.List<Object> tasks = new java.util.ArrayList<>();
            tasks.add(taskInfo);
            int display = 0, desk = -1;
            if (oldRunning != null) {
                try {
                    final java.util.List<?> all = (java.util.List<?>) Reflect.field(cachedCls, "mAllCachedTasks").get(oldRunning);
                    final int bId = (int) Reflect.field(taskInfo.getClass(), "taskId").get(taskInfo);
                    if (all != null) {
                        for (Object o : all) {
                            if ((int) Reflect.field(o.getClass(), "taskId").get(o) != bId) tasks.add(o);
                        }
                    }
                    display = Reflect.field(cachedCls, "mDisplayId").getInt(oldRunning);
                    desk = Reflect.field(cachedCls, "mActiveDeskId").getInt(oldRunning);
                } catch (Throwable ignored) {
                }
            }
            final Object cached = cachedCls.getDeclaredConstructor(java.util.List.class, Context.class, int.class, int.class)
                    .newInstance(tasks, fHandlerContext.get(handler), display, desk);
            Reflect.method(gs.getClass(), "updateRunningTask", cachedCls).invoke(gs, cached);
            appearedTargets.put(handler, target);
            xp.log(Log.INFO, TAG, "ENGINE parallel launch: gesture retargeted to the appeared app (LAST_TASK, running task)");
        } catch (Throwable t) {
            xp.log(Log.ERROR, TAG, "parallel launch: retarget failed", t);
        }
    }

    /** handler → appeared (parallel launch) target, merged into the recents targets when a new gesture continues. */
    private final Map<Object, Object> appearedTargets = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * ColorOS merges the appeared task into the recents targets for the continuing gesture. A new targets object (old
     * apps + B as a closing app) replaces TaskAnimationManager.mTargets, so the old gesture — whose window animation
     * still draws A from its own targets object — never transforms B. Release checks are shared.
     */
    private void mergeAppearedIntoTargets(Object handler) {
        final Object target = appearedTargets.remove(handler);
        if (target == null) return;
        try {
            final Object tam = Reflect.field(handler.getClass(), "mTaskAnimationManager").get(handler);
            final Field fTargets = Reflect.field(tam.getClass(), "mTargets");
            final Object targets = fTargets.get(tam);
            if (targets == null) return;
            final int mode = Reflect.field(targets.getClass(), "targetMode").getInt(targets);
            Reflect.field(target.getClass(), "mode").setInt(target, mode);
            // The continuing gesture owns B only: the closing app(s) of the old gesture stay with the old gesture's own
            // window animation (two animations on one leash otherwise). Non-app-mode targets (home/recents) are kept.
            final Object[] apps = (Object[]) Reflect.field(targets.getClass(), "unfilteredApps").get(targets);
            final java.util.List<Object> kept = new java.util.ArrayList<>();
            for (Object a : apps) {
                if (a != target && Reflect.field(a.getClass(), "mode").getInt(a) != mode) kept.add(a);
            }
            kept.add(target);
            final Object[] grown = (Object[]) java.lang.reflect.Array.newInstance(apps.getClass().getComponentType(), kept.size());
            for (int i = 0; i < kept.size(); i++) grown[i] = kept.get(i);
            final Object wallpapers = Reflect.field(targets.getClass(), "wallpapers").get(targets);
            final Object nonApps = Reflect.field(targets.getClass(), "nonApps").get(targets);
            final Object insets = Reflect.field(targets.getClass(), "homeContentInsets").get(targets);
            final Object extras = Reflect.field(targets.getClass(), "extras").get(targets);
            java.lang.reflect.Constructor<?> ctor = null;
            for (java.lang.reflect.Constructor<?> c : targets.getClass().getDeclaredConstructors()) {
                if (c.getParameterCount() == 5) ctor = c;
            }
            if (ctor == null) throw new NoSuchMethodException("RecentsAnimationTargets(5)");
            ctor.setAccessible(true);
            final Object merged = ctor.newInstance(grown, wallpapers, nonApps, insets, extras);
            final Field checks = Reflect.field(targets.getClass(), "mReleaseChecks");
            checks.set(merged, checks.get(targets));
            fTargets.set(tam, merged);
            xp.log(Log.INFO, TAG, "ENGINE parallel launch: the new gesture's recents targets are the appeared app only");
        } catch (Throwable t) {
            xp.log(Log.ERROR, TAG, "parallel launch: target merge failed", t);
        }
    }

    /** Package whose close is flying home for this gesture handler (not reversing), else null. */
    String flyingHomePackage(Object handler) {
        final Driver d = driverFor(handler);
        return d != null && !d.reversing && d.animator.isRunning() ? d.pkg : null;
    }

    public void setBreakHook(SwipeBreakHook b) {
        breakHook = b;
    }

    /** The gesture's end target, or {@code null} while the finger is still down. */
    Object endTargetOf(Object handler) {
        try {
            return mGetEndTarget == null ? null : mGetEndTarget.invoke(fGestureState.get(handler));
        } catch (Throwable t) {
            return null;
        }
    }

    /** The gesture of {@code handler} ends (or is set to end) back in its app. */
    boolean isLastTask(Object handler) {
        try {
            return mGetEndTarget != null && mGetEndTarget.invoke(fGestureState.get(handler)) == lastTaskTarget;
        } catch (Throwable t) {
            return false;
        }
    }

    String gesturePackage(Object handler) {
        if (handler == null || fGestureState == null) return null;
        try {
            final Object gs = fGestureState.get(handler);
            final Object task = gs == null ? null : mGetRunningTask.invoke(gs);
            return task == null ? null : (String) Reflect.method(task.getClass(), "getPackageName").invoke(task);
        } catch (Throwable t) {
            return null;
        }
    }

    private int screenHeight(Object handler) {
        try {
            if (handler != null) return (int) fullWindowRect((Context) fHandlerContext.get(handler)).height();
        } catch (Throwable ignored) {
        }
        return Resources.getSystem().getDisplayMetrics().heightPixels;
    }

    private static RectF fullWindowRect(Context context) {
        final Rect b = context.getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        return new RectF(0, 0, b.width(), b.height());
    }

    private void startDriver(Object anim, PointF velocityPxPerMs) throws Exception {
        final Driver old = drivers.remove(anim);
        if (old != null) old.endExternally("restart");

        final Object handler = animHandlers.get(anim);
        final boolean gesture = handler != null; // created by AbsSwipeUpHandler.createWindowAnimationToHome
        final AnimConfig cfg = AnimConfig.get();
        final SpringPreset preset = cfg.scene(gesture ? AnimConfig.Scene.SWIPE_HOME : AnimConfig.Scene.REMOTE_CLOSE);
        final String pkg = gesture ? gesturePackage(handler) : animPackages.get(anim);

        final RectF start = new RectF((RectF) fStartRect.get(anim));
        final RectF target = (RectF) fTargetRect.get(anim);
        final Driver d = new Driver(anim, target, pkg, handler, preset);
        drivers.put(anim, d);

        mSetCanRelease.invoke(anim, false);
        fAnimsStarted.setBoolean(anim, true);
        for (Object l : listeners(fAnimatorListeners, anim)) {
            ((Animator.AnimatorListener) l).onAnimationStart(null);
        }

        // A back/remote close while the app is still opening continues from the open's state. A swipe
        // starts from where the finger left the window — unless that gesture caught an opening window:
        // then the window is drawn by the break spring and the close continues from it (ColorOS
        // connectFromPriorAnimIfNeeded on the release animation).
        final AnimEngine engine = AnimEngine.get();
        final MotionState inherited = gesture
                ? (handler != null && breakHook != null ? breakHook.claim(handler) : null)
                : engine != null ? engine.takeOver(pkg, AnimEngine.Kind.CLOSE) : null;
        if (gesture) {
            // ColorOS SwipeToHomeAnimCreator: the spring starts from the prior (break) spring's position when the
            // gesture caught a window (connectFromPriorAnimIfNeeded), else from the finger's window rect; either
            // way its velocity is the finger fling mapped by F1 (nj2.C overwrites any inherited velocity).
            final MotionState s = new MotionState();
            if (inherited != null) {
                s.copyFrom(inherited);
            } else {
                s.rect.set(start);
                s.trackRatio = Tracking.ratioFor(target);
                s.alpha = 1f;
                s.iconness = 0f;
            }
            s.preset = preset;
            FlingVelocity.apply(velocityPxPerMs, s.rect, target, screenHeight(handler), cfg.fling, s);
            d.animator.startFrom(s, target, preset);
        } else if (inherited != null) {
            // ColorOS reverses the interrupted open (ReverseSource): its window keeps fading by the open's nf8.a window
            // on the remapped progress.
            d.reverseAlphaFrom(inherited, target.width());
            d.animator.startFrom(inherited, target, preset);
        } else {
            final PointF v = velocityPxPerMs == null ? new PointF()
                    : new PointF(velocityPxPerMs.x * 1000f, velocityPxPerMs.y * 1000f);
            d.animator.setTrackRatio(Tracking.ratioFor(target));
            d.animator.start(start, target, v, preset);
        }
        final io.github.colorosanims.engine.ContentEngine content = io.github.colorosanims.engine.ContentEngine.get();
        if (content != null) content.close("close " + preset + " " + pkg, preset);
        if (engine != null) {
            if (inherited == null) engine.interruptAll(pkg, d);
            engine.register(d);
        }
        xp.log(Log.DEBUG, TAG, "close " + preset + " " + pkg + " " + start.toShortString() + " -> "
                + target.toShortString() + " fling=" + velocityPxPerMs + (inherited != null ? " (inherited " + inherited + ")" : "") + (handler != null ? " (gesture " + id(handler) + ")" : ""));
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

    // ------------------------------------------------------------------------------------ Pixel runners

    /**
     * Pixel's per-frame window renderer of a close: {@code SwipeUpAnimationLogic.SpringAnimationRunner} (swipe home) or a
     * {@code remoteanimations.SpringAnimRunner} (remote close). Both map the corner radius from the progress between
     * a start and an end radius and fade the window by their own curve; we feed both from the ColorOS spring.
     */
    private static final class Runner {
        final boolean home;
        final Field fStart, fEnd, fTargets;
        final Map<Object, float[]> radii = Collections.synchronizedMap(new WeakHashMap<>());

        Runner(boolean home, Field fStart, Field fEnd, Field fTargets) {
            this.home = home;
            this.fStart = fStart;
            this.fEnd = fEnd;
            this.fTargets = fTargets;
        }

        /**
         * ColorOS drives the corner radius with its own spring channel (radius 400/1.0); Pixel maps it from the width
         * progress ({@code mapRange(progress, start, end)}). Collapsing both ends onto the channel value feeds it.
         */
        void radiusFromChannel(Object l, float iconness) {
            try {
                float[] r = radii.get(l);
                if (r == null) {
                    r = new float[]{fStart.getFloat(l), fEnd.getFloat(l)};
                    radii.put(l, r);
                }
                final float c = Math.max(0f, Math.min(1f, iconness));
                final float v = r[0] + (r[1] - r[0]) * c;
                fStart.setFloat(l, v);
                fEnd.setFloat(l, v);
            } catch (Throwable ignored) {
            }
        }

        /** Leashes of the closing app targets (mode CLOSING) the remote runner fades. */
        Set<SurfaceControl> closingLeashes(Object l) {
            final Set<SurfaceControl> out = new HashSet<>();
            if (fTargets == null) return out;
            try {
                final Object[] targets = (Object[]) fTargets.get(l);
                if (targets == null) return out;
                for (Object t : targets) {
                    if (t == null || t.getClass().getField("mode").getInt(t) != Targets.MODE_CLOSING) continue;
                    final Object leash = t.getClass().getField("leash").get(t);
                    if (leash instanceof SurfaceControl) out.add((SurfaceControl) leash);
                }
            } catch (Throwable ignored) {
            }
            return out;
        }
    }

    private Runner homeRunner, remoteRunner;
    private Class<?> homeRunnerCls, remoteRunnerCls;

    private Runner runnerOf(Object l) {
        try {
            if (homeRunnerCls == null) {
                homeRunnerCls = cl.loadClass("com.android.quickstep.SwipeUpAnimationLogic$SpringAnimationRunner");
                remoteRunnerCls = cl.loadClass("com.android.launcher3.remoteanimations.SpringAnimRunner");
            }
            if (homeRunnerCls.isInstance(l)) {
                if (homeRunner == null) {
                    homeRunner = new Runner(true, Reflect.field(homeRunnerCls, "mStartRadius"),
                            Reflect.field(homeRunnerCls, "mEndRadius"), null);
                }
                return homeRunner;
            }
            if (remoteRunnerCls.isInstance(l)) {
                if (remoteRunner == null) {
                    remoteRunner = new Runner(false, Reflect.field(remoteRunnerCls, "startRadius"),
                            Reflect.field(remoteRunnerCls, "endRadius"), Reflect.field(remoteRunnerCls, "appTargets"));
                }
                return remoteRunner;
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "close runner lookup failed", t);
        }
        return null;
    }

    // ------------------------------------------------------------------------------------ driver

    /** One Pixel {@code RectFSpringAnim} driven by one ColorOS spring; also an engine handle. */
    private final class Driver implements RectSpringAnimator.Listener, AnimEngine.Handle {
        final Object anim;
        /** Pixel mutates its target rect in place before calling onTargetPositionChanged(). */
        final RectF targetRef;
        final String pkg;
        /** Owning swipe handler, or null for remote closes. */
        final Object handler;
        final RectSpringAnimator animator = new RectSpringAnimator(this);
        final RectF pixelCurrentRect;
        private final MotionState last = new MotionState();
        private final Handler mainHandler = new Handler(Looper.getMainLooper());

        boolean reversing;
        boolean downForReverse;
        float downX, downY;
        /** On-screen bounds of the original icon view the window flies into (ColorOS mOriginalIcon). */
        final RectF iconBounds = new RectF();
        /** Launcher's recents input consumer, unregistered while this reverse flies. */
        private Object unregisteredConsumer;
        float releaseShift, reverseFullWidth;
        boolean homeFinishDeferred;
        boolean ended;
        boolean takenOver;
        private boolean interruptedExternally;
        private boolean pendingPixelEnd;
        private boolean pendingCancel;

        /** Close springs this driver started with (its window-alpha scene, also while reversing). */
        final SpringPreset closeScene;

        Driver(Object anim, RectF targetRef, String pkg, Object handler, SpringPreset closeScene)
                throws IllegalAccessException {
            this.closeScene = closeScene;
            this.anim = anim;
            this.targetRef = targetRef;
            this.pkg = pkg;
            this.handler = handler;
            this.pixelCurrentRect = (RectF) fCurrentRect.get(anim);
        }

        // ---- reverse (ColorOS ICON_CLICK)

        boolean hitIcon(float x, float y) {
            if (iconBounds.isEmpty()) findOriginalIcon();
            return iconBounds.contains(x, y);
        }

        /**
         * ColorOS installs the reverse listeners on the original icon view itself (OplusBubbleTextView: icon + label +
         * padding). Find Pixel's view for this app nearest to the animation target; fall back to the target rect.
         */
        void findOriginalIcon() {
            iconBounds.set(targetRef);
            final View best = IconViews.find(pkg, targetRef);
            if (best != null) {
                final RectF b = new RectF();
                IconViews.bounds(best, b);
                if (Math.hypot(b.centerX() - targetRef.centerX(), b.centerY() - targetRef.centerY())
                        < Math.max(targetRef.width(), targetRef.height())) {
                    iconBounds.set(b);
                }
            }
        }

        private void unregisterInputConsumer() {
            try {
                final Object proxy = fInputProxy.get(handler);
                final Object icc = Reflect.field(proxy.getClass(), "mInputConsumerController").get(proxy);
                Reflect.method(icc.getClass(), "unregisterInputConsumer").invoke(icc);
                unregisteredConsumer = icc;
                xp.log(Log.INFO, TAG, "ENGINE " + pkg + ": recents input consumer removed (reverse: app takes touches)");
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "unregisterInputConsumer failed", t);
            }
        }

        private void restoreInputConsumer() {
            final Object icc = unregisteredConsumer;
            if (icc == null) return;
            unregisteredConsumer = null;
            try {
                Reflect.method(icc.getClass(), "registerInputConsumer").invoke(icc);
                xp.log(Log.INFO, TAG, "ENGINE " + pkg + ": recents input consumer restored");
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "registerInputConsumer failed", t);
            }
        }

        boolean tryReverse() {
            if (handler == null || reversing || ended || !animator.isRunning()) return false;
            if (!AnimConfig.get().behavior.reverseOnTap) return false;
            try {
                if (fRecentsController.get(handler) == null || fAnimationCanceled.getBoolean(handler)) {
                    xp.log(Log.INFO, TAG, "ENGINE reverse " + pkg + " impossible: gesture already finished");
                    return false;
                }
                mainHandler.removeCallbacks(deferredEnd);
                pendingPixelEnd = false;
                final RectF full = fullWindowRect((Context) fHandlerContext.get(handler));
                // ColorOS fxa.redirectAllRecentsEndTargetTo(LAST_TASK): recentsController.setWillFinishToHome(
                // target.isLauncher = false). Without it Shell keeps willFinishToHome=true from the home gesture
                // and finish(toHome=false) leaves home on top: the window vanishes and touches hit the launcher.
                final Object controller = fRecentsController.get(handler);
                try {
                    Reflect.method(controller.getClass(), "setWillFinishToHome", boolean.class).invoke(controller, false);
                    xp.log(Log.INFO, TAG, "ENGINE " + pkg + ": setWillFinishToHome(false)");
                } catch (Throwable t) {
                    xp.log(Log.ERROR, TAG, "setWillFinishToHome(false) failed", t);
                }
                // ColorOS zh7.tryReverseRecentAnim → qz8.f() = disableInputConsumer: the reversing app takes touches
                // right away. On AOSP Shell setInputConsumerEnabled(false) is a no-op (true only moves focus to
                // recents); the consumer is the launcher's "recents_animation_input_consumer" window
                // (InputConsumerController), so it is unregistered for the reverse and registered again when the
                // reverse ends or is displaced. Shell keeps focus on the transient-hide task meanwhile
                // (TransitionController.shouldKeepFocus), so the touch reaches the app window.
                unregisterInputConsumer();
                // ColorOS redirectAllRecentsEndTargetTo(LAST_TASK): end target switches at reverse start.
                // (Pixel's launcher-state guard is suppressed while the reverse flies.) With a non-launcher
                // target a new swipe makes Pixel hand the recents animation over (cancelCurrentAnimation)
                // instead of reset() → finish to home.
                mSetEndTarget.invoke(fGestureState.get(handler), lastTaskTarget, false);
                reverseFullWidth = full.width();
                try {
                    releaseShift = fShiftValue.getFloat(fCurrentShift.get(handler));
                } catch (Throwable t) {
                    releaseShift = 0f;
                }
                reversing = true;
                xp.log(Log.INFO, TAG, "ENGINE REVERSE-TO-OPEN " + pkg + " shift=" + releaseShift + " from "
                        + animator.getCurrentRect().toShortString() + " -> " + full.toShortString());
                final SpringPreset reverseScene = AnimConfig.get().scene(AnimConfig.Scene.REVERSE);
                animator.reverse(full, reverseScene);
                final io.github.colorosanims.engine.ContentEngine content = io.github.colorosanims.engine.ContentEngine.get();
                if (content != null) content.open("reverse " + pkg, reverseScene);
                return true;
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "reverse failed", t);
                reversing = false;
                return false;
            }
        }

        // ---- AnimEngine.Handle

        @Override public String pkg() { return pkg; }

        @Override public AnimEngine.Kind kind() { return reversing ? AnimEngine.Kind.OPEN : AnimEngine.Kind.CLOSE; }

        @Override public boolean isActive() { return animator.isRunning() && !ended; }

        @Override
        public void snapshot(MotionState out) {
            animator.snapshot(out);
            // A tap-reverse keeps the close listener (and its alpha scene) on the close progress scale.
            if (reversing) out.preset = closeScene;
        }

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

        // ---- Pixel asking us to stop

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
         * ColorOS keeps a close alive until whatever replaces it takes it over: keep flying (and keep the
         * leash) for a short window and only honour Pixel's end()/cancel() if nothing took us over.
         */
        void pixelWantsEnd(String why, boolean cancel) {
            if (ended) return;
            if (handler != null && animator.isRunning() && (parallelOpen.containsKey(handler) || retired.containsKey(handler))) {
                xp.log(Log.INFO, TAG, "ENGINE ignore Pixel " + why + " on " + pkg + ": it lands on its own (parallel launch)");
                return;
            }
            if (!reversing && animator.isRunning() && Boolean.TRUE.equals(FAST_FINISH.get())) {
                // Pixel's ListenerView fast-finishes the floating icon on any touch; ColorOS lets it land.
                xp.log(Log.INFO, TAG, "ENGINE ignore fastFinish on " + pkg + (downForReverse ? " (armed, reverse refused)" : " (touch elsewhere)"));
                return;
            }
            if (reversing) {
                // A new gesture / invalidation took the window: yield in place (ColorOS prior-client rule).
                xp.log(Log.INFO, TAG, "ENGINE reverse " + pkg + " displaced by Pixel " + why + ", stopping in place");
                interrupt();
                return;
            }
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
            if (reversing && !takenOver) followShift(rect.width());
            pixelCurrentRect.set(rect);
            final float windowAlpha = windowAlpha(rect.width());
            final SpringPreset alphaScene = reversedPreset != null ? reversedPreset : closeScene;
            for (Object l : listeners(fOnUpdateListeners, anim)) {
                final Runner runner = runnerOf(l);
                if (runner == null) {
                    invokeQuietly(mListenerOnUpdate, l, pixelCurrentRect, progress);
                    continue;
                }
                runner.radiusFromChannel(l, a.radius.getValue());
                // ColorOS ko4.f: the icon surface under a closing (or reversing) window stays opaque.
                AlphaHook.ICON.set(WindowAlpha.icon(alphaScene, false, false, windowAlpha));
                if (runner.home) AlphaHook.HOME_ALPHA.set(windowAlpha);
                else AlphaHook.REMOTE.set(new AlphaHook.Remote(runner.closingLeashes(l), windowAlpha));
                try {
                    invokeQuietly(mListenerOnUpdate, l, pixelCurrentRect, progress);
                } finally {
                    AlphaHook.ICON.remove();
                    AlphaHook.HOME_ALPHA.remove();
                    AlphaHook.REMOTE.remove();
                }
            }
        }

        // ---- window alpha (ColorOS nf8.a)

        /** Interrupted open this close reverses (ColorOS ReverseSource): its scene and progress at the takeover. */
        private SpringPreset reversedPreset;
        private float reversedA0, reversedFromWidth, reversedToWidth;

        void reverseAlphaFrom(MotionState inherited, float targetWidth) {
            if (inherited.preset == null || !inherited.preset.opening) return;
            reversedPreset = inherited.preset;
            reversedA0 = inherited.progress;
            reversedFromWidth = inherited.rect.width();
            reversedToWidth = targetWidth;
        }

        private float windowAlpha(float width) {
            final float channel = animator.alpha.getValue();
            if (reversedPreset != null) {
                return WindowAlpha.window(reversedPreset,
                        WindowAlpha.reversedProgress(reversedA0, width, reversedFromWidth, reversedToWidth), channel);
            }
            // A tap-reverse keeps the close listener and its progress scale (ColorOS ej2 / hj2 D0).
            return WindowAlpha.window(closeScene, animator.progress(), channel);
        }

        @Override
        public void onEnd(RectSpringAnimator a, boolean natural) {
            if (ended) return;
            ended = true;
            mainHandler.removeCallbacks(deferredEnd);
            drivers.remove(anim);
            restoreInputConsumer();
            final AnimEngine engine = AnimEngine.get();
            if (engine != null && !takenOver) engine.unregister(this, last, interruptedExternally);
            if (reversing && !takenOver) {
                final io.github.colorosanims.engine.ContentEngine content = io.github.colorosanims.engine.ContentEngine.get();
                if (content != null) content.settleBehindApp("reverse landed " + pkg);
                setShift(0f);
                // ColorOS fi7: GestureState.setEndTarget(LAST_TASK, false). Done on landing (not at reverse
                // start) so Pixel's launcher-state guard never sees LAST_TASK while the workspace is still
                // animating home; the listeners below then settle the gesture via onSettledOnEndTarget →
                // STATE_RESUME_LAST_TASK → resumeLastTask.
                try {
                    mSetEndTarget.invoke(fGestureState.get(handler), lastTaskTarget, false);
                } catch (Throwable t) {
                    xp.log(Log.ERROR, TAG, "setEndTarget(LAST_TASK) failed", t);
                }
            }

            release();
            for (Object l : listeners(fAnimatorListeners, anim)) {
                try {
                    ((Animator.AnimatorListener) l).onAnimationEnd(null);
                } catch (Throwable t) {
                    xp.log(Log.WARN, TAG, "onAnimationEnd threw", t);
                }
            }
            if (reversing && takenOver) {
                xp.log(Log.INFO, TAG, "ENGINE REVERSE-TO-OPEN " + pkg + " displaced, old gesture left to Pixel");
                return;
            }
            if (reversing) {
                xp.log(Log.INFO, TAG, "ENGINE REVERSE-TO-OPEN " + pkg + " landed, gesture ends as LAST_TASK");
                return;
            }
            if (homeFinishDeferred && handler != null) {
                xp.log(Log.INFO, TAG, "ENGINE gesture " + pkg + ": spring landed, finishing to home");
                try {
                    mFinishToHome.invoke(handler);
                } catch (Throwable t) {
                    xp.log(Log.ERROR, TAG, "deferred finish-to-home failed", t);
                }
            }
        }

        /**
         * ColorOS keeps the gesture shift in step with the window (i3.x0 reads it every frame). Pixel's shift
         * stays frozen at the release value, so after landing Pixel redraws the window at that smaller size
         * (visible shrink-then-grow). Map the window width back to a shift: release size → release shift,
         * full window → 0. Written without notifying listeners so Pixel does not render the window twice.
         */
        private void followShift(float width) {
            final float startW = animator.getStartWidth();
            if (reverseFullWidth <= startW + 1f) return;
            final float f = Math.max(0f, Math.min(1f, (reverseFullWidth - width) / (reverseFullWidth - startW)));
            setShift(releaseShift * f);
        }

        private void setShift(float v) {
            try {
                fShiftValue.setFloat(fCurrentShift.get(handler), v);
            } catch (Throwable ignored) {
            }
        }

        private void release() {
            try {
                fAnimsStarted.setBoolean(anim, false);
                mSetCanRelease.invoke(anim, true);
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "release state update failed", t);
            }
        }
    }
}

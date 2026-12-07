package io.github.colorosanims.hooks;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.colorosanims.config.AnimConfig;
import io.github.colorosanims.engine.AnimEngine;
import io.github.colorosanims.engine.ContentEngine;
import io.github.colorosanims.engine.MotionState;
import io.github.colorosanims.physics.RectSpringAnimator;
import io.github.colorosanims.physics.SpringPreset;
import io.github.libxposed.api.XposedModule;

/**
 * A new swipe catches the window of an app that is still opening (or of a close that reversed to open):
 * port of ColorOS {@code SWIPE_BREAK_LAUNCH}.
 *
 * <ul>
 *   <li><b>Start</b> — ColorOS {@code t77} (recents animation start) → {@code n1()} finds the running launch
 *       animation (open or reversed) → {@code SwipeBreakLaunchAnimRunner} → {@code x52.connectFromPriorAnimIfNeeded}
 *       → {@code nj2.g()}: a new spring continues from the old one's rect and velocity. Pixel counterpart:
 *       {@code AbsSwipeUpHandler.onRecentsAnimationStart}; the old animation comes from {@link AnimEngine}
 *       (a running {@code Launch}) or from a reverse displaced by this gesture's consumer switch.</li>
 *   <li><b>Every frame</b> — ColorOS {@code gesture/c.applyScrollAndTransform}: while the break spring runs the
 *       TaskViewSimulator rect ({@code gza.b()}) is only the spring's target ({@code nj2.G}) and the window is
 *       drawn from the spring. Pixel counterpart: {@code TaskViewSimulator.onBuildTargetParams} — its matrix and
 *       crop are replaced by the spring rect after Pixel computed its own rect.</li>
 *   <li><b>Release</b> — HOME: the close spring starts from the break spring ({@link #claim}, ColorOS
 *       {@code connectFromPriorAnimIfNeeded} on the release animation). Any other target: Pixel's
 *       {@code onSettledOnEndTarget} (resume last task / overview screenshot) waits until the spring landed.</li>
 * </ul>
 *
 * Spring: ColorOS {@code p7a} ({@link SpringPreset#SWIPE_BREAK}).
 */
public final class SwipeBreakHook {

    private static final String TAG = "ColorOSAnims";
    private static final String HANDLER = "com.android.quickstep.AbsSwipeUpHandler";
    private static final String TVS = "com.android.quickstep.util.TaskViewSimulator";
    /** A state offered by a displaced animation stays claimable this long. */
    private static final long OFFER_GRACE_MS = 600;
    /** Gesture settle waits at most this long for the spring. */
    private static final long SETTLE_WAIT_MAX_MS = 450;

    private final XposedModule xp;
    private final ClassLoader cl;
    private final RectFSpringAnimHook springs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Break> breaks = new ArrayList<>();

    private Field fRemoteHandles, fRecentsController, fTmpCropRect;
    private Method mHandleTvs, mHandleParams, mTvsApply, mGetCurrentRect, mSettle;
    private Class<?> propsClass;
    private Method mSetCrop, mSetMatrix;

    private String offeredPkg;
    private final MotionState offered = new MotionState();
    private long offeredAt;
    /** Our own replay of onSettledOnEndTarget must reach Pixel. */
    private boolean settling;

    public SwipeBreakHook(XposedModule xp, ClassLoader cl, RectFSpringAnimHook springs) {
        this.xp = xp;
        this.cl = cl;
        this.springs = springs;
    }

    public void install() throws Exception {
        final Class<?> handler = cl.loadClass(HANDLER);
        final Class<?> tvs = cl.loadClass(TVS);
        final Class<?> handle = cl.loadClass("com.android.quickstep.RemoteTargetGluer$RemoteTargetHandle");
        fRemoteHandles = Reflect.field(handler, "mRemoteTargetHandles");
        fRecentsController = Reflect.field(handler, "mRecentsAnimationController");
        fTmpCropRect = Reflect.field(tvs, "mTmpCropRect");
        mHandleTvs = Reflect.method(handle, "getTaskViewSimulator");
        mHandleParams = Reflect.method(handle, "getTransformParams");
        mGetCurrentRect = Reflect.method(tvs, "getCurrentRect");
        mTvsApply = Reflect.method(tvs, "apply", mHandleParams.getReturnType());
        mSettle = Reflect.method(handler, "onSettledOnEndTarget");

        // ColorOS t77: the recents animation of a new gesture started — catch a running launch.
        xp.hook(Reflect.methodByArity(handler, "onRecentsAnimationStart", 3)).intercept(chain -> {
            final Object r = chain.proceed();
            try {
                maybeStart(chain.getThisObject());
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "swipe break start failed", t);
            }
            return r;
        });

        // The caught window is the running task: the recents strip is centered on it (no scroll offset). After fast
        // gestures RecentsView may sit a page away and TaskViewSimulator would carry that scroll into the window
        // (the window flew in from the side).
        final Method tvsApply2 = Reflect.methodByArity(tvs, "apply", 2);
        final Field fScroll = Reflect.field(tvs, "recentsViewScroll");
        final Field fScrollValue = Reflect.field(fScroll.getType(), "value");
        xp.hook(tvsApply2).intercept(chain -> {
            if (forTvs(chain.getThisObject()) != null) {
                try {
                    fScrollValue.setFloat(fScroll.get(chain.getThisObject()), 0f);
                } catch (Throwable ignored) {
                }
            }
            return chain.proceed();
        });

        // ColorOS applyScrollAndTransform: TaskViewSimulator rect = spring target, window = spring rect.
        Method build = null;
        for (Method m : tvs.getDeclaredMethods()) {
            if (m.getName().equals("onBuildTargetParams") && m.getParameterCount() == 3) build = m;
        }
        if (build == null) throw new NoSuchMethodException("TaskViewSimulator.onBuildTargetParams");
        xp.hook(build).intercept(chain -> {
            final Object r = chain.proceed();
            final Break b = forTvs(chain.getThisObject());
            if (b != null) {
                try {
                    b.render(chain.getThisObject(), chain.getArg(0));
                } catch (Throwable t) {
                    xp.log(Log.ERROR, TAG, "swipe break render failed, window back to Pixel", t);
                    b.finish("render error", false);
                }
            }
            return r;
        });

        // Settle (resume last task / overview screenshot) only after the window landed.
        xp.hook(mSettle).intercept(chain -> {
            final Break b = forHandler(chain.getThisObject());
            if (b == null || settling) return chain.proceed();
            if (b.animator.isRunning()) {
                if (!b.settlePending) {
                    b.settlePending = true;
                    xp.log(Log.INFO, TAG, "ENGINE break " + b.pkg + ": gesture settle waits for the spring");
                    main.postDelayed(b.settleTimeout, SETTLE_WAIT_MAX_MS);
                }
                return null;
            }
            b.finish("settled", true);
            return chain.proceed();
        });

        // A newer gesture takes the window: pass the break spring on (ColorOS chains break params).
        xp.hook(Reflect.method(handler, "onConsumerAboutToBeSwitched")).intercept(chain -> {
            final Break b = forHandler(chain.getThisObject());
            if (b != null) {
                final MotionState s = new MotionState();
                b.animator.snapshot(s);
                offer(b.pkg, s);
                b.finish("new gesture", false);
            }
            return chain.proceed();
        });
        for (Method m : handler.getDeclaredMethods()) {
            if (!m.getName().equals("invalidateHandler")) continue;
            xp.hook(m).intercept(chain -> {
                final Break b = forHandler(chain.getThisObject());
                if (b != null) b.finish("handler invalidated", false);
                return chain.proceed();
            });
        }
        xp.log(Log.INFO, TAG, "Swipe break (catch opening window) hooked");
    }

    // ------------------------------------------------------------------------------------ API

    /** A reverse displaced by a new gesture leaves its state for that gesture (ColorOS ReverseSource → break). */
    public void offer(String pkg, MotionState s) {
        if (pkg == null || s == null) return;
        offeredPkg = pkg;
        offered.copyFrom(s);
        offeredAt = SystemClock.uptimeMillis();
        xp.log(Log.INFO, TAG, "ENGINE break offer " + pkg + " " + s);
    }

    /**
     * Release to home: the close spring continues from the break spring (ColorOS connectFromPriorAnimIfNeeded).
     *
     * @return the break state, or {@code null} if this gesture did not catch a window
     */
    public MotionState claim(Object handler) {
        final Break b = forHandler(handler);
        if (b == null) return null;
        final MotionState s = new MotionState();
        b.animator.snapshot(s);
        b.finish("released to home", false);
        xp.log(Log.INFO, TAG, "ENGINE break " + b.pkg + " -> close from " + s);
        return s;
    }

    // ------------------------------------------------------------------------------------ internals

    private void maybeStart(Object handler) throws Exception {
        if (!AnimConfig.get().behavior.swipeBreak) return;
        final String pkg = springs.gesturePackage(handler);
        if (pkg == null || forHandler(handler) != null) return;
        MotionState from = null;
        if (pkg.equals(offeredPkg) && SystemClock.uptimeMillis() - offeredAt <= OFFER_GRACE_MS) {
            from = new MotionState();
            from.copyFrom(offered);
        }
        offeredPkg = null;
        if (from == null) {
            final AnimEngine engine = AnimEngine.get();
            from = engine != null ? engine.takeOver(pkg, AnimEngine.Kind.CLOSE) : null;
        }
        if (from == null) return;
        final Object[] handles = (Object[]) fRemoteHandles.get(handler);
        if (handles == null || handles.length == 0) return;
        final Object tvs = mHandleTvs.invoke(handles[0]);
        final Object params = mHandleParams.invoke(handles[0]);
        if (tvs == null || params == null) return;

        // ColorOS break (t0.x = 1): the caught window is opaque from the first frame.
        from.alpha = 1f;
        final Break b = new Break(handler, tvs, params, pkg);
        breaks.add(b);
        b.animator.startFollow(from, from.rect, b.scene);
        // ColorOS SwipeBreakLaunchAnimRunner.handleIconSurface: the icon surface / floating icon of the caught launch is
        // hidden (setFivHide) and the original icon stays hidden while the gesture holds the window. Pixel's cancelled
        // launch shows the original icon again at once, so it is hidden here until the window lands.
        b.hideOriginalIcon(from.rect);
        // Draw the caught rect right away: until the gesture's first frame the leash shows where the cancelled launch
        // left it (Shell puts it at its end state, full screen — a one-frame flash).
        try {
            mTvsApply.invoke(tvs, params);
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "swipe break first frame failed", t);
        }
        xp.log(Log.INFO, TAG, "ENGINE SWIPE-BREAK " + pkg + ": gesture catches the window at " + from);
    }

    private Break forHandler(Object handler) {
        for (Break b : breaks) if (b.handler == handler) return b;
        return null;
    }

    private Break forTvs(Object tvs) {
        for (Break b : breaks) if (b.tvs == tvs) return b;
        return null;
    }

    /** One caught window: a spring chasing the gesture's TaskViewSimulator rect. */
    private final class Break implements RectSpringAnimator.Listener {
        final Object handler, tvs, params;
        final String pkg;
        final RectSpringAnimator animator = new RectSpringAnimator(this);
        final SpringPreset scene = AnimConfig.get().scene(AnimConfig.Scene.SWIPE_BREAK);
        boolean settlePending;
        private boolean done;
        private android.view.View hiddenIcon;

        void hideOriginalIcon(RectF near) {
            hiddenIcon = IconViews.find(pkg, near);
            if (hiddenIcon != null) hiddenIcon.setTransitionAlpha(0f);
        }

        private void restoreOriginalIcon() {
            if (hiddenIcon != null) {
                hiddenIcon.setTransitionAlpha(1f);
                hiddenIcon = null;
            }
        }

        Break(Object handler, Object tvs, Object params, String pkg) {
            this.handler = handler;
            this.tvs = tvs;
            this.params = params;
            this.pkg = pkg;
        }

        final Runnable settleTimeout = this::onSettleTimeout;

        private void onSettleTimeout() {
            if (!done && settlePending) {
                xp.log(Log.INFO, TAG, "ENGINE break " + pkg + ": spring still moving, settling anyway");
                runSettle();
            }
        }

        /** Inside Pixel's onBuildTargetParams: Pixel's rect becomes the target, the spring rect is drawn. */
        void render(Object tvsObj, Object surfaceProps) throws Exception {
            final RectF target = new RectF((RectF) mGetCurrentRect.invoke(tvsObj));
            if (target.width() < 1f || target.height() < 1f) return;
            // ColorOS applyScrollAndTransform: the gesture rect as is (gza.b()) is the spring target (nj2.G).
            animator.follow(target);
            final RectF cur = animator.getCurrentRect();
            // Crop the window to the spring's aspect around its center (as the open animation does), then map
            // that crop exactly onto the spring rect.
            final RectF crop = new RectF((Rect) fTmpCropRect.get(tvsObj));
            if (crop.width() < 1f || crop.height() < 1f || cur.width() < 1f) return;
            final float aspect = cur.height() / cur.width();
            if (aspect < crop.height() / crop.width()) {
                final float h = crop.width() * aspect, cy = crop.centerY();
                crop.top = cy - h / 2f;
                crop.bottom = cy + h / 2f;
            } else {
                final float w = crop.height() / aspect, cx = crop.centerX();
                crop.left = cx - w / 2f;
                crop.right = cx + w / 2f;
            }
            final Rect cropI = new Rect();
            crop.round(cropI);
            final Matrix m = new Matrix();
            m.setRectToRect(new RectF(cropI), cur, Matrix.ScaleToFit.FILL);
            final Class<?> sp = surfaceProps.getClass();
            if (sp != propsClass) {
                mSetCrop = Reflect.method(sp, "setWindowCrop", Rect.class);
                mSetMatrix = Reflect.method(sp, "setMatrix", Matrix.class);
                propsClass = sp;
            }
            mSetCrop.invoke(surfaceProps, cropI);
            mSetMatrix.invoke(surfaceProps, m);
        }

        @Override
        public void onUpdate(RectSpringAnimator a, RectF rect, float progress) {
            if (done) return;
            try {
                if (fRecentsController.get(handler) == null) {
                    finish("recents animation gone", false);
                    return;
                }
                // Draw this frame even when the finger is still: Pixel only re-applies on shift/scroll changes.
                mTvsApply.invoke(tvs, params);
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "swipe break frame failed", t);
                finish("frame error", false);
            }
        }

        @Override
        public void onEnd(RectSpringAnimator a, boolean natural) {
            // Settled on the current finger rect; follow() restarts it when the finger moves on.
            if (!done && natural && settlePending) runSettle();
        }

        private void runSettle() {
            main.removeCallbacks(settleTimeout);
            settlePending = false;
            finish("landed", true);
            settling = true;
            try {
                mSettle.invoke(handler);
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "deferred onSettledOnEndTarget failed", t);
            } finally {
                settling = false;
            }
        }

        void finish(String why, boolean settled) {
            if (done) return;
            done = true;
            breaks.remove(this);
            // Released home: the close's floating icon hides the original itself from here on.
            restoreOriginalIcon();
            main.removeCallbacks(settleTimeout);
            animator.stop();
            final ContentEngine content = ContentEngine.get();
            if (content != null && settled) {
                if (springs.isLastTask(handler)) content.settleBehindApp("break back to app " + pkg);
                else content.close("break " + pkg + " settled", scene);
            }
            xp.log(Log.INFO, TAG, "ENGINE SWIPE-BREAK " + pkg + " ends (" + why + ")");
        }
    }
}

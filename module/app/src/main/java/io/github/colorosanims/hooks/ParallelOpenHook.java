package io.github.colorosanims.hooks;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.View;

import java.lang.reflect.Method;

import io.github.colorosanims.engine.AnimEngine;
import io.github.colorosanims.engine.ContentEngine;
import io.github.colorosanims.engine.MotionState;
import io.github.colorosanims.physics.RectSpringAnimator;
import io.github.colorosanims.physics.SpringPreset;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Opening another app while a closing window still flies home — port of ColorOS
 * {@code OplusBaseSwipeUpHandler} task-appeared path → {@code LauncherAnimationRunner.startParallelOpenAnim}.
 *
 * <p>The launch of app B during A's recents transition is merged by Shell into that transition and reported to the
 * launcher as {@code onTasksAppeared}. Pixel treats it as an unexpected task and finishes the recents animation to B
 * at once (B pops up without animation, A vanishes). ColorOS instead shows B's leash above A (alpha 0), disables the
 * recents input consumer and plays the normal open animation for B in parallel while A's close keeps flying. Here
 * B's leash is driven by the ColorOS open spring ({@code o7a}) from the clicked icon, and Pixel's own
 * {@code onTasksAppeared} (which finishes the recents animation to B) runs only when that spring lands; A's
 * deferred finish-to-home is held back meanwhile.</p>
 */
public final class ParallelOpenHook {

    private static final String TAG = "ColorOSAnims";
    private static final String HANDLER = "com.android.quickstep.AbsSwipeUpHandler";
    private static final long CLICK_FRESH_MS = 1500;

    private final XposedModule xp;
    private final ClassLoader cl;
    private final RectFSpringAnimHook springs;

    private String clickPkg;
    private final RectF clickIcon = new RectF();
    private long clickAt;

    public ParallelOpenHook(XposedModule xp, ClassLoader cl, RectFSpringAnimHook springs) {
        this.xp = xp;
        this.cl = cl;
        this.springs = springs;
    }

    public void install() throws Exception {
        // Remember where the launching icon is (ColorOS keeps it in the launch request).
        final Class<?> click = cl.loadClass("com.android.launcher3.touch.ItemClickHandler");
        xp.hook(Reflect.methodByArity(click, "startAppShortcutOrInfoActivity", 3)).intercept(chain -> {
            try {
                noteClick(chain.getArg(0), chain.getArg(1));
            } catch (Throwable t) {
                xp.log(Log.WARN, TAG, "parallel open: click note failed", t);
            }
            return chain.proceed();
        });

        final Class<?> handler = cl.loadClass(HANDLER);
        final Method appeared = Reflect.methodByArity(handler, "onTasksAppeared", 2);
        xp.hook(appeared).intercept(chain -> {
            final Object h = chain.getThisObject();
            try {
                if (maybeStart(h, appeared, new Object[]{chain.getArg(0), chain.getArg(1)})) return null;
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "parallel open failed, Pixel finishes as usual", t);
                springs.setParallelOpen(h, false);
            }
            return chain.proceed();
        });
        // Recents animation done → run the held swipe (see finishForNewGesture).
        for (Method m : handler.getDeclaredMethods()) {
            if (!m.getName().equals("onRecentsAnimationFinished")) continue;
            xp.hook(m).intercept(chain -> {
                final Object r = chain.proceed();
                firePendingReplay(chain.getThisObject(), "recents finished");
                return r;
            });
        }
        springs.setParallelHook(this);
        xp.log(Log.INFO, TAG, "Parallel open (launch while a close flies) hooked");
    }

    private Parallel active;
    private Runnable pendingReplay;
    private Object pendingHandler;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable replayTimeout = () -> firePendingReplay(pendingHandler, "timeout");

    /**
     * A swipe started while a parallel launch plays: finish the recents animation to the launching app now (Pixel's
     * own onTasksAppeared path) and run {@code replay} once it has finished.
     *
     * @return false if no parallel launch is playing (the caller handles the swipe as usual)
     */
    boolean finishForNewGesture(Runnable replay) {
        final Parallel p = active;
        if (p == null || p.finishRequested) return false;
        pendingReplay = replay;
        pendingHandler = p.handler;
        p.finishRecentsNow("new swipe");
        main.postDelayed(replayTimeout, 250);
        return true;
    }

    private void firePendingReplay(Object handler, String why) {
        final Runnable r = pendingReplay;
        if (r == null || (handler != null && handler != pendingHandler)) return;
        pendingReplay = null;
        pendingHandler = null;
        main.removeCallbacks(replayTimeout);
        xp.log(Log.INFO, TAG, "ENGINE held swipe released (" + why + ")");
        main.post(r);
    }

    private void noteClick(Object view, Object itemInfo) throws Exception {
        if (!(view instanceof View)) return;
        final String pkg = IconClickHook.targetPackage(itemInfo);
        if (pkg == null) return;
        final View v = (View) view;
        final Rect bounds = new Rect();
        try {
            Reflect.method(v.getClass(), "getIconBounds", Rect.class).invoke(v, bounds);
        } catch (Throwable t) {
            bounds.set(0, 0, v.getWidth(), v.getHeight());
        }
        final int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        final float sx = v.getScaleX(), sy = v.getScaleY();
        clickIcon.set(loc[0] + bounds.left * sx, loc[1] + bounds.top * sy,
                loc[0] + bounds.right * sx, loc[1] + bounds.bottom * sy);
        clickPkg = pkg;
        clickAt = SystemClock.uptimeMillis();
    }

    private boolean maybeStart(Object h, Method appeared, Object[] args) throws Exception {
        final String closing = springs.flyingHomePackage(h);
        if (closing == null) return false;
        final Object[] targets = (Object[]) args[0];
        if (targets == null) return false;
        Object open = null;
        String pkg = null;
        for (Object t : targets) {
            if (t == null) continue;
            final SurfaceControl leash = leashOf(t);
            final String p = packageOf(t);
            if (leash == null || !leash.isValid() || p == null || p.equals(closing)) continue;
            open = t;
            pkg = p;
            break;
        }
        if (open == null) return false;
        if (!pkg.equals(clickPkg) || SystemClock.uptimeMillis() - clickAt > CLICK_FRESH_MS) {
            xp.log(Log.INFO, TAG, "ENGINE parallel open " + pkg + ": no fresh icon click, Pixel finishes");
            return false;
        }
        new Parallel(h, appeared, args, open, pkg, new RectF(clickIcon)).start();
        return true;
    }

    private static SurfaceControl leashOf(Object target) {
        try {
            return (SurfaceControl) Reflect.field(target.getClass(), "leash").get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Rect rectField(Object target, String name) {
        try {
            return (Rect) Reflect.field(target.getClass(), name).get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String packageOf(Object target) {
        try {
            final Object info = Reflect.field(target.getClass(), "taskInfo").get(target);
            if (info == null) return null;
            final android.content.Intent base = (android.content.Intent) Reflect.field(info.getClass(), "baseIntent").get(info);
            if (base != null && base.getComponent() != null) return base.getComponent().getPackageName();
            final android.content.ComponentName top = (android.content.ComponentName) Reflect.field(info.getClass(), "topActivity").get(info);
            return top != null ? top.getPackageName() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * B's window opening from its icon inside A's recents transition. For ColorOS it is a launch animation like any
     * other, so it is registered in the engine: a new swipe takes it over (SWIPE_BREAK_LAUNCH) instead of the gesture
     * redrawing B from scratch. It keeps drawing B even if the recents animation ends under it (a new swipe makes
     * Pixel finish it) until the next gesture takes it over or it lands.
     */
    private final class Parallel implements RectSpringAnimator.Listener, AnimEngine.Handle {
        final Object handler;
        final Method appeared;
        final Object[] args;
        final Object target;
        final SurfaceControl leash;
        final String pkg;
        final RectF icon;
        final RectF window = new RectF();
        final RectSpringAnimator animator = new RectSpringAnimator(this);
        private Method mCornerRadius;
        private boolean done;
        private boolean takenOver;
        boolean finishRequested;
        private final MotionState last = new MotionState();

        Parallel(Object handler, Method appeared, Object[] args, Object target, String pkg, RectF icon) {
            this.handler = handler;
            this.appeared = appeared;
            this.args = args;
            this.target = target;
            this.leash = leashOf(target);
            this.pkg = pkg;
            this.icon = icon;
            final Rect b = rectField(target, "screenSpaceBounds");
            window.set(b != null && !b.isEmpty() ? b : new Rect(0, 0,
                    android.content.res.Resources.getSystem().getDisplayMetrics().widthPixels,
                    android.content.res.Resources.getSystem().getDisplayMetrics().heightPixels));
        }

        /** Pixel's own onTasksAppeared: finish the recents animation to B (B keeps being drawn by our spring). */
        void finishRecentsNow(String why) {
            if (finishRequested) return;
            finishRequested = true;
            springs.setParallelOpen(handler, false);
            if (!recentsAlive()) return;
            xp.log(Log.INFO, TAG, "ENGINE PARALLEL-OPEN " + pkg + ": recents animation finishes to it (" + why + ")");
            try {
                xp.getInvoker(appeared).setType(XposedInterface.Invoker.Type.ORIGIN).invoke(handler, args);
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "parallel open: finishing recents to " + pkg + " failed", t);
            }
        }

        void start() {
            active = this;
            springs.setParallelOpen(handler, true);
            // ColorOS: show the appeared leash above the closing app, transparent until the spring draws it.
            new SurfaceControl.Transaction().setVisibility(leash, true).setAlpha(leash, 0f)
                    .setLayer(leash, Integer.MAX_VALUE / 2).apply();
            final MotionState s = new MotionState();
            s.rect.set(icon);
            s.trackRatio = Tracking.ratioFor(icon);
            s.alpha = 0f;
            s.iconness = 1f;
            animator.startFollow(s, window, SpringPreset.OPEN);
            final ContentEngine content = ContentEngine.get();
            if (content != null) content.open("parallel launch " + pkg);
            final AnimEngine engine = AnimEngine.get();
            if (engine != null) engine.register(this);
            xp.log(Log.INFO, TAG, "ENGINE PARALLEL-OPEN " + pkg + " from " + icon.toShortString() + " while "
                    + springs.flyingHomePackage(handler) + " flies home");
        }

        @Override
        public void onUpdate(RectSpringAnimator a, RectF r, float progress) {
            if (done || !leash.isValid() || r.width() < 1f || r.height() < 1f) return;
            // Window crop with the current rect's aspect, centered in the window (as the launch does), mapped onto r.
            final float ww = window.width(), wh = window.height();
            final float aspect = r.height() / r.width();
            final RectF crop = new RectF(0, 0, ww, wh);
            if (aspect < wh / ww) {
                final float h = ww * aspect;
                crop.top = (wh - h) / 2f;
                crop.bottom = crop.top + h;
            } else {
                final float w = wh / aspect;
                crop.left = (ww - w) / 2f;
                crop.right = crop.left + w;
            }
            final Rect cropI = new Rect();
            crop.round(cropI);
            final float sx = r.width() / Math.max(1f, cropI.width());
            final float sy = r.height() / Math.max(1f, cropI.height());
            final float iconness = Math.max(0f, Math.min(1f, a.radius.getValue()));
            final float radiusScreen = iconness * Math.min(r.width(), r.height()) / 2f;
            final float alpha = Math.max(0f, Math.min(1f, a.alpha.getValue()));
            final SurfaceControl.Transaction t = new SurfaceControl.Transaction()
                    .setCrop(leash, cropI)
                    .setScale(leash, sx, sy)
                    .setPosition(leash, r.left - cropI.left * sx, r.top - cropI.top * sy)
                    .setAlpha(leash, alpha);
            try {
                if (mCornerRadius == null) {
                    mCornerRadius = SurfaceControl.Transaction.class.getMethod("setCornerRadius", SurfaceControl.class, float.class);
                }
                mCornerRadius.invoke(t, leash, radiusScreen / Math.max(0.001f, sx));
            } catch (Throwable ignored) {
            }
            t.apply();
        }

        @Override
        public void onEnd(RectSpringAnimator a, boolean natural) {
            if (done) return;
            done = true;
            if (active == this) active = null;
            springs.setParallelOpen(handler, false);
            final AnimEngine engine = AnimEngine.get();
            if (takenOver) {
                // A new gesture caught B (SWIPE_BREAK): it draws the window from now on. Only give the alpha back —
                // the gesture's TaskViewSimulator sets geometry, not alpha.
                if (leash.isValid()) new SurfaceControl.Transaction().setAlpha(leash, 1f).apply();
                xp.log(Log.INFO, TAG, "ENGINE PARALLEL-OPEN " + pkg + " taken over by a new gesture");
                return;
            }
            if (engine != null) engine.unregister(this, null, false);
            final ContentEngine content = ContentEngine.get();
            if (content != null) content.settleBehindApp("parallel launch done " + pkg);
            if (finishRequested || !recentsAlive()) {
                xp.log(Log.INFO, TAG, "ENGINE PARALLEL-OPEN " + pkg + " landed (recents animation already finished)");
                return;
            }
            finishRecentsNow("landed");
        }

        private boolean recentsAlive() {
            try {
                return Reflect.field(handler.getClass(), "mRecentsAnimationController").get(handler) != null;
            } catch (Throwable t) {
                return false;
            }
        }

        // ---- AnimEngine.Handle

        @Override public String pkg() { return pkg; }

        @Override public AnimEngine.Kind kind() { return AnimEngine.Kind.OPEN; }

        @Override public boolean isActive() { return !done && animator.isRunning(); }

        @Override public void snapshot(MotionState out) { animator.snapshot(out); }

        @Override
        public void interrupt() {
            takenOver = true;
            animator.stop();
        }

        @Override
        public String describe() {
            return "parallel " + animator.getPreset() + " " + animator.getCurrentRect().toShortString();
        }
    }
}

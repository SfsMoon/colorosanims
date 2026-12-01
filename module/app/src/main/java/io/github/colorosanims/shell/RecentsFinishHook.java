package io.github.colorosanims.shell;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedModule;

/**
 * SystemUI / WM Shell: finishing a recents animation to home after a launch was merged into it.
 *
 * <p>When an app B is launched while the recents animation of a closing app A plays, Shell merges B's OPEN into the
 * recents transition, adds B to {@code mOpeningTasks}, hands its leash to the launcher ({@code onTasksAppeared}) and
 * sets {@code mState} (no longer "home on top"). AOSP then expects the launcher to finish to B. ColorOS treats B as a
 * parallel launch that a new swipe can send home again; with AOSP's {@code RecentsController.finishInner} a
 * finish-to-home in that state only runs {@code cleanUpTasksOnFinish} — nothing reorders home above B, so B (already
 * moved to the top when it was launched) stays on top: the "previous app" pops back.</p>
 *
 * <p>Fix, modelled on Shell's own {@code mOpeningSeparateHome} branch of {@code finishInner}: on a finish-to-home with
 * merged opening tasks, reorder the recents (home) task to the top and hide the merged app surfaces.</p>
 */
public final class RecentsFinishHook {

    private static final String TAG = "ColorOSAnims";
    private static final String CONTROLLER = "com.android.wm.shell.recents.RecentsTransitionHandler$RecentsController";

    private static final ThreadLocal<Boolean> TO_HOME = new ThreadLocal<>();

    private final XposedModule xp;
    private final ClassLoader cl;

    public RecentsFinishHook(XposedModule xp, ClassLoader cl) {
        this.xp = xp;
        this.cl = cl;
    }

    public void install() throws Exception {
        final Class<?> controller = cl.loadClass(CONTROLLER);
        Method finishInner = null, cleanUp = null;
        for (Method m : controller.getDeclaredMethods()) {
            if (m.getName().equals("finishInner") && m.getParameterCount() == 4) finishInner = m;
            if (m.getName().equals("cleanUpTasksOnFinish") && m.getParameterCount() == 3) cleanUp = m;
        }
        if (finishInner == null || cleanUp == null) throw new NoSuchMethodException("RecentsController.finishInner/cleanUpTasksOnFinish");
        final Field fState = field(controller, "mState");
        final Field fOpening = field(controller, "mOpeningTasks");
        final Field fRecentsTask = field(controller, "mRecentsTask");

        xp.hook(finishInner).intercept(chain -> {
            final Object prev = TO_HOME.get();
            TO_HOME.set((Boolean) chain.getArg(0));
            try {
                return chain.proceed();
            } finally {
                TO_HOME.set((Boolean) prev);
            }
        });

        xp.hook(cleanUp).intercept(chain -> {
            final Object r = chain.proceed();
            try {
                if (!Boolean.TRUE.equals(TO_HOME.get())) return r;
                final Object self = chain.getThisObject();
                final List<?> opening = (List<?>) fOpening.get(self);
                final Object homeToken = fRecentsTask.get(self);
                if (!fState.getBoolean(self) || opening == null || opening.isEmpty() || homeToken == null) return r;
                final Object t = chain.getArg(0);
                final Object wct = chain.getArg(1);
                Method reorder = null;
                for (Method m : wct.getClass().getMethods()) {
                    if (m.getName().equals("reorder") && m.getParameterCount() == 2) reorder = m;
                }
                if (reorder == null) return r;
                reorder.invoke(wct, homeToken, true);
                final Method hide = t.getClass().getMethod("hide", android.view.SurfaceControl.class);
                int hidden = 0;
                for (Object ts : opening) {
                    final Object info = field(ts.getClass(), "mTaskInfo").get(ts);
                    final int type = info == null ? 0 : field(info.getClass(), "topActivityType").getInt(info);
                    if (type == 2) continue; // home itself
                    final Object surface = field(ts.getClass(), "mTaskSurface").get(ts);
                    if (surface != null) {
                        hide.invoke(t, surface);
                        hidden++;
                    }
                }
                xp.log(Log.INFO, TAG, "SHELL recents finished to home after a merged launch: home reordered on top, "
                        + hidden + " merged app(s) hidden");
            } catch (Throwable th) {
                xp.log(Log.ERROR, TAG, "SHELL finish-to-home fix failed", th);
            }
            return r;
        });
        xp.log(Log.INFO, TAG, "SHELL recents finish hooked");
    }

    private static Field field(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                final Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(cls.getName() + "#" + name);
    }
}

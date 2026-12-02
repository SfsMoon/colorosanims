package io.github.colorosanims.hooks;

import android.util.Log;

import java.lang.reflect.Method;
import java.util.function.Consumer;

import io.github.colorosanims.config.AnimConfig;
import io.github.libxposed.api.XposedModule;

/**
 * Disables Pixel's quick switch (swiping sideways along the gesture bar to jump to the neighbouring
 * app). It scrolls the whole recents strip with the app window during any gesture, which put a
 * neighbour window next to our close/reverse animations and dragged the window off screen.
 *
 * <ul>
 *   <li>{@code AbsSwipeUpHandler.getRecentsViewDispatcher}: horizontal finger motion no longer reaches
 *       the RecentsView (no strip scroll during the gesture);</li>
 *   <li>{@code AbsSwipeUpHandler.calculateEndTarget*}: a {@code NEW_TASK} result becomes {@code LAST_TASK}.</li>
 * </ul>
 */
public final class QuickSwitchHook {

    private static final String TAG = "ColorOSAnims";
    private static final String HANDLER = "com.android.quickstep.AbsSwipeUpHandler";

    private final XposedModule xp;
    private final ClassLoader cl;

    public QuickSwitchHook(XposedModule xp, ClassLoader cl) {
        this.xp = xp;
        this.cl = cl;
    }

    public void install() throws Exception {
        final Class<?> handler = cl.loadClass(HANDLER);
        final Consumer<Object> noOp = e -> { };

        xp.hook(Reflect.methodByArity(handler, "getRecentsViewDispatcher", 1)).intercept(chain ->
                AnimConfig.get().behavior.quickSwitchDisabled ? noOp : chain.proceed());
        // NOT hooked: linkRecentsViewScroll(). Besides tying the window to the strip scroll it installs the
        // SurfaceTransactionApplier that applies window transforms in sync with the frame; skipping it made the
        // window scale step like 60 fps. With no strip scroll (dispatcher above) the link has nothing to follow.

        final Class<?> endTarget = cl.loadClass("com.android.quickstep.GestureState$GestureEndTarget");
        Object newTask = null, lastTask = null;
        for (Object c : endTarget.getEnumConstants()) {
            final String n = ((Enum<?>) c).name();
            if (n.equals("NEW_TASK")) newTask = c;
            if (n.equals("LAST_TASK")) lastTask = c;
        }
        final Object fNewTask = newTask, fLastTask = lastTask;
        int hooked = 0;
        for (Method m : handler.getDeclaredMethods()) {
            if (!m.getName().startsWith("calculateEndTarget") || m.getReturnType() != endTarget) continue;
            xp.hook(m).intercept(chain -> {
                final Object r = chain.proceed();
                if (r == fNewTask && fLastTask != null && AnimConfig.get().behavior.quickSwitchDisabled) {
                    xp.log(Log.INFO, TAG, "QUICKSWITCH blocked: NEW_TASK -> LAST_TASK");
                    return fLastTask;
                }
                return r;
            });
            hooked++;
        }
        xp.log(Log.INFO, TAG, "Quick switch disabled (" + hooked + " end-target calculators)");
    }
}

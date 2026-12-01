package io.github.colorosanims.hooks;

import android.content.ComponentName;
import android.content.Intent;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * ColorOS {@code ReverseSource.ICON_CLICK}: the launcher looks at an app-icon tap <i>before</i>
 * starting anything. If that app's window is still animating home, the tap turns the animation
 * around instead of launching the activity again.
 *
 * <p>Entry point: {@code com.android.launcher3.touch.ItemClickHandler.startAppShortcutOrInfoActivity
 * (View, ItemInfoWithIcon, Launcher)} — used by workspace, hotseat, folders and all-apps icons.</p>
 */
public final class IconClickHook {

    private static final String TAG = "ColorOSAnims";
    private static final String CLICK_HANDLER = "com.android.launcher3.touch.ItemClickHandler";

    private final XposedModule xp;
    private final ClassLoader cl;
    private final RectFSpringAnimHook springs;

    public IconClickHook(XposedModule xp, ClassLoader cl, RectFSpringAnimHook springs) {
        this.xp = xp;
        this.cl = cl;
        this.springs = springs;
    }

    public void install() throws Exception {
        final Class<?> handler = cl.loadClass(CLICK_HANDLER);
        final Method startApp = Reflect.methodByArity(handler, "startAppShortcutOrInfoActivity", 3);

        xp.hook(startApp).intercept(chain -> {
            try {
                final String pkg = targetPackage(chain.getArg(1));
                if (pkg != null && springs.tryReverseToOpen(pkg)) {
                    return null; // consumed: the running close animation turns back into an open
                }
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "icon click check failed", t);
            }
            return chain.proceed();
        });

        // Small static helpers in this class may be inlined into click paths; keep them interpreted.
        for (Method m : handler.getDeclaredMethods()) {
            try {
                xp.deoptimize(m);
            } catch (Throwable ignored) {
            }
        }
        xp.log(Log.INFO, TAG, "Icon click hooked");
    }

    private static String targetPackage(Object itemInfo) {
        if (itemInfo == null) return null;
        try {
            final Object pkg = Reflect.method(itemInfo.getClass(), "getTargetPackage").invoke(itemInfo);
            if (pkg instanceof String) return (String) pkg;
        } catch (Throwable ignored) {
        }
        try {
            final Intent intent = (Intent) Reflect.method(itemInfo.getClass(), "getIntent").invoke(itemInfo);
            if (intent == null) return null;
            final ComponentName cn = intent.getComponent();
            return cn != null ? cn.getPackageName() : intent.getPackage();
        } catch (Throwable ignored) {
            return null;
        }
    }
}

package io.github.colorosanims.hooks;

import android.content.ComponentName;
import android.content.Intent;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * ColorOS {@code OplusItemClickHandler}: before an app icon click starts anything, it asks the icon
 * whether a swipe-home animation of that app can be reversed ({@code clickForRecentAnimReverse()}).
 * If so the click is consumed — no {@code startActivity}, so the system never relaunches the task
 * without animation and no second launch animation is queued.
 *
 * <p>Pixel entry point: {@code com.android.launcher3.touch.ItemClickHandler
 * .startAppShortcutOrInfoActivity(View, ItemInfoWithIcon, Launcher)} (workspace, hotseat, folders,
 * all apps).</p>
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
                final boolean consumed = springs.onIconClick(pkg);
                xp.log(Log.INFO, TAG, "ENGINE icon click " + pkg + (consumed ? " -> reverse (consumed)" : " -> normal launch")
                        + " by " + RectFSpringAnimHook.who());
                if (consumed) return null;
            } catch (Throwable t) {
                xp.log(Log.ERROR, TAG, "icon click check failed", t);
            }
            return chain.proceed();
        });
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

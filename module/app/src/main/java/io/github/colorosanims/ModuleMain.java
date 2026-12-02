package io.github.colorosanims;

import android.util.Log;


import io.github.colorosanims.engine.AnimEngine;
import io.github.colorosanims.hooks.AlphaHook;
import io.github.colorosanims.hooks.AppLaunchHook;
import io.github.colorosanims.hooks.ContentAnimHook;
import io.github.colorosanims.hooks.IconClickHook;
import io.github.colorosanims.hooks.ParallelOpenHook;
import io.github.colorosanims.hooks.QuickSwitchHook;
import io.github.colorosanims.hooks.RectFSpringAnimHook;
import io.github.colorosanims.hooks.SwipeBreakHook;
import io.github.colorosanims.shell.RecentsFinishHook;
import io.github.libxposed.api.XposedModule;

/** LSPosed entry point (listed in {@code META-INF/xposed/java_init.list}). */
public final class ModuleMain extends XposedModule {

    static final String TAG = "ColorOSAnims";
    static final String PIXEL_LAUNCHER = "com.google.android.apps.nexuslauncher";

    private boolean launcherHooked;
    private boolean systemUiHooked;
    static final String SYSTEMUI = "com.android.systemui";

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (SYSTEMUI.equals(param.getPackageName()) && param.isFirstPackage()) {
            if (systemUiHooked) return;
            systemUiHooked = true;
            log(Log.INFO, TAG, "ColorOSAnims " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + "): SystemUI ready");
            try {
                new RecentsFinishHook(this, param.getClassLoader()).install();
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "SystemUI recents finish hook failed", t);
            }
            return;
        }
        if (!PIXEL_LAUNCHER.equals(param.getPackageName()) || !param.isFirstPackage()) return;
        if (launcherHooked) return;
        launcherHooked = true;

        log(Log.INFO, TAG, "ColorOSAnims " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + "): Pixel Launcher ready, framework " + getFrameworkName() + " "
                + getFrameworkVersion() + " (API " + getApiVersion() + ")");
        final ClassLoader cl = param.getClassLoader();
        AnimEngine.init(this);
        new ConfigStore(this).install();
        try {
            new AlphaHook(this, cl).install();
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Transition alpha hook failed, Pixel alpha curves kept", t);
        }
        try {
            final RectFSpringAnimHook springs = new RectFSpringAnimHook(this, cl);
            springs.install();
            try {
                new IconClickHook(this, cl, springs).install();
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "Icon click hook failed", t);
            }
            try {
                final SwipeBreakHook breaks = new SwipeBreakHook(this, cl, springs);
                breaks.install();
                springs.setBreakHook(breaks);
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "Swipe break hook failed", t);
            }
            try {
                new ParallelOpenHook(this, cl, springs).install();
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "Parallel open hook failed", t);
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "RectFSpringAnim hook failed", t);
        }
        try {
            new AppLaunchHook(this, cl).install();
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "App launch hook failed", t);
        }
        try {
            new QuickSwitchHook(this, cl).install();
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Quick switch hook failed", t);
        }
        try {
            new ContentAnimHook(this, cl).install();
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Launcher content hook failed", t);
        }
    }
}

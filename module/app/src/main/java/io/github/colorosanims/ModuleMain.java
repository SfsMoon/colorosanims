package io.github.colorosanims;

import android.util.Log;


import io.github.colorosanims.hooks.AppLaunchHook;
import io.github.colorosanims.hooks.IconClickHook;
import io.github.colorosanims.hooks.RectFSpringAnimHook;
import io.github.libxposed.api.XposedModule;

/** LSPosed entry point (listed in {@code META-INF/xposed/java_init.list}). */
public final class ModuleMain extends XposedModule {

    static final String TAG = "ColorOSAnims";
    static final String PIXEL_LAUNCHER = "com.google.android.apps.nexuslauncher";

    private boolean launcherHooked;

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!PIXEL_LAUNCHER.equals(param.getPackageName()) || !param.isFirstPackage()) return;
        if (launcherHooked) return;
        launcherHooked = true;

        log(Log.INFO, TAG, "Pixel Launcher ready, framework " + getFrameworkName() + " "
                + getFrameworkVersion() + " (API " + getApiVersion() + ")");
        final ClassLoader cl = param.getClassLoader();
        RectFSpringAnimHook springs = null;
        try {
            springs = new RectFSpringAnimHook(this, cl);
            springs.install();
        } catch (Throwable t) {
            springs = null;
            log(Log.ERROR, TAG, "RectFSpringAnim hook failed", t);
        }
        if (springs != null) {
            try {
                new IconClickHook(this, cl, springs).install();
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "Icon click hook failed", t);
            }
        }
        try {
            new AppLaunchHook(this, cl).install();
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "App launch hook failed", t);
        }
    }
}

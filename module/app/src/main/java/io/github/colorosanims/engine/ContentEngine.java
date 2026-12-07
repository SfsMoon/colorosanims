package io.github.colorosanims.engine;

import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;

import io.github.colorosanims.config.AnimConfig;
import io.github.colorosanims.physics.Spring;
import io.github.colorosanims.physics.SpringPreset;
import io.github.colorosanims.physics.SpringPreset.Channel;
import io.github.libxposed.api.XposedModule;

/**
 * Launcher content (the other icons: Workspace + Hotseat) during app open/close — our own engine,
 * port of ColorOS {@code LauncherContentAnimManager.startLauncherContentAnim} ({@code kn5}).
 *
 * <p>Two retargetable springs — scale and alpha — like the ColorOS {@code AnimationImpl} springs on the
 * launcher views: open → scale 0.9, alpha 0 ({@code o7a.z} 420 / 1.0); close → scale 1, alpha 1
 * ({@code ym9.z} / {@code n7a.z} 300 / 1.0). Retargeting keeps value and velocity, so open, close and
 * reverse flow into each other.</p>
 *
 * <p>Writes: scale with the pivot at the screen center (ColorOS scales the whole DragLayer; Pixel's
 * floating icon lives in the DragLayer, so Workspace and Hotseat are scaled around the same point
 * instead) and alpha through {@link View#setTransitionAlpha} — a separate channel multiplied with the
 * view alpha, so Pixel's own alpha writes cannot fight it.</p>
 */
public final class ContentEngine implements Choreographer.FrameCallback {

    private static final String TAG = "ColorOSAnims";
    private static final long MAX_FRAME_MS = 48;

    private static ContentEngine instance;

    private final XposedModule xp;
    private final Spring scale = new Spring("contentScale", 0.0005f);
    private final Spring alpha = new Spring("contentAlpha", 0.002f);
    /** ColorOS icon blur progress 0..1 (WorkSpaceScrimView.setIconBlur), same spring as scale/alpha (kn5.b → zqb.g). */
    private final Spring blur = new Spring("iconBlur", 0.002f);
    /**
     * Wallpaper zoom 0..1 (Pixel setWallpaperZoomOut). ColorOS sends its wallpaper engine "oplus.wallpaper.animation":
     * app_launch 1.0→1.2 spring 50/1.0, app_exit 1.2→1.0 spring 40/1.0 (OplusDepthController.getAnimationParams).
     */
    private final Spring zoom = new Spring("wallpaperZoom", 0.0005f);
    private boolean zoomOwned;
    private java.lang.reflect.Method mSetZoom;
    /** Icon blur radius at progress 1, px (ColorOS non-Kawase path: 80; Kawase 260 ≈ gaussian 80) — from the config. */
    private float blurMax = 80f;
    private boolean iconBlurOn = true;
    private WeakReference<Object> launcherRef = new WeakReference<>(null);
    private Field fWorkspace, fHotseat;

    private boolean active;      // we own the views' scale / transitionAlpha
    private boolean running;     // frame loop running
    private long lastFrameNanos;

    private ContentEngine(XposedModule xp) {
        this.xp = xp;
        scale.start(1f, 1f, 0f, 0);
        alpha.start(1f, 1f, 0f, 0);
        blur.start(0f, 0f, 0f, 0);
        zoom.start(0f, 0f, 0f, 0);
    }

    public static synchronized ContentEngine init(XposedModule xp) {
        if (instance == null) instance = new ContentEngine(xp);
        return instance;
    }

    public static ContentEngine get() {
        return instance;
    }

    public void setLauncher(Object launcher) {
        launcherRef = new WeakReference<>(launcher);
        try {
            fWorkspace = findField(launcher.getClass(), "mWorkspace");
            fHotseat = findField(launcher.getClass(), "mHotseat");
        } catch (Throwable t) {
            xp.log(Log.ERROR, TAG, "CONTENT launcher fields missing", t);
        }
    }

    /** Workspace and Hotseat (for finding the icon a window flies into). */
    public View[] contentRoots() {
        final Object launcher = launcherRef.get();
        if (launcher == null) return new View[0];
        return new View[]{view(launcher, fHotseat), view(launcher, fWorkspace)};
    }

    /** App opening (or a close reversing to open): content shrinks and fades away. */
    public void open(String why, SpringPreset scene) {
        final AnimConfig cfg = AnimConfig.get();
        if (!cfg.behavior.contentAnim) return;
        if (cfg.behavior.wallpaperZoom) wallpaper(cfg.content.zoomAmount, scene.get(Channel.WALLPAPER_ZOOM), why);
        iconBlurOn = cfg.behavior.iconBlur;
        blurMax = cfg.content.blurMax;
        retarget(cfg.content.hiddenScale, cfg.content.hiddenAlpha, scene, why);
    }

    /**
     * App closing to home: content grows back in. When we were not already animating (content was
     * reset behind the app), start from the hidden state like ColorOS does.
     */
    public void close(String why, SpringPreset scene) {
        final AnimConfig cfg = AnimConfig.get();
        if (!cfg.behavior.contentAnim) return;
        if (!active) {
            scale.start(cfg.content.hiddenScale, cfg.content.hiddenScale, 0f, 0);
            alpha.start(cfg.content.hiddenAlpha, cfg.content.hiddenAlpha, 0f, 0);
            blur.start(1f, 1f, 0f, 0);
        }
        if (cfg.behavior.wallpaperZoom) {
            // the app covered the screen: wallpaper sits at the launch zoom
            if (!zoomOwned) zoom.start(cfg.content.zoomAmount, cfg.content.zoomAmount, 0f, 0);
            wallpaper(0f, scene.get(Channel.WALLPAPER_ZOOM), why);
        }
        iconBlurOn = cfg.behavior.iconBlur;
        blurMax = cfg.content.blurMax;
        retarget(1f, 1f, scene, why);
    }

    /**
     * Pixel takes the launcher content into another state (all apps, overview) while a transition still animates it:
     * hand everything back at once — views, the workspace blur (Pixel re-applies its own) and the wallpaper zoom.
     */
    public void yieldToPixel(String why) {
        if (!active && !zoomOwned) return;
        stopLoop();
        scale.start(1f, 1f, 0f, 0);
        alpha.start(1f, 1f, 0f, 0);
        blur.start(0f, 0f, 0f, 0);
        zoomOwned = false; // Pixel's depth controller drives the wallpaper zoom from here
        apply(true);
        active = false;
        log("yield to Pixel (" + why + ")");
    }

    /** The app now covers the screen: put the content back to normal, invisibly. */
    public void settleBehindApp(String why) {
        if (!active) return;
        stopLoop();
        scale.start(1f, 1f, 0f, 0);
        alpha.start(1f, 1f, 0f, 0);
        blur.start(0f, 0f, 0f, 0);
        final float z = AnimConfig.get().content.zoomAmount;
        zoom.start(z, z, 0f, 0);
        apply(true);
        zoomOwned = false; // app covers the screen; Pixel's depth keeps the wallpaper zoomed behind it
        active = false;
        log("settle behind app (" + why + ")");
    }

    private void retarget(float toScale, float toAlpha, SpringPreset scene, String why) {
        final float s = durationScale();
        config(scale, scene.get(Channel.CONTENT_SCALE), s);
        config(alpha, scene.get(Channel.CONTENT_ALPHA), s);
        config(blur, scene.get(Channel.ICON_BLUR), s);
        final float toBlur = toScale < 1f ? 1f : 0f;
        if (!active) {
            scale.start(scale.getValue(), toScale, scale.getVelocity(), scene.get(Channel.CONTENT_SCALE).delayMs);
            alpha.start(alpha.getValue(), toAlpha, alpha.getVelocity(), scene.get(Channel.CONTENT_ALPHA).delayMs);
            blur.start(blur.getValue(), toBlur, blur.getVelocity(), scene.get(Channel.ICON_BLUR).delayMs);
        } else {
            scale.retarget(toScale);
            alpha.retarget(toAlpha);
            blur.retarget(toBlur);
        }
        active = true;
        log(why + ": scale " + fmt(scale.getValue()) + "→" + toScale + ", alpha " + fmt(alpha.getValue()) + "→" + toAlpha);
        if (s == 0f) {
            scale.finish();
            alpha.finish();
            blur.finish();
            zoom.finish();
            apply(false);
            finishIfAtRest();
            return;
        }
        if (!running) {
            running = true;
            lastFrameNanos = 0;
            voteFrameRate(true);
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) return;
        long dt = lastFrameNanos == 0 ? 0 : (frameTimeNanos - lastFrameNanos) / 1_000_000L;
        lastFrameNanos = frameTimeNanos;
        dt = Math.min(Math.max(dt, 0), MAX_FRAME_MS);
        boolean any = scale.step(dt);
        any |= alpha.step(dt);
        any |= blur.step(dt);
        any |= zoom.step(dt);
        apply(false);
        if (any) {
            Choreographer.getInstance().postFrameCallback(this);
        } else {
            running = false;
            voteFrameRate(false);
            finishIfAtRest();
        }
    }

    private static void config(Spring sp, SpringPreset.ChannelSpec cs, float durationScale) {
        sp.setConfig(durationScale > 0f ? cs.stiffness / (durationScale * durationScale) : cs.stiffness, cs.damping);
        sp.setMinVisibleChange(cs.minVisibleChange);
    }

    private void finishIfAtRest() {
        // Back at normal: hand the views back to Pixel (pivots restored).
        if (scale.getTarget() == 1f && alpha.getTarget() == 1f) {
            apply(true);
            if (zoom.getTarget() == 0f) zoomOwned = false; // wallpaper back at rest: Pixel's depth owns it again
            active = false;
            log("content back to normal");
        }
    }

    private void stopLoop() {
        running = false;
        voteFrameRate(false);
        Choreographer.getInstance().removeFrameCallback(this);
    }

    /**
     * ColorOS gets 120 Hz from its own system during launcher animations (its FrameRateInterceptor is empty,
     * AnimBoostInterceptor only asks the vendor booster). On Pixel the views must vote: without a vote a
     * slowly changing scale lets the display drop to 60 Hz (Android 15+ frame-rate voting).
     */
    private void voteFrameRate(boolean high) {
        final Object launcher = launcherRef.get();
        if (launcher == null) return;
        final float vote = high ? View.REQUESTED_FRAME_RATE_CATEGORY_HIGH : View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT;
        for (View v : new View[]{view(launcher, fWorkspace), view(launcher, fHotseat)}) {
            if (v == null) continue;
            try {
                v.setRequestedFrameRate(vote);
            } catch (Throwable ignored) {
            }
        }
    }

    private void apply(boolean resetPivot) {
        final Object launcher = launcherRef.get();
        if (launcher == null) return;
        final float sc = scale.getValue();
        final float al = Math.max(0f, Math.min(1f, alpha.getValue()));
        final float radius = resetPivot || !iconBlurOn ? 0f : blurRadius(blur.getValue(), blurMax);
        apply(view(launcher, fWorkspace), sc, al, resetPivot, radius);
        apply(view(launcher, fHotseat), sc, al, resetPivot, radius);
        if (resetPivot) restorePixelBlur();
        if (zoomOwned) setZoom(launcher, Math.max(0f, Math.min(1f, zoom.getValue())));
    }

    // ---- workspace RenderEffect ownership
    // Pixel's LauncherDepthController.blurWorkspaceDepthTargets writes the same View.setRenderEffect on Workspace and
    // Hotseat on every depth frame (blur behind all apps / overview, null otherwise). One owner at a time: while the
    // engine runs a transition the icon blur is ours (re-applied after Pixel's write); when it ends Pixel's own state is
    // re-applied instead of clearing it (that cleared the all-apps blur).

    private Object depthController;
    private java.lang.reflect.Method mBlurTargets;
    private boolean restoring;

    /** Called after Pixel's blurWorkspaceDepthTargets. */
    public void onPixelBlurTargets(Object controller) {
        if (depthController != controller) {
            depthController = controller;
            mBlurTargets = null;
        }
        if (!active || restoring) return;
        final Object launcher = launcherRef.get();
        if (launcher == null) return;
        final float radius = !iconBlurOn ? 0f : blurRadius(blur.getValue(), blurMax);
        setBlur(view(launcher, fWorkspace), radius);
        setBlur(view(launcher, fHotseat), radius);
    }

    private void restorePixelBlur() {
        final Object c = depthController;
        if (c == null) return;
        try {
            if (mBlurTargets == null) {
                mBlurTargets = c.getClass().getMethod("blurWorkspaceDepthTargets");
            }
            restoring = true;
            mBlurTargets.invoke(c);
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "CONTENT Pixel workspace blur restore failed", t);
        } finally {
            restoring = false;
        }
    }

    private static void setBlur(View v, float radius) {
        if (v == null) return;
        v.setRenderEffect(radius > 0.5f
                ? android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP)
                : null);
    }

    /** ColorOS WorkSpaceScrimView.setIconBlur: radius = max · p · factor, factor ramps 0.1→0.2→1 over p 0..0.02. */
    private static float blurRadius(float p, float max) {
        p = Math.max(0f, Math.min(1f, p));
        final float factor;
        if (p >= 0.01f && p <= 0.02f) factor = 0.2f + (p - 0.01f) / 0.01f * 0.8f;
        else if (p < 0.01f) factor = 0.1f + p / 0.01f * 0.1f;
        else factor = 1f;
        return Math.min(max, max * p * factor);
    }

    private void wallpaper(float to, SpringPreset.ChannelSpec spring, String why) {
        config(zoom, spring, durationScale());
        if (!zoomOwned) {
            zoom.start(zoom.getValue(), to, zoom.getVelocity(), 0);
            zoomOwned = true;
        } else {
            zoom.retarget(to);
        }
        log("wallpaper zoom → " + to + " (" + why + ")");
    }

    /** True while the module drives the wallpaper zoom (Pixel's depth writes are overridden). */
    public boolean ownsWallpaperZoom() {
        return zoomOwned;
    }

    public float wallpaperZoom() {
        return Math.max(0f, Math.min(1f, zoom.getValue()));
    }

    /** Launcher app transition in progress (scale/alpha/blur owned by the engine). */
    public boolean isActive() {
        return active;
    }

    private void setZoom(Object launcher, float z) {
        try {
            final android.os.IBinder token = ((android.app.Activity) launcher).getWindow().getDecorView().getWindowToken();
            if (token == null) return;
            final Object wm = android.app.WallpaperManager.getInstance((android.content.Context) launcher);
            if (mSetZoom == null) {
                mSetZoom = wm.getClass().getMethod("setWallpaperZoomOut", android.os.IBinder.class, float.class);
            }
            ZOOM_SELF.set(Boolean.TRUE);
            try {
                mSetZoom.invoke(wm, token, z);
            } finally {
                ZOOM_SELF.set(Boolean.FALSE);
            }
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "CONTENT wallpaper zoom failed", t);
            zoomOwned = false;
        }
    }

    /** Set while the engine itself calls setWallpaperZoomOut (the hook lets these through). */
    public static final ThreadLocal<Boolean> ZOOM_SELF = new ThreadLocal<>();

    private static void apply(View v, float sc, float al, boolean resetPivot, float blurRadius) {
        if (v == null) return;
        if (resetPivot) {
            v.resetPivot();
        } else {
            final DisplayMetrics dm = Resources.getSystem().getDisplayMetrics();
            final int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            // location is post-transform; undo our scale around the current pivot to get the layout origin
            final float px = v.getPivotX(), py = v.getPivotY(), cs = v.getScaleX();
            final float left = loc[0] - px * (1f - cs);
            final float top = loc[1] - py * (1f - cs);
            v.setPivotX(dm.widthPixels / 2f - left);
            v.setPivotY(dm.heightPixels / 2f - top);
        }
        v.setScaleX(sc);
        v.setScaleY(sc);
        v.setTransitionAlpha(al);
        // ColorOS icon blur (WorkSpaceScrimView backdrop RenderEffect over the icons); here directly on the content.
        // When handing the views back (resetPivot) Pixel's own effect is re-applied by restorePixelBlur().
        if (!resetPivot) setBlur(v, blurRadius);
        else v.setRenderEffect(null);
    }

    private static View view(Object launcher, Field f) {
        if (f == null) return null;
        try {
            final Object v = f.get(launcher);
            return v instanceof View ? (View) v : null;
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                final Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static float durationScale() {
        try {
            return android.animation.ValueAnimator.getDurationScale();
        } catch (Throwable t) {
            return 1f;
        }
    }

    private static String fmt(float v) {
        return String.format(java.util.Locale.US, "%.2f", v);
    }

    private void log(String msg) {
        xp.log(Log.INFO, TAG, "CONTENT " + msg);
    }
}

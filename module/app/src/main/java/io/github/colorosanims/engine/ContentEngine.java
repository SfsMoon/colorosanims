package io.github.colorosanims.engine;

import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;

import io.github.colorosanims.physics.Spring;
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

    public static final float HIDDEN_SCALE = 0.9f;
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
    /** Icon blur radius at progress 1, px (ColorOS non-Kawase path: 80; Kawase 260 ≈ gaussian 80). */
    private static final float MAX_ICON_BLUR = 80f;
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
    public void open(String why) {
        wallpaper(1f, 50f, why);
        retarget(HIDDEN_SCALE, 0f, 420f, 1.0f, why);
    }

    /**
     * App closing to home: content grows back in. When we were not already animating (content was
     * reset behind the app), start from the hidden state like ColorOS does.
     */
    public void close(String why) {
        if (!active) {
            scale.start(HIDDEN_SCALE, HIDDEN_SCALE, 0f, 0);
            alpha.start(0f, 0f, 0f, 0);
            blur.start(1f, 1f, 0f, 0);
        }
        if (!zoomOwned) zoom.start(1f, 1f, 0f, 0); // the app covered the screen: wallpaper sits at the launch zoom
        wallpaper(0f, 40f, why);
        retarget(1f, 1f, 300f, 1.0f, why);
    }

    /** The app now covers the screen: put the content back to normal, invisibly. */
    public void settleBehindApp(String why) {
        if (!active) return;
        stopLoop();
        scale.start(1f, 1f, 0f, 0);
        alpha.start(1f, 1f, 0f, 0);
        blur.start(0f, 0f, 0f, 0);
        zoom.start(1f, 1f, 0f, 0);
        apply(true);
        zoomOwned = false; // app covers the screen; Pixel's depth keeps the wallpaper zoomed behind it
        active = false;
        log("settle behind app (" + why + ")");
    }

    private void retarget(float toScale, float toAlpha, float stiffness, float damping, String why) {
        final float s = durationScale();
        final float k = s > 0f ? stiffness / (s * s) : stiffness;
        scale.setConfig(k, damping);
        alpha.setConfig(k, damping);
        blur.setConfig(k, damping);
        final float toBlur = toScale < 1f ? 1f : 0f;
        if (!active) {
            scale.start(scale.getValue(), toScale, scale.getVelocity(), 0);
            alpha.start(alpha.getValue(), toAlpha, alpha.getVelocity(), 0);
            blur.start(blur.getValue(), toBlur, blur.getVelocity(), 0);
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
        final float radius = resetPivot ? 0f : blurRadius(blur.getValue());
        apply(view(launcher, fWorkspace), sc, al, resetPivot, radius);
        apply(view(launcher, fHotseat), sc, al, resetPivot, radius);
        if (zoomOwned) setZoom(launcher, Math.max(0f, Math.min(1f, zoom.getValue())));
    }

    /** ColorOS WorkSpaceScrimView.setIconBlur: radius = max · p · factor, factor ramps 0.1→0.2→1 over p 0..0.02. */
    private static float blurRadius(float p) {
        p = Math.max(0f, Math.min(1f, p));
        final float factor;
        if (p >= 0.01f && p <= 0.02f) factor = 0.2f + (p - 0.01f) / 0.01f * 0.8f;
        else if (p < 0.01f) factor = 0.1f + p / 0.01f * 0.1f;
        else factor = 1f;
        return Math.min(MAX_ICON_BLUR, MAX_ICON_BLUR * p * factor);
    }

    private void wallpaper(float to, float stiffness, String why) {
        final float s = durationScale();
        zoom.setConfig(s > 0f ? stiffness / (s * s) : stiffness, 1.0f);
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
        v.setRenderEffect(blurRadius > 0.5f
                ? android.graphics.RenderEffect.createBlurEffect(blurRadius, blurRadius, android.graphics.Shader.TileMode.CLAMP)
                : null);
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

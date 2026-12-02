package io.github.colorosanims.engine;

import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedModule;

/**
 * Port of the ColorOS launcher animation engine's interruption core
 * ({@code LauncherAnimEngine} + {@code AnimationRegistry} + {@code reverseAnimation}).
 *
 * <p>Every app open/close registers here with its package and a live spring state. A new animation
 * for the same app never starts from scratch while the opposite one is still on screen: it
 * <b>takes over</b> — the running animation is interrupted and its rect and per-channel velocities
 * become the new animation's initial conditions (ColorOS "break param" / {@code REMOTE_MERGE} /
 * {@code SWIPE_BREAK_LAUNCH}). If Pixel already killed the old animation itself (it finishes
 * transitions early or on merge requests), the last snapshot is used for a short grace period.</p>
 *
 * <p>Main-thread only (launcher UI thread), like the original.</p>
 */
public final class AnimEngine {

    public enum Kind { OPEN, CLOSE }

    /** A running animation that can be interrupted and inherited from. */
    public interface Handle {
        String pkg();

        Kind kind();

        boolean isActive();

        /** Fills the current state. */
        void snapshot(MotionState out);

        /** Stop driving the window and clean up as if the animation ended where it is now. */
        void interrupt();

        String describe();
    }

    private static final String TAG = "ColorOSAnims";
    /** How long a dead animation's last state stays inheritable. */
    private static final long GRACE_MS = 160;

    private static AnimEngine instance;

    private final XposedModule xp;
    private final List<Handle> running = new ArrayList<>();
    private final Map<Handle, Long> registeredAt = new java.util.IdentityHashMap<>();
    /** An inactive handle older than this is considered dead. */
    private static final long STALE_HANDLE_MS = 2000;
    private final Map<String, MotionState> recentOpen = new HashMap<>();
    private final Map<String, MotionState> recentClose = new HashMap<>();
    private int seq;

    private AnimEngine(XposedModule xp) {
        this.xp = xp;
    }

    public static synchronized AnimEngine init(XposedModule xp) {
        if (instance == null) instance = new AnimEngine(xp);
        return instance;
    }

    public static AnimEngine get() {
        return instance;
    }

    public synchronized int register(Handle h) {
        // Handles whose animation died without telling us (e.g. an animator cancelled before it started) are dropped
        // once they are old and inactive, so they are not "displaced" in bulk later.
        final long now = SystemClock.uptimeMillis();
        for (Handle o : new ArrayList<>(running)) {
            final Long at = registeredAt.get(o);
            if (!o.isActive() && (at == null || now - at > STALE_HANDLE_MS)) {
                running.remove(o);
                registeredAt.remove(o);
            }
        }
        registeredAt.put(h, now);
        running.add(h);
        final int id = ++seq;
        log("register #" + id + " " + h.kind() + " " + h.pkg() + " " + h.describe() + " (running=" + running.size() + ")");
        return id;
    }

    /**
     * @param last         state at the moment it stopped
     * @param interrupted  {@code true} if it did not reach its target (killed by Pixel / Shell / us)
     */
    public synchronized void unregister(Handle h, MotionState last, boolean interrupted) {
        running.remove(h);
        registeredAt.remove(h);
        if (interrupted && last != null && h.pkg() != null) {
            final MotionState copy = new MotionState();
            copy.copyFrom(last);
            copy.uptimeMs = SystemClock.uptimeMillis();
            (h.kind() == Kind.OPEN ? recentOpen : recentClose).put(h.pkg(), copy);
        }
        log("unregister " + h.kind() + " " + h.pkg() + (interrupted ? " INTERRUPTED at " + last : " finished")
                + " (running=" + running.size() + ")");
    }

    /**
     * Called by a new animation of kind {@code starting} for {@code pkg}. Interrupts a running
     * animation of the opposite kind for the same app and returns its state, or returns a fresh
     * snapshot of one that died within the grace period, or {@code null}.
     */
    public synchronized MotionState takeOver(String pkg, Kind starting) {
        if (pkg == null) return null;
        final Kind opposite = starting == Kind.OPEN ? Kind.CLOSE : Kind.OPEN;
        for (Handle h : new ArrayList<>(running)) {
            if (h.kind() != opposite || !pkg.equals(h.pkg()) || !h.isActive()) continue;
            final MotionState s = new MotionState();
            h.snapshot(s);
            s.uptimeMs = SystemClock.uptimeMillis();
            log("HANDOFF live " + opposite + " -> " + starting + " " + pkg + " from " + s);
            h.interrupt();
            running.remove(h);
            registeredAt.remove(h);
            return s;
        }
        final Map<String, MotionState> recent = opposite == Kind.OPEN ? recentOpen : recentClose;
        final MotionState s = recent.remove(pkg);
        if (s != null) {
            final long age = SystemClock.uptimeMillis() - s.uptimeMs;
            if (age <= GRACE_MS) {
                log("HANDOFF recent " + opposite + " -> " + starting + " " + pkg + " age=" + age + "ms from " + s);
                return s;
            }
            log("no handoff for " + pkg + ": last " + opposite + " died " + age + "ms ago");
        } else {
            log("no handoff for " + starting + " " + pkg + " (nothing running)");
        }
        return null;
    }

    /**
     * ColorOS keeps one animation per task: a new one for {@code pkg} displaces every running one
     * ({@code ClientAnimationRecord} prior-client handling). Used when the new animation does not
     * inherit state (a fresh swipe starts from the finger).
     */
    public synchronized void interruptAll(String pkg, Handle except) {
        if (pkg == null) return;
        for (Handle h : new ArrayList<>(running)) {
            if (h == except || !pkg.equals(h.pkg())) continue;
            log("DISPLACE " + h.kind() + " " + pkg + " " + h.describe() + " by a new animation");
            running.remove(h);
            registeredAt.remove(h);
            h.interrupt();
        }
    }

    private void log(String msg) {
        xp.log(Log.INFO, TAG, "ENGINE " + msg);
    }
}

package io.github.colorosanims.hooks;

import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Intent;

import java.lang.reflect.Field;

/** Reads {@code android.view.RemoteAnimationTarget} (hidden class) reflectively. */
final class Targets {

    static final int MODE_OPENING = 0;
    static final int MODE_CLOSING = 1;

    private Targets() {}

    /** Package of the first app target with the given mode, or {@code null}. */
    static String packageOf(Object[] targets, int mode) {
        if (targets == null) return null;
        for (Object t : targets) {
            if (t == null) continue;
            try {
                final Field fMode = t.getClass().getField("mode");
                if (fMode.getInt(t) != mode) continue;
                final Object info = t.getClass().getField("taskInfo").get(t);
                if (!(info instanceof TaskInfo)) continue;
                final TaskInfo ti = (TaskInfo) info;
                ComponentName cn = ti.topActivity != null ? ti.topActivity : ti.baseActivity;
                if (cn == null) {
                    final Intent base = ti.baseIntent;
                    cn = base != null ? base.getComponent() : null;
                }
                if (cn != null) return cn.getPackageName();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}

package io.github.colorosanims;

import android.content.SharedPreferences;
import android.util.Log;

import io.github.colorosanims.config.AnimConfig;
import io.github.colorosanims.config.Defaults;
import io.github.libxposed.api.XposedModule;

/**
 * Hooked-process side of the config: reads the editor's JSON from LSPosed remote preferences and swaps
 * {@link AnimConfig#get()} whenever the editor writes it. No restart needed; running animations keep the springs they
 * started with.
 */
public final class ConfigStore {

    /** Last load result, repeated in the "launcher attached" line (onPackageReady logs often miss logcat). */
    private static volatile String status = "not loaded";

    public static String status() {
        return status;
    }

    /** Remote preferences group and key the editor writes. */
    static final String GROUP = "anim";
    static final String KEY_JSON = "config";

    private static final String TAG = "ColorOSAnims";

    private final XposedModule xp;
    private SharedPreferences prefs;
    /** Strong reference: SharedPreferences keeps listeners weakly. */
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> {
        if (key == null || KEY_JSON.equals(key)) load("changed");
    };

    ConfigStore(XposedModule xp) {
        this.xp = xp;
    }

    void install() {
        try {
            prefs = xp.getRemotePreferences(GROUP);
            prefs.registerOnSharedPreferenceChangeListener(listener);
        } catch (Throwable t) {
            xp.log(Log.WARN, TAG, "CONFIG remote preferences unavailable (" + t + "), built-in ColorOS profile", t);
            prefs = null;
        }
        load("start");
    }

    private void load(String why) {
        final String json = prefs != null ? prefs.getString(KEY_JSON, null) : null;
        if (json == null || json.isEmpty()) {
            AnimConfig.set(Defaults.colorOs());
            status = "built-in " + Defaults.COLOROS + (prefs == null ? " (no remote preferences)" : "");
            xp.log(Log.INFO, TAG, "CONFIG " + why + ": " + status);
            return;
        }
        try {
            final String profile = new org.json.JSONObject(json).optString("profile", Defaults.COLOROS);
            final AnimConfig c = AnimConfig.fromJson(json, Defaults.byProfile(profile));
            AnimConfig.set(c);
            status = "profile " + c.profile + ", speed " + c.tuning.speed + ", bounce " + c.tuning.bounce;
            xp.log(Log.INFO, TAG, "CONFIG " + why + ": " + status);
        } catch (Throwable t) {
            status = "broken config (" + t.getClass().getSimpleName() + "), kept " + AnimConfig.get().profile;
            xp.log(Log.ERROR, TAG, "CONFIG " + why + ": broken config, keeping the previous one", t);
        }
    }
}

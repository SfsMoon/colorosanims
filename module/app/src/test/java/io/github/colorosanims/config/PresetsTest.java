package io.github.colorosanims.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import io.github.colorosanims.config.AnimConfig.Scene;
import io.github.colorosanims.physics.SpringPreset.Channel;

public class PresetsTest {

    @Test
    public void everyBuiltInResolvesAndRoundTrips() throws Exception {
        for (Presets.Info i : Presets.builtIns()) {
            final AnimConfig c = Presets.byName(i.name);
            assertNotNull(i.name, c);
            assertEquals(i.name, c.profile);
            // the hook parses with Defaults.byProfile(profile) as base: must give the same config back
            final AnimConfig back = AnimConfig.fromJson(c.toJson().toString(), Defaults.byProfile(c.profile));
            assertEquals(i.name, c.toJson().toString(), back.toJson().toString());
        }
        assertNull(Presets.byName("nope"));
        assertEquals(Defaults.COLOROS, Defaults.byProfile("nope").profile);
    }

    @Test
    public void presetsDifferFromColorOs() {
        final String base = Defaults.colorOs().withProfile("x").toJson().toString();
        for (Presets.Info i : Presets.builtIns()) {
            if (i.name.equals(Defaults.COLOROS)) continue;
            assertNotEquals(i.name, base, Presets.byName(i.name).withProfile("x").toJson().toString());
        }
    }

    @Test
    public void bouncyIsUnderDamped() {
        assertEquals(0.62f, Presets.byName(Presets.BOUNCY).scene(Scene.SWIPE_HOME).get(Channel.WIDTH).damping, 1e-5f);
        assertEquals(450f, Presets.byName(Presets.SNAPPY).scene(Scene.SWIPE_HOME).get(Channel.WIDTH).stiffness, 1e-3f);
    }
}

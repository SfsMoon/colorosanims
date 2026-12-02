package io.github.colorosanims.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;

import io.github.colorosanims.config.AnimConfig.Scene;
import io.github.colorosanims.physics.SpringPreset;
import io.github.colorosanims.physics.SpringPreset.Channel;
import io.github.colorosanims.physics.SpringPreset.ChannelSpec;

public class AnimConfigTest {

    private static final float E = 1e-5f;

    private static void assertSpec(ChannelSpec cs, float k, float z, long delay) {
        assertEquals(k, cs.stiffness, E);
        assertEquals(z, cs.damping, E);
        assertEquals(delay, cs.delayMs);
    }

    /** Level 0 must equal the presets shipped before the engine became configurable (0.11.1). */
    @Test
    public void colorOsDefaultsMatchPreviousPresets() {
        final AnimConfig c = Defaults.colorOs();
        final SpringPreset open = c.scene(Scene.OPEN);
        assertSpec(open.get(Channel.CENTER_X), 420, 1.04f, 0);
        assertSpec(open.get(Channel.RATIO), 420, 1.04f, 0);
        assertSpec(open.get(Channel.RADIUS), 400, 1.0f, 0);
        assertSpec(open.get(Channel.ALPHA), 2000, 1.0f, 20);
        assertSpec(open.get(Channel.ROTATE), 550, 1.0f, 0);
        assertSpec(open.get(Channel.CONTENT_SCALE), 420, 1.0f, 0);
        assertSpec(open.get(Channel.WALLPAPER_ZOOM), 50, 1.0f, 0);
        assertEquals(0.2f, open.windowAlpha[0], E);
        assertEquals(0.5f, open.windowAlpha[1], E);

        final SpringPreset home = c.scene(Scene.SWIPE_HOME);
        assertSpec(home.get(Channel.CENTER_X), 200, 0.82f, 0);
        assertSpec(home.get(Channel.Y), 200, 0.80f, 0);
        assertSpec(home.get(Channel.WIDTH), 200, 0.82f, 0);
        assertSpec(home.get(Channel.ALPHA), 1000, 1.0f, 20);
        assertSpec(home.get(Channel.CONTENT_ALPHA), 300, 1.0f, 0);
        assertSpec(home.get(Channel.WALLPAPER_ZOOM), 40, 1.0f, 0);
        assertEquals(0.3f, home.windowAlpha[0], E);

        final SpringPreset back = c.scene(Scene.REMOTE_CLOSE);
        assertSpec(back.get(Channel.CENTER_X), 250, 0.84f, 0);
        assertSpec(back.get(Channel.ALPHA), 3000, 1.0f, 110);
        assertEquals(0.1f, back.windowAlpha[0], E);

        final SpringPreset brk = c.scene(Scene.SWIPE_BREAK);
        assertSpec(brk.get(Channel.WIDTH), 400, 1.0f, 0);
        assertSpec(brk.get(Channel.ALPHA), 400, 1.0f, 0);
        assertEquals(SpringPreset.WindowAlphaMode.OPAQUE, brk.windowAlphaMode);

        assertEquals(0.05f, open.get(Channel.ALPHA).minVisibleChange, E);
        assertEquals(0.1f, open.get(Channel.CENTER_X).minVisibleChange, E);
        assertEquals(0.9f, c.content.hiddenScale, E);
        assertEquals(80f, c.content.blurMax, E);
        assertEquals(10f, c.fling.maxWidthV, E);
    }

    @Test
    public void gentleProfileIsLevelOne() {
        final AnimConfig c = Defaults.colorOsGentle();
        assertSpec(c.scene(Scene.SWIPE_HOME).get(Channel.CENTER_X), 120, 0.82f, 0);
        assertSpec(c.scene(Scene.SWIPE_HOME).get(Channel.Y), 110, 0.80f, 0);
        assertSpec(c.scene(Scene.SWIPE_HOME).get(Channel.ALPHA), 3000, 1.0f, 140);
        assertSpec(c.scene(Scene.REMOTE_CLOSE).get(Channel.WIDTH), 160, 0.84f, 0);
        assertSpec(c.scene(Scene.OPEN).get(Channel.WIDTH), 420, 1.12f, 0);
    }

    @Test
    public void jsonRoundTripKeepsEverything() throws Exception {
        final AnimConfig a = Defaults.colorOs();
        final AnimConfig b = AnimConfig.fromJson(a.toJson().toString(), Defaults.colorOsGentle());
        assertEquals(a.toJson().toString(), b.toJson().toString());
    }

    @Test
    public void partialJsonOverlaysBase() throws Exception {
        final AnimConfig c = AnimConfig.fromJson(
                "{\"scenes\":{\"swipeHome\":{\"channels\":{\"width\":{\"k\":321,\"z\":0.5}},"
                        + "\"iconAlpha\":\"follow_window\",\"windowAlpha\":{\"mode\":\"channel\"}}},"
                        + "\"behavior\":{\"swipeBreak\":false}}", Defaults.colorOs());
        final SpringPreset home = c.scene(Scene.SWIPE_HOME);
        assertSpec(home.get(Channel.WIDTH), 321, 0.5f, 0);
        assertSpec(home.get(Channel.CENTER_X), 200, 0.82f, 0);
        assertEquals(SpringPreset.IconAlphaMode.FOLLOW_WINDOW, home.iconAlphaMode);
        assertEquals(SpringPreset.WindowAlphaMode.CHANNEL, home.windowAlphaMode);
        assertFalse(c.behavior.swipeBreak);
        assertSame(Defaults.colorOs().behavior.reverseOnTap, c.behavior.reverseOnTap);
    }

    @Test
    public void wildValuesAreClamped() throws Exception {
        final AnimConfig c = AnimConfig.fromJson(
                "{\"tuning\":{\"speed\":100,\"bounce\":-9},"
                        + "\"scenes\":{\"open\":{\"channels\":{\"x\":{},\"width\":{\"k\":-5,\"z\":99,\"delay\":99999}},"
                        + "\"windowAlpha\":{\"lo\":0.8,\"hi\":0.2}}},\"content\":{\"hiddenScale\":0}}", Defaults.colorOs());
        assertEquals(4f, c.tuning.speed, E);
        assertEquals(-1f, c.tuning.bounce, E);
        final ChannelSpec w = c.baseScene(Scene.OPEN).get(Channel.WIDTH);
        assertEquals(1f, w.stiffness, E);
        assertEquals(3f, w.damping, E);
        assertEquals(2000L, w.delayMs);
        final float[] win = c.baseScene(Scene.OPEN).windowAlpha;
        assertEquals(0.8f, win[0], E);
        assertEquals(0.81f, win[1], E);
        assertEquals(0.5f, c.content.hiddenScale, E);
    }

    @Test
    public void macrosScaleSpeedAndBounce() throws Exception {
        final AnimConfig c = AnimConfig.fromJson("{\"tuning\":{\"speed\":2,\"bounce\":1}}", Defaults.colorOs());
        final SpringPreset home = c.scene(Scene.SWIPE_HOME);
        assertSpec(home.get(Channel.WIDTH), 800, 0.82f * 0.65f, 0);
        assertSpec(home.get(Channel.ALPHA), 4000, 1.0f, 10); // not a position channel: damping kept
        assertEquals(200f, c.baseScene(Scene.SWIPE_HOME).get(Channel.WIDTH).stiffness, E);
    }

    @Test
    public void brokenSceneFallsBack() throws Exception {
        final AnimConfig c = AnimConfig.fromJson("{\"scenes\":{\"open\":5}}", Defaults.colorOs());
        assertEquals(420f, c.scene(Scene.OPEN).get(Channel.WIDTH).stiffness, E);
        assertNull(c.scene(Scene.SWIPE_BREAK).windowAlpha);
    }
}

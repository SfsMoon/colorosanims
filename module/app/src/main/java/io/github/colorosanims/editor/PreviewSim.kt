package io.github.colorosanims.editor

import android.graphics.PointF
import android.graphics.RectF
import io.github.colorosanims.config.AnimConfig
import io.github.colorosanims.config.AnimConfig.Scene
import io.github.colorosanims.engine.MotionState
import io.github.colorosanims.physics.FlingVelocity
import io.github.colorosanims.physics.RectSpringModel
import io.github.colorosanims.physics.Spring
import io.github.colorosanims.physics.SpringPreset
import io.github.colorosanims.physics.SpringPreset.Channel
import io.github.colorosanims.physics.WindowAlpha

/** One drawn preview frame, in virtual screen px (SCREEN_W × SCREEN_H). */
class PreviewFrame {
    val window = RectF()
    var windowAlpha = 1f
    var iconAlpha = 1f
    /** 0 = window corners, 1 = icon corners */
    var iconness = 0f
    var contentScale = 1f
    var contentAlpha = 1f
    var blur = 0f
    var zoom = 0f
}

/**
 * Plays one scene with the engine's own physics ([RectSpringModel], [Spring], [WindowAlpha], [FlingVelocity]),
 * evaluated by time so two configs can be compared frame by frame.
 */
class PreviewSim(private val cfg: AnimConfig, private val scene: Scene) {

    companion object {
        const val SCREEN_W = 1344f
        const val SCREEN_H = 2992f
        /** A hotseat icon, as on the device (logs). */
        val ICON = RectF(68f, 2382f, 325f, 2639f)
        val FULL = RectF(0f, 0f, SCREEN_W, SCREEN_H)
        /** Window where a swipe-home finger lets go. */
        private val RELEASE = RectF(150f, 520f, 1194f, 2830f)
        /** Mid-flight window a reverse or a swipe break starts from. */
        private val MID = RectF(330f, 1500f, 1014f, 2700f)
        /** Where a finger holds a caught window. */
        private val FINGER = RectF(180f, 420f, 1164f, 2610f)
    }

    private val preset: SpringPreset = cfg.scene(scene)
    /** Scene whose alpha window the frame uses (a reverse keeps the swipe-home close's). */
    private val alphaPreset: SpringPreset =
        if (scene == Scene.REVERSE) cfg.scene(Scene.SWIPE_HOME) else preset
    private val opening = scene == Scene.OPEN || scene == Scene.PARALLEL_OPEN
    private val model: RectSpringModel
    private val start: RectF
    private val target: RectF
    private val f = RectSpringModel.Frame()
    /** Content goes from → to (hidden → shown on a close, shown → hidden on an open). */
    private val contentFrom: Float
    private val contentTo: Float

    init {
        val track = 0.5f
        when (scene) {
            Scene.OPEN, Scene.PARALLEL_OPEN -> {
                start = ICON; target = FULL
                model = RectSpringModel(ICON, FULL, preset, trackFor(ICON), 0f, 1f)
                contentFrom = 0f; contentTo = 1f
            }
            Scene.SWIPE_HOME -> {
                start = RELEASE; target = ICON
                val s = MotionState().apply {
                    rect.set(RELEASE); trackRatio = trackFor(ICON); alpha = 1f; this.preset = this@PreviewSim.preset
                }
                FlingVelocity.apply(PointF(0.6f, -6.5f), s.rect, ICON, SCREEN_H.toInt(), cfg.fling, s)
                model = RectSpringModel(s, ICON, preset, 0f)
                contentFrom = 1f; contentTo = 0f
            }
            Scene.REMOTE_CLOSE -> {
                start = FULL; target = ICON
                model = RectSpringModel(FULL, ICON, preset, trackFor(ICON), 1f, 0f)
                contentFrom = 1f; contentTo = 0f
            }
            Scene.REVERSE -> {
                // a close flying down to the icon turns back into the window, velocity kept
                start = MID; target = FULL
                val s = MotionState().apply {
                    rect.set(MID); trackRatio = trackFor(ICON); alpha = 1f; iconness = 0.4f
                    vY = 2600f; vWidth = -2400f; vCenterX = -900f
                }
                model = RectSpringModel(s, FULL, preset, 1f)
                contentFrom = 0.4f; contentTo = 1f
            }
            Scene.SWIPE_BREAK -> {
                // an opening window caught by a swipe, chasing the finger
                start = MID; target = FINGER
                val s = MotionState().apply {
                    rect.set(MID); trackRatio = track; alpha = 1f; iconness = 0.3f
                    vY = -3000f; vWidth = 3200f
                }
                model = RectSpringModel(s, FINGER, preset, 1f)
                contentFrom = 0.8f; contentTo = 1f
            }
        }
    }

    val durationMs: Long = maxOf(model.settleTimeMs(), contentSettle())

    fun frame(tMs: Long, out: PreviewFrame) {
        model.evaluate(tMs, f)
        out.window.set(f.rect)
        val w = f.rect.width()
        // window alpha exactly as the hooks compute it
        val p = when (scene) {
            Scene.REVERSE -> WindowAlpha.progress(w, FULL.width(), ICON.width())
            else -> WindowAlpha.progress(w, start.width(), target.width())
        }
        out.windowAlpha = WindowAlpha.window(alphaPreset, p, f.alpha)
        out.iconAlpha = WindowAlpha.icon(alphaPreset, opening, false, out.windowAlpha)
        out.iconness = when (scene) {
            Scene.OPEN, Scene.PARALLEL_OPEN -> 1f - f.radiusProgress
            Scene.SWIPE_HOME, Scene.REMOTE_CLOSE -> f.radiusProgress
            Scene.REVERSE -> 0.4f * (1f - f.radiusProgress)
            Scene.SWIPE_BREAK -> 0.3f * (1f - f.radiusProgress)
        }.coerceIn(0f, 1f)
        // launcher content: 1 = normal, 0 = hidden (scaled down, faded, blurred)
        val sc = spring(Channel.CONTENT_SCALE, tMs)
        val al = spring(Channel.CONTENT_ALPHA, tMs)
        val bl = spring(Channel.ICON_BLUR, tMs)
        val zo = spring(Channel.WALLPAPER_ZOOM, tMs)
        val hiddenScale = cfg.content.hiddenScale
        out.contentScale = if (cfg.behavior.contentAnim) hiddenScale + (1f - hiddenScale) * sc else 1f
        out.contentAlpha = if (cfg.behavior.contentAnim)
            (cfg.content.hiddenAlpha + (1f - cfg.content.hiddenAlpha) * al).coerceIn(0f, 1f) else 1f
        out.blur = if (cfg.behavior.contentAnim && cfg.behavior.iconBlur) (1f - bl).coerceIn(0f, 1f) * cfg.content.blurMax else 0f
        out.zoom = if (cfg.behavior.wallpaperZoom) (1f - zo).coerceIn(0f, 1f) * cfg.content.zoomAmount else 0f
    }

    /** 1 = content shown, 0 = hidden, by the scene's channel spring. */
    private fun spring(c: Channel, tMs: Long): Float {
        val cs = preset.get(c)
        val s = Spring(c.key, cs.minVisibleChange)
        s.setConfig(cs.stiffness, cs.damping)
        s.start(contentFrom, contentTo, 0f, cs.delayMs)
        if (tMs > 0) s.step(tMs)
        return s.value
    }

    private fun contentSettle(): Long {
        var max = 0L
        for (c in arrayOf(Channel.CONTENT_SCALE, Channel.CONTENT_ALPHA, Channel.ICON_BLUR, Channel.WALLPAPER_ZOOM)) {
            val cs = preset.get(c)
            val s = Spring(c.key, cs.minVisibleChange)
            s.setConfig(cs.stiffness, cs.damping)
            s.start(contentFrom, contentTo, 0f, cs.delayMs)
            var t = 0L
            while (s.step(8) && t < 3000) t += 8
            max = maxOf(max, t)
        }
        return max
    }

    /** ColorOS nf8.g on the virtual screen (first page top ≈ 10 %, hotseat bottom ≈ 92 % − 200 px). */
    private fun trackFor(icon: RectF): Float {
        val top = SCREEN_H * 0.10f
        val bottom = SCREEN_H * 0.92f - 200f
        return ((icon.top - top) / (bottom - top) * 0.5f).coerceIn(0f, 0.5f)
    }
}

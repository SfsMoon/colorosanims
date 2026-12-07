package io.github.colorosanims.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.colorosanims.config.AnimConfig
import io.github.colorosanims.config.AnimConfig.Scene

/**
 * Side-by-side comparison: the built-in ColorOS profile vs the edited config, same scene, same clock. Loops with a
 * short pause so the end of the motion (bounce, settle) stays visible.
 */
@Composable
fun ComparePreview(reference: AnimConfig, edited: AnimConfig, scene: Scene, modifier: Modifier = Modifier,
                   referenceLabel: String = "ColorOS") {
    val a = remember(reference, scene) { PreviewSim(reference, scene) }
    val b = remember(edited, scene) { PreviewSim(edited, scene) }
    val cycle = maxOf(a.durationMs, b.durationMs) + 700L
    val clock = remember { mutableLongStateOf(0L) }
    LaunchedEffect(a, b, cycle) {
        val start = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            clock.longValue = ((now - start) / 1_000_000L) % cycle
        }
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Phone(a, clock, referenceLabel, Modifier.weight(1f))
        Phone(b, clock, "Твой", Modifier.weight(1f))
    }
}

@Composable
private fun Phone(sim: PreviewSim, clock: LongState, label: String, modifier: Modifier) {
    // A fresh frame object per clock tick, read inside the draw / layer lambdas: those phases re-run on every tick
    // without recomposing (and without relying on lambda identity, which strong skipping memoizes).
    val frame = remember(sim) {
        derivedStateOf { PreviewFrame().also { sim.frame(clock.longValue.coerceAtMost(sim.durationMs), it) } }
    }
    val accent = MaterialTheme.colorScheme.primary
    val windowColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val bar = MaterialTheme.colorScheme.primaryContainer
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(PreviewSim.SCREEN_W / PreviewSim.SCREEN_H)
                .clip(RoundedCornerShape(18.dp))
        ) {
            // wallpaper (zoomed while an app is open)
            Canvas(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { val z = 1f + 0.12f * frame.value.zoom; scaleX = z; scaleY = z }
            ) {
                drawRect(
                    Brush.linearGradient(
                        listOf(Color(0xFF3A4A8C), Color(0xFF8A4D9E), Color(0xFFE0866B)),
                        Offset.Zero, Offset(size.width, size.height)
                    )
                )
            }
            // launcher content: icon grid + hotseat
            Canvas(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val f = frame.value
                        scaleX = f.contentScale; scaleY = f.contentScale; alpha = f.contentAlpha
                        // blur as a layer effect: updated in the layer phase like scale / alpha
                        val r = f.blur / 20f * density
                        renderEffect = if (r > 0.5f) BlurEffect(r, r, TileMode.Decal) else null
                    }
            ) {
                val s = size.width / PreviewSim.SCREEN_W
                val cell = 336f * s
                val ic = 220f * s
                for (row in 0 until 5) for (col in 0 until 4) {
                    drawRoundRect(
                        Color.White.copy(alpha = 0.85f),
                        Offset(col * cell + (cell - ic) / 2, 420f * s + row * 360f * s),
                        Size(ic, ic), CornerRadius(ic * 0.28f)
                    )
                }
                for (col in 0 until 4) {
                    drawRoundRect(
                        Color.White.copy(alpha = 0.95f),
                        Offset(col * cell + (cell - ic) / 2, PreviewSim.ICON.top * s + 10f * s),
                        Size(ic, ic), CornerRadius(ic * 0.28f)
                    )
                }
            }
            // floating icon + window
            Canvas(Modifier.matchParentSize()) {
                val f = frame.value
                val s = size.width / PreviewSim.SCREEN_W
                val r = f.window
                val tl = Offset(r.left * s, r.top * s)
                val sz = Size(r.width() * s, r.height() * s)
                val windowCorner = 110f * s
                val iconCorner = minOf(sz.width, sz.height) * 0.28f
                val corner = CornerRadius(windowCorner + (iconCorner - windowCorner) * f.iconness)
                // icon under the window (ColorOS icon surface)
                drawRoundRect(accent.copy(alpha = f.iconAlpha), tl, sz, corner)
                // app window: surface + a fake toolbar so the scale reads
                drawRoundRect(windowColor.copy(alpha = f.windowAlpha), tl, sz, corner)
                drawRoundRect(
                    bar.copy(alpha = f.windowAlpha), Offset(tl.x, tl.y), Size(sz.width, sz.height * 0.12f),
                    CornerRadius(corner.x, corner.y)
                )
            }
        }
        Text(
            label, Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium
        )
    }
}

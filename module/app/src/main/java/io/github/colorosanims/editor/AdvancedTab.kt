package io.github.colorosanims.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.colorosanims.config.AnimConfig
import io.github.colorosanims.config.AnimConfig.Scene
import io.github.colorosanims.config.Defaults
import io.github.colorosanims.physics.SpringPreset
import io.github.colorosanims.physics.SpringPreset.Channel
import io.github.colorosanims.physics.SpringPreset.ChannelSpec

val Scene.title: String
    get() = when (this) {
        Scene.OPEN -> "Открытие"
        Scene.SWIPE_HOME -> "Свайп домой"
        Scene.REMOTE_CLOSE -> "Назад"
        Scene.REVERSE -> "Разворот"
        Scene.SWIPE_BREAK -> "Ловля окна"
        Scene.PARALLEL_OPEN -> "Параллельный запуск"
    }

private val Channel.title: String
    get() = when (this) {
        Channel.CENTER_X -> "Положение по горизонтали"
        Channel.Y -> "Положение по вертикали"
        Channel.WIDTH -> "Ширина"
        Channel.RATIO -> "Пропорции"
        Channel.RADIUS -> "Скругление углов"
        Channel.ALPHA -> "Альфа-пружина"
        Channel.ROTATE -> "Поворот"
        Channel.CONTENT_SCALE -> "Масштаб иконок"
        Channel.CONTENT_ALPHA -> "Прозрачность иконок"
        Channel.ICON_BLUR -> "Блюр иконок"
        Channel.WALLPAPER_ZOOM -> "Зум обоев"
    }

private val Channel.hint: String?
    get() = when (this) {
        Channel.ALPHA -> "Влияет на окно только в режиме прозрачности «Пружина»"
        Channel.ROTATE -> "В переходах Pixel не используется"
        else -> null
    }

@Composable
fun AdvancedTab(cfg: AnimConfig, update: (AnimConfig) -> Unit) {
    var scene by rememberSaveable { mutableStateOf(Scene.OPEN) }
    val def = PresetRepository.reference(cfg.profile)
    val preset = cfg.baseScene(scene)
    val defPreset = def.baseScene(scene)
    fun setPreset(p: SpringPreset) = update(cfg.withScene(scene, p))

    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Scene.entries) { s ->
                    FilterChip(selected = s == scene, onClick = { scene = s }, label = { Text(s.title) })
                }
            }
        }
        item {
            SectionCard("Превью", "Слева пресет «${presetTitle(cfg.profile)}» как сохранён, справа с твоими правками") {
                ComparePreview(def, cfg, scene, Modifier.padding(top = 8.dp), presetTitle(cfg.profile))
            }
        }
        item {
            SectionCard("Прозрачность") {
                Text("Окно", style = MaterialTheme.typography.labelLarge)
                Segmented(
                    listOf(
                        SpringPreset.WindowAlphaMode.PROGRESS to "По пути",
                        SpringPreset.WindowAlphaMode.CHANNEL to "Пружина",
                        SpringPreset.WindowAlphaMode.OPAQUE to "Нет",
                    ), preset.windowAlphaMode
                ) { m -> setPreset(preset.withWindowAlpha(m, preset.windowAlpha ?: defPreset.windowAlpha ?: floatArrayOf(0.2f, 0.5f))) }
                if (preset.windowAlphaMode == SpringPreset.WindowAlphaMode.PROGRESS && preset.windowAlpha != null) {
                    val w = preset.windowAlpha
                    Text(
                        (if (preset.opening) "Проявляется" else "Гаснет") +
                                " на отрезке пути ${fmt(w[0])} – ${fmt(w[1])}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    RangeSlider(
                        value = w[0]..w[1],
                        onValueChange = { r ->
                            val lo = r.start.coerceIn(0f, 0.99f)
                            val hi = maxOf(r.endInclusive, lo + 0.01f).coerceAtMost(1f)
                            setPreset(preset.withWindowAlpha(preset.windowAlphaMode, floatArrayOf(lo, hi)))
                        },
                        valueRange = 0f..1f,
                    )
                }
                Text("Иконка под окном", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                Segmented(
                    listOf(
                        SpringPreset.IconAlphaMode.OPAQUE to "Непрозрачная",
                        SpringPreset.IconAlphaMode.FOLLOW_WINDOW to "Просвечивает",
                    ), preset.iconAlphaMode
                ) { m -> setPreset(preset.withIconAlpha(m)) }
            }
        }
        item { Text("Окно", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp)) }
        for (c in Channel.entries.filter { it.window }) {
            item(key = "${scene.name}-${c.name}") {
                ChannelCard(c, preset.get(c), defPreset.get(c)) { setPreset(preset.withChannel(c, it)) }
            }
        }
        item { Text("Рабочий стол", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp)) }
        for (c in Channel.entries.filter { !it.window }) {
            item(key = "${scene.name}-${c.name}") {
                ChannelCard(c, preset.get(c), defPreset.get(c)) { setPreset(preset.withChannel(c, it)) }
            }
        }
        if (scene == Scene.SWIPE_HOME) {
            item { FlingCard(cfg, def, update) }
        }
        item {
            OutlinedButton({ setPreset(defPreset) }, Modifier.fillMaxWidth()) {
                Text("Сбросить сцену «${scene.title}»")
            }
        }
    }
}

@Composable
private fun ChannelCard(c: Channel, spec: ChannelSpec, def: ChannelSpec, onChange: (ChannelSpec) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val changed = spec != def
    SectionCard("") {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open },
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text(c.title, style = MaterialTheme.typography.titleSmall, fontWeight = if (changed) FontWeight.Bold else FontWeight.Medium,
                    color = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                Text(
                    "жёсткость ${fmt(spec.stiffness, 0)} · демпф. ${fmt(spec.damping)}" +
                            (if (spec.delayMs > 0) " · +${spec.delayMs} мс" else ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
        }
        AnimatedVisibility(open) {
            androidx.compose.foundation.layout.Column {
                c.hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                SliderRow("Жёсткость", spec.stiffness, 10f..6000f, { fmt(it, 0) }, {
                    onChange(spec.with(it, spec.damping, spec.delayMs))
                }, default = def.stiffness, log = true)
                SliderRow("Демпфирование", spec.damping, 0.1f..2f, {
                    fmt(it) + when {
                        it < 0.98f -> " · отскок"
                        it > 1.02f -> " · вязко"
                        else -> " · ровно"
                    }
                }, {
                    onChange(spec.with(spec.stiffness, it, spec.delayMs))
                }, default = def.damping)
                SliderRow("Задержка старта", spec.delayMs.toFloat(), 0f..500f, { "${it.toInt()} мс" }, {
                    onChange(spec.with(spec.stiffness, spec.damping, it.toLong()))
                }, default = def.delayMs.toFloat())
                SliderRow("Порог остановки", spec.minVisibleChange, def.minVisibleChange / 10f..def.minVisibleChange * 10f,
                    { String.format(java.util.Locale.US, "%.4g", it) }, {
                        onChange(spec.withMinVisibleChange(it))
                    }, default = def.minVisibleChange, log = true)
                if (changed) TextButton({ onChange(def) }) { Text("Сбросить канал") }
            }
        }
    }
}

@Composable
private fun FlingCard(cfg: AnimConfig, def: AnimConfig, update: (AnimConfig) -> Unit) {
    val f = cfg.fling
    val d = def.fling
    fun set(n: AnimConfig.Fling) = update(cfg.withFling(n))
    SectionCard(
        "Бросок пальцем",
        "Как скорость пальца разгоняет каналы при свайпе домой (ColorOS F1). Пары: иконка вверху – внизу экрана."
    ) {
        RangeRow("Множитель X", f.xScale, d.xScale, 0f..2f) {
            set(AnimConfig.Fling(f.maxWidthV, f.widthStrategy, it, f.maxXV, f.yScale, f.maxYV, f.maxRatioV, f.yExtra))
        }
        RangeRow("Предел X", f.maxXV, d.maxXV, 0f..30f) {
            set(AnimConfig.Fling(f.maxWidthV, f.widthStrategy, f.xScale, it, f.yScale, f.maxYV, f.maxRatioV, f.yExtra))
        }
        RangeRow("Множитель Y", f.yScale, d.yScale, 0f..2f) {
            set(AnimConfig.Fling(f.maxWidthV, f.widthStrategy, f.xScale, f.maxXV, it, f.maxYV, f.maxRatioV, f.yExtra))
        }
        RangeRow("Предел Y", f.maxYV, d.maxYV, 0f..30f) {
            set(AnimConfig.Fling(f.maxWidthV, f.widthStrategy, f.xScale, f.maxXV, f.yScale, it, f.maxRatioV, f.yExtra))
        }
        RangeRow("Доля Y в движении", f.yExtra, d.yExtra, 0f..1f) {
            set(AnimConfig.Fling(f.maxWidthV, f.widthStrategy, f.xScale, f.maxXV, f.yScale, f.maxYV, f.maxRatioV, it))
        }
        RangeRow("Y → ширина", f.widthStrategy, d.widthStrategy, 0f..4f) {
            set(AnimConfig.Fling(f.maxWidthV, it, f.xScale, f.maxXV, f.yScale, f.maxYV, f.maxRatioV, f.yExtra))
        }
        SliderRow("Предел ширины", f.maxWidthV, 0f..30f, { fmt(it, 1) }, {
            set(AnimConfig.Fling(it, f.widthStrategy, f.xScale, f.maxXV, f.yScale, f.maxYV, f.maxRatioV, f.yExtra))
        }, default = d.maxWidthV)
        SliderRow("Предел пропорций", f.maxRatioV, 0f..20f, { fmt(it, 1) }, {
            set(AnimConfig.Fling(f.maxWidthV, f.widthStrategy, f.xScale, f.maxXV, f.yScale, f.maxYV, it, f.yExtra))
        }, default = d.maxRatioV)
        TextButton({ update(cfg.withFling(d)) }) { Text("Сбросить бросок") }
    }
}

@Composable
private fun RangeRow(
    label: String, v: FloatArray, def: FloatArray, range: ClosedFloatingPointRange<Float>, onChange: (FloatArray) -> Unit
) {
    val changed = v[0] != def[0] || v[1] != def[1]
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(
            "${fmt(v[0])} – ${fmt(v[1])}", style = MaterialTheme.typography.labelLarge,
            fontWeight = if (changed) FontWeight.Bold else FontWeight.Normal,
            color = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    RangeSlider(
        value = v[0].coerceIn(range)..v[1].coerceIn(range),
        onValueChange = { r -> onChange(floatArrayOf(Math.round(r.start * 100f) / 100f, Math.round(r.endInclusive * 100f) / 100f)) },
        valueRange = range,
    )
}

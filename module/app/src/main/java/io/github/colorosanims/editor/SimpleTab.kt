package io.github.colorosanims.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.colorosanims.config.AnimConfig
import io.github.colorosanims.config.Defaults

@Composable
fun SimpleTab(cfg: AnimConfig, update: (AnimConfig) -> Unit) {
    val ctx = LocalContext.current
    val def = Defaults.byProfile(cfg.profile)
    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard("Профиль", "Базовые пружины. Смена профиля сбрасывает расширенные настройки.") {
                Segmented(
                    listOf(Defaults.COLOROS to "ColorOS", Defaults.COLOROS_GENTLE to "ColorOS плавный"),
                    if (cfg.profile == Defaults.COLOROS_GENTLE) Defaults.COLOROS_GENTLE else Defaults.COLOROS
                ) { p ->
                    if (p != cfg.profile) {
                        update(Defaults.byProfile(p).withTuning(cfg.tuning).withBehavior(cfg.behavior))
                    }
                }
            }
        }
        item {
            SectionCard("Движение", "Действует поверх всех сцен") {
                SliderRow("Скорость", cfg.tuning.speed, 0.5f..2f, { "×" + fmt(it) }, {
                    update(cfg.withTuning(AnimConfig.Tuning(it, cfg.tuning.bounce)))
                }, default = 1f)
                SliderRow("Пружинистость", cfg.tuning.bounce, -1f..1f, {
                    when {
                        it > 0.02f -> "упруже +" + fmt(it)
                        it < -0.02f -> "мягче " + fmt(it)
                        else -> "как в ColorOS"
                    }
                }, {
                    update(cfg.withTuning(AnimConfig.Tuning(cfg.tuning.speed, it)))
                }, default = 0f)
            }
        }
        item {
            val c = cfg.content
            SectionCard("Рабочий стол") {
                SliderRow("Уменьшение иконок", c.hiddenScale, 0.7f..1f, { fmt(it) }, {
                    update(cfg.withContent(AnimConfig.Content(it, c.hiddenAlpha, c.blurMax, c.zoomAmount)))
                }, default = def.content.hiddenScale)
                SliderRow("Сила блюра иконок", c.blurMax, 0f..200f, { fmt(it, 0) + " px" }, {
                    update(cfg.withContent(AnimConfig.Content(c.hiddenScale, c.hiddenAlpha, it, c.zoomAmount)))
                }, default = def.content.blurMax)
                SliderRow("Зум обоев", c.zoomAmount, 0f..1f, { fmt(it) }, {
                    update(cfg.withContent(AnimConfig.Content(c.hiddenScale, c.hiddenAlpha, c.blurMax, it)))
                }, default = def.content.zoomAmount)
            }
        }
        item {
            val b = cfg.behavior
            fun set(f: (AnimConfig.Behavior) -> AnimConfig.Behavior) = update(cfg.withBehavior(f(b)))
            SectionCard("Поведение") {
                SwitchRow("Разворот по тапу", "Тап по иконке летящего окна возвращает приложение", b.reverseOnTap) { v ->
                    set { AnimConfig.Behavior(v, it.swipeBreak, it.parallelLaunch, it.quickSwitchDisabled, it.contentAnim, it.iconBlur, it.wallpaperZoom) }
                }
                SwitchRow("Ловля окна свайпом", "Свайп во время открытия подхватывает окно", b.swipeBreak) { v ->
                    set { AnimConfig.Behavior(it.reverseOnTap, v, it.parallelLaunch, it.quickSwitchDisabled, it.contentAnim, it.iconBlur, it.wallpaperZoom) }
                }
                SwitchRow("Параллельный запуск", "Открыть другое приложение, пока окно летит домой", b.parallelLaunch) { v ->
                    set { AnimConfig.Behavior(it.reverseOnTap, it.swipeBreak, v, it.quickSwitchDisabled, it.contentAnim, it.iconBlur, it.wallpaperZoom) }
                }
                SwitchRow("Отключить quick switch", "Свайп вбок по полоске не листает приложения", b.quickSwitchDisabled) { v ->
                    set { AnimConfig.Behavior(it.reverseOnTap, it.swipeBreak, it.parallelLaunch, v, it.contentAnim, it.iconBlur, it.wallpaperZoom) }
                }
                SwitchRow("Анимация рабочего стола", "Иконки уменьшаются и гаснут вместе с окном", b.contentAnim) { v ->
                    set { AnimConfig.Behavior(it.reverseOnTap, it.swipeBreak, it.parallelLaunch, it.quickSwitchDisabled, v, it.iconBlur, it.wallpaperZoom) }
                }
                SwitchRow("Блюр иконок", null, b.iconBlur) { v ->
                    set { AnimConfig.Behavior(it.reverseOnTap, it.swipeBreak, it.parallelLaunch, it.quickSwitchDisabled, it.contentAnim, v, it.wallpaperZoom) }
                }
                SwitchRow("Зум обоев", null, b.wallpaperZoom) { v ->
                    set { AnimConfig.Behavior(it.reverseOnTap, it.swipeBreak, it.parallelLaunch, it.quickSwitchDisabled, it.contentAnim, it.iconBlur, v) }
                }
            }
        }
        item {
            SectionCard("Пресет", "Поделиться настройками или загрузить чужие (JSON через буфер обмена)") {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ copy(ctx, ConfigRepository.export()) }, Modifier.weight(1f)) { Text("Экспорт") }
                    FilledTonalButton({ paste(ctx) }, Modifier.weight(1f)) { Text("Импорт") }
                }
                OutlinedButton({ update(Defaults.byProfile(cfg.profile)) }, Modifier.fillMaxWidth()) {
                    Text("Сбросить всё к профилю")
                }
            }
        }
    }
}

private fun copy(ctx: Context, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ColorOSAnims", text))
    Toast.makeText(ctx, "Конфиг скопирован", Toast.LENGTH_SHORT).show()
}

private fun paste(ctx: Context) {
    val clip = ctx.getSystemService(ClipboardManager::class.java).primaryClip
    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
    val ok = text != null && ConfigRepository.import(text)
    Toast.makeText(ctx, if (ok) "Конфиг загружен" else "В буфере нет конфига", Toast.LENGTH_SHORT).show()
}

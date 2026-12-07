package io.github.colorosanims.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.colorosanims.config.AnimConfig
import io.github.colorosanims.config.Defaults
import io.github.colorosanims.config.Presets

/** Display name of a preset (the gentle ColorOS level reads better in Russian). */
fun presetTitle(name: String): String = if (name == Defaults.COLOROS_GENTLE) "ColorOS плавный" else name

/** Preset picker: built-in presets and the user's own, save / delete, JSON export / import. */
@Composable
fun PresetCard(cfg: AnimConfig) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val reference = PresetRepository.reference(cfg.profile)
    val modified = reference.toJson().toString() != cfg.toJson().toString()
    val isUser = PresetRepository.isUser(cfg.profile)
    val description = Presets.builtIns().firstOrNull { it.name == cfg.profile }?.description
        ?: if (isUser) "Твой пресет" else null

    SectionCard("Пресет") {
        Box {
            OutlinedCard(Modifier.fillMaxWidth().clickable { menu = true }) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(presetTitle(cfg.profile), style = MaterialTheme.typography.titleMedium)
                        if (description != null) {
                            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (modified) {
                        AssistChip(onClick = { menu = true }, label = { Text("изменён") }, modifier = Modifier.padding(start = 8.dp))
                    }
                    Icon(Icons.Default.ArrowDropDown, null)
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                MenuHeader("Встроенные")
                for (p in Presets.builtIns()) {
                    PresetItem(presetTitle(p.name), p.description, p.name == cfg.profile) {
                        menu = false
                        ConfigRepository.apply(p.name)
                    }
                }
                if (PresetRepository.userNames.isNotEmpty()) {
                    HorizontalDivider()
                    MenuHeader("Мои пресеты")
                    for (n in PresetRepository.userNames) {
                        PresetItem(n, null, n == cfg.profile) {
                            menu = false
                            ConfigRepository.apply(n)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ saving = true }, Modifier.weight(1f)) { Text("Сохранить как…") }
            OutlinedButton({ ConfigRepository.apply(cfg.profile) }, Modifier.weight(1f), enabled = modified) {
                Text("Сбросить")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ copy(ctx, ConfigRepository.export()) }, Modifier.weight(1f)) { Text("Экспорт") }
            TextButton({ paste(ctx) }, Modifier.weight(1f)) { Text("Импорт") }
            if (isUser) TextButton({ deleting = true }, Modifier.weight(1f)) { Text("Удалить") }
        }
    }

    if (saving) {
        var name by remember { mutableStateOf(if (isUser) cfg.profile else "") }
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text("Сохранить пресет") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Название") }, singleLine = true)
            },
            confirmButton = {
                TextButton({
                    saving = false
                    ConfigRepository.update(PresetRepository.save(name, cfg))
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton({ saving = false }) { Text("Отмена") } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Удалить «${cfg.profile}»?") },
            text = { Text("Текущие настройки останутся, просто без сохранённого пресета.") },
            confirmButton = {
                TextButton({
                    deleting = false
                    PresetRepository.delete(cfg.profile)
                    ConfigRepository.update(cfg.withProfile(Defaults.COLOROS))
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton({ deleting = false }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun MenuHeader(text: String) {
    Text(
        text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun PresetItem(title: String, description: String?, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (description != null) {
                    Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        trailingIcon = { if (selected) Icon(Icons.Default.Check, null, Modifier.size(20.dp)) },
        onClick = onClick,
    )
}

private fun copy(ctx: Context, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ColorOSAnims", text))
    Toast.makeText(ctx, "Пресет скопирован", Toast.LENGTH_SHORT).show()
}

private fun paste(ctx: Context) {
    val clip = ctx.getSystemService(ClipboardManager::class.java).primaryClip
    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
    val name = text?.let { ConfigRepository.import(it) }
    Toast.makeText(ctx, if (name != null) "Пресет «$name» добавлен" else "В буфере нет пресета", Toast.LENGTH_SHORT).show()
}

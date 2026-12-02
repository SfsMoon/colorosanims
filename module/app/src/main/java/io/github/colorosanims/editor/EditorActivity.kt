package io.github.colorosanims.editor

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Animation editor: simple tab (profile, speed, bounce, switches) and advanced tab (every spring, with a preview). */
class EditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ConfigRepository.init(applicationContext)
        enableEdgeToEdge()
        setContent { EditorTheme { EditorScreen() } }
    }
}

@Composable
fun EditorTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorScreen() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val cfg = ConfigRepository.config
    val connected = ConfigRepository.service != null
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("ColorOS Anims") },
                    actions = {
                        AssistChip(
                            onClick = {},
                            label = { Text(if (connected) "LSPosed ✓" else "Нет связи с LSPosed") },
                            colors = AssistChipDefaults.assistChipColors(
                                labelColor = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.padding(end = 12.dp)
                        )
                    }
                )
                PrimaryTabRow(selectedTabIndex = tab) {
                    Tab(tab == 0, { tab = 0 }, text = { Text("Простые") })
                    Tab(tab == 1, { tab = 1 }, text = { Text("Расширенные") })
                }
            }
        }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (!connected) {
                Text(
                    ConfigRepository.lastError?.let { "Ошибка LSPosed: $it" }
                        ?: "Изменения сохраняются в приложении и попадут в лаунчер, когда LSPosed подключится (модуль должен быть включён).",
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            when (tab) {
                0 -> SimpleTab(cfg) { ConfigRepository.update(it) }
                else -> AdvancedTab(cfg) { ConfigRepository.update(it) }
            }
        }
    }
}

package com.garickbox.igruxa2.ui.catalog

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.rgpack.InstalledRgPack
import com.garickbox.igruxa2.rgpack.RgPackInstaller
import com.garickbox.igruxa2.rgpack.RgPackPresets
import com.garickbox.igruxa2.rgpack.RgPackStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RgPackBar(
    packs: List<InstalledRgPack>,
    onSelectSystem: (ConsoleSystem?) -> Unit,
    onChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { RgPackStore(ctx) }
    var expanded by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || busy) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val res = withContext(Dispatchers.IO) { RgPackInstaller.installFromUri(ctx, uri) }
            busy = false
            res.onSuccess {
                Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show()
                onChanged()
            }.onFailure {
                Toast.makeText(ctx, "Ошибка .rgpack: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Библиотеки .rgpack (${3 + packs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("3 встроенные библиотеки + импорт своих .rgpack", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Файл") }
                    Button(onClick = { expanded = !expanded }, enabled = !busy) { Text(if (expanded) "Скрыть" else "URL") }
                }
            }

            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RgPackPresets.ALL_THREE.forEach { lib ->
                    Surface(
                        onClick = { onSelectSystem(lib.filterSystem) },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text("📦 ${lib.title}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            Text(lib.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            if (expanded) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = { Text("https://.../pack.rgpack") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = !busy && urlInput.trim().startsWith("http"),
                        onClick = {
                            busy = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) { RgPackInstaller.installFromUrl(ctx, urlInput) }
                                busy = false
                                res.onSuccess {
                                    urlInput = ""
                                    expanded = false
                                    Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show()
                                    onChanged()
                                }.onFailure {
                                    Toast.makeText(ctx, "Ошибка URL: ${it.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                    ) { Text(if (busy) "..." else "Скачать") }
                }
            }

            packs.forEach { pack ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "📦 ${pack.name} v${pack.version} · игр: ${pack.gameCount}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = {
                        store.remove(pack.id)
                        onChanged()
                    }) { Text("Удалить") }
                }
            }
        }
    }
}

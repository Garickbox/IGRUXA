package com.garickbox.igruxa2.ui.catalog

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.catalog.CatalogSourcesStore

@Composable
fun CatalogSourcesPanel(
    hideDead: Boolean,
    pingBusy: Boolean,
    pingSummary: String,
    onToggleHideDead: () -> Unit,
    onRunPing: () -> Unit,
    onSourcesChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var newUrl by remember { mutableStateOf("") }
    var urls by remember { mutableStateOf(CatalogSourcesStore.getCustomUrls(ctx)) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = expanded,
                    onClick = { expanded = !expanded },
                    label = { Text("Источники (${urls.size})") },
                )
                FilterChip(
                    selected = hideDead,
                    onClick = onToggleHideDead,
                    label = { Text("Скрывать битые") },
                )
                OutlinedButton(enabled = !pingBusy, onClick = onRunPing) {
                    Text(if (pingBusy) "Пинг..." else "Проверить")
                }
            }
            if (pingSummary.isNotBlank()) {
                Text(pingSummary, style = MaterialTheme.typography.bodySmall)
            }
            if (expanded) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newUrl,
                        onValueChange = { newUrl = it },
                        placeholder = { Text("https://.../catalog.json") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = {
                        if (CatalogSourcesStore.addCustomUrl(ctx, newUrl)) {
                            newUrl = ""
                            urls = CatalogSourcesStore.getCustomUrls(ctx)
                            onSourcesChanged()
                        } else {
                            Toast.makeText(ctx, "Нужна ссылка http(s)://", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("+") }
                }
                urls.forEach { u ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(u, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = {
                            CatalogSourcesStore.removeCustomUrl(ctx, u)
                            urls = CatalogSourcesStore.getCustomUrls(ctx)
                            onSourcesChanged()
                        }) { Text("✕") }
                    }
                }
                Text(
                    "Поддерживаются прямые ссылки на .nes/.sfc/.gba/.md/.iso/.chd/.zip/.7z (распаковка авто).",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Light,
                )
            }
        }
    }
}

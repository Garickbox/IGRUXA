package com.garickbox.igruxa2.ui.bios

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.ui.common.StatusChip
import com.garickbox.igruxa2.ui.settings.controllerFocusable
import com.garickbox.igruxa2.ui.theme.Success
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun Ps1BiosSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val status = remember(refresh) { Ps1BiosManager.getStatus(ctx) }
    var urlInput by remember { mutableStateOf(status.customUrl) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val res = withContext(Dispatchers.IO) { Ps1BiosManager.importFromUri(ctx, uri) }
                feedback = res.getOrElse { it.message ?: "Ошибка импорта PS1 BIOS" }
                busy = false
                refresh++
            }
        }
    }

    val syncAction = {
        if (!busy) {
            busy = true
            scope.launch {
                val msg = withContext(Dispatchers.IO) { Ps1BiosManager.syncFromExternalDirs(ctx) }
                feedback = msg
                busy = false
                refresh++
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "PS1 BIOS (PlayStation 1)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                StatusChip(
                    when {
                        status.hasMd5VerifiedBios && !status.preferHle -> "MD5 OK"
                        status.hasValidBios && !status.preferHle -> "Готов"
                        else -> "HLE"
                    },
                    if (status.hasValidBios && !status.preferHle) Success else MaterialTheme.colorScheme.secondary,
                )
            }
            Text(
                status.activeLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Папка: ${status.biosFolderLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            status.entries.forEach { entry ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${entry.fileName} · ${entry.regionLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (entry.isRecommended) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        Text(
                            "${entry.sizeBytes / 1024} КБ · md5 ${entry.md5.take(10)}…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (entry.isRecommended) {
                        StatusChip("Лучший", Success)
                    }
                    StatusChip(
                        when {
                            entry.md5Verified -> "MD5 OK"
                            entry.valid -> "OK"
                            else -> "?"
                        },
                        if (entry.valid) Success else MaterialTheme.colorScheme.error,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Предпочитать встроенный HLE BIOS", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Switch(
                    checked = status.preferHle,
                    onCheckedChange = {
                        Ps1BiosManager.setPreferHle(ctx, it)
                        refresh++
                    },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val pickAction = { picker.launch(arrayOf("*/*")) }
                Button(
                    onClick = pickAction,
                    enabled = !busy,
                    modifier = Modifier.controllerFocusable("ps1bios.import", onConfirm = pickAction),
                ) { Text("Импорт") }
                OutlinedButton(
                    onClick = syncAction,
                    enabled = !busy,
                    modifier = Modifier.controllerFocusable("ps1bios.sync", onConfirm = syncAction),
                ) { Text("Проверить папку") }
                if (status.entries.isNotEmpty()) {
                    val clearAction = {
                        Ps1BiosManager.clearAll(ctx)
                        feedback = "PS1 BIOS очищен"
                        refresh++
                    }
                    TextButton(
                        onClick = { clearAction() },
                        modifier = Modifier.controllerFocusable("ps1bios.clear", onConfirm = { clearAction() }),
                    ) { Text("Очистить") }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("URL на scph5501.bin или .zip") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                val dlAction = {
                    if (urlInput.isNotBlank() && !busy) {
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { Ps1BiosManager.downloadFromUrl(ctx, urlInput) }
                            feedback = res.getOrElse { it.message ?: "Ошибка загрузки" }
                            busy = false
                            refresh++
                        }
                    }
                }
                OutlinedButton(
                    onClick = dlAction,
                    enabled = !busy && urlInput.isNotBlank(),
                    modifier = Modifier.controllerFocusable("ps1bios.download", onConfirm = dlAction),
                ) { Text("Скачать") }
            }
            (feedback ?: status.lastMessage.takeIf { it.isNotBlank() })?.let { msg ->
                Text(msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}

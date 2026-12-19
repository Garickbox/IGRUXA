package com.garickbox.igruxa2.ui.catalog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.catalog.DownloadQueueManager
import com.garickbox.igruxa2.catalog.DownloadStatus
import com.garickbox.igruxa2.catalog.DownloadTask
import com.garickbox.igruxa2.rom.RetroRomRepository

@Composable
fun DownloadQueuePanel(tasks: List<DownloadTask>) {
    if (tasks.isEmpty()) return
    val ctx = LocalContext.current
    val hasDone = tasks.any { it.status == DownloadStatus.DONE }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Очередь загрузок (${tasks.size})", fontWeight = FontWeight.Bold)
                if (hasDone) {
                    OutlinedButton(onClick = { DownloadQueueManager.clearFinished(ctx) }) {
                        Text("Очистить готовые")
                    }
                }
            }
            tasks.forEach { t ->
                val statusLine = when (t.status) {
                    DownloadStatus.QUEUED -> "В очереди"
                    DownloadStatus.DOWNLOADING -> {
                        val sp = if (t.speedBps > 0L) " · ${RetroRomRepository.formatBytes(t.speedBps)}/с" else ""
                        "${t.progressPct}% · ${RetroRomRepository.formatBytes(t.downloadedBytes)} / ${RetroRomRepository.formatBytes(t.totalBytes)}$sp"
                    }
                    DownloadStatus.PAUSED -> "Пауза · ${t.progressPct}%"
                    DownloadStatus.EXTRACTING -> t.note.ifBlank { "Распаковка..." }
                    DownloadStatus.DONE -> t.note.ifBlank { "Готово" }
                    DownloadStatus.ERROR -> "Ошибка: ${t.error}"
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(t.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(statusLine, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (t.status == DownloadStatus.DOWNLOADING) {
                            OutlinedButton(onClick = { DownloadQueueManager.pause(ctx, t.id) }) { Text("⏸") }
                        } else if (t.status == DownloadStatus.PAUSED || t.status == DownloadStatus.ERROR) {
                            OutlinedButton(onClick = { DownloadQueueManager.resume(ctx, t.id) }) { Text("▶") }
                        }
                        if (t.status == DownloadStatus.QUEUED || t.status == DownloadStatus.PAUSED) {
                            OutlinedButton(onClick = { DownloadQueueManager.moveUp(ctx, t.id) }) { Text("↑") }
                        }
                        OutlinedButton(onClick = { DownloadQueueManager.cancel(ctx, t.id) }) { Text("✕") }
                    }
                    if (t.status == DownloadStatus.DOWNLOADING || t.status == DownloadStatus.PAUSED) {
                        LinearProgressIndicator(progress = { t.progressPct / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

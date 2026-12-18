package com.garickbox.igruxa2.ui.catalog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.catalog.CatalogGame
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.garickbox.igruxa2.ui.common.StatusChip
import com.garickbox.igruxa2.ui.settings.controllerFocusable

@Composable
fun InstalledRomCard(rom: RomEntry, onPlay: () -> Unit, onDelete: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusChip(rom.system.badge)
            Column(Modifier.weight(1f)) {
                Text(rom.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${rom.system.displayName} · ${rom.formattedSize()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onDelete, modifier = Modifier.controllerFocusable("rom.del.${rom.id}", onConfirm = onDelete)) {
                Text("🗑")
            }
            Button(onClick = onPlay, modifier = Modifier.controllerFocusable("rom.play.${rom.id}", onConfirm = onPlay)) {
                Text("▶")
            }
        }
    }
}

@Composable
fun CatalogGameCard(
    game: CatalogGame,
    existing: RomEntry?,
    isBusy: Boolean,
    anyBusy: Boolean,
    progress: Int,
    onPlayExisting: () -> Unit,
    onDeleteExisting: () -> Unit,
    onInstall: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusChip(game.system.badge)
                Spacer(Modifier.width(2.dp))
                Column(Modifier.weight(1f)) {
                    Text(game.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${game.genre} · ${RetroRomRepository.formatBytes(game.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (existing != null) {
                    OutlinedButton(onClick = onDeleteExisting, modifier = Modifier.controllerFocusable("cat.del.${game.id}", onConfirm = onDeleteExisting)) {
                        Text("Удалить")
                    }
                    Button(onClick = onPlayExisting, modifier = Modifier.controllerFocusable("cat.play.${game.id}", onConfirm = onPlayExisting)) {
                        Text("▶")
                    }
                } else {
                    OutlinedButton(
                        onClick = onInstall,
                        enabled = !anyBusy,
                        modifier = Modifier.controllerFocusable("cat.dl.${game.id}", onConfirm = onInstall),
                    ) { Text(if (isBusy) "$progress%" else "Скачать") }
                }
            }
            if (isBusy) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
    }
}

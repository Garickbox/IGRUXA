package com.garickbox.igruxa2.ui.catalog

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.garickbox.igruxa2.catalog.CatalogGame
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.GameCatalogClient
import com.garickbox.igruxa2.rgpack.RgPackStore
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.ui.common.ArmsBackdrop
import com.garickbox.igruxa2.ui.common.ArmsTopBar
import com.garickbox.igruxa2.ui.common.RoundAction
import com.garickbox.igruxa2.ui.retro.RetroEmulationActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GameCatalogScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { RetroRomRepository(ctx) }
    val packStore = remember { RgPackStore(ctx) }
    var allGames by remember { mutableStateOf<List<CatalogGame>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var selectedSystem by remember { mutableStateOf<ConsoleSystem?>(com.garickbox.igruxa2.catalog.CatalogFilterState.consumePending()) }
    var query by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }

    val installed = remember(refresh) { repo.listRoms() }
    val packs = remember(refresh) { packStore.listPacks() }

    LaunchedEffect(refresh) {
        allGames = withContext(Dispatchers.IO) { GameCatalogClient.fetchCatalog(ctx) }
        loading = false
    }

    val filtered = remember(allGames, selectedSystem, query) {
        allGames.filter { item ->
            (selectedSystem == null || item.system == selectedSystem) &&
                (query.isBlank() || item.title.contains(query, ignoreCase = true) || item.genre.contains(query, ignoreCase = true))
        }
    }

    ArmsBackdrop {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ArmsTopBar(
                title = "Каталог игр (Dendy · Sega · PS1 · PS2)",
                leading = { RoundAction("←", "Назад", onClick = onBack, controllerId = "catalog.back") },
                horizontalPadding = 0.dp,
            )
            RgPackBar(packs = packs, onSelectSystem = { selectedSystem = it }, onChanged = { refresh++ })
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Поиск среди ${allGames.size} игр...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = selectedSystem == null, onClick = { selectedSystem = null }, label = { Text("Все (${allGames.size})") })
                FilterChip(selected = selectedSystem == ConsoleSystem.NES, onClick = { selectedSystem = ConsoleSystem.NES }, label = { Text("Dendy") })
                FilterChip(selected = selectedSystem == ConsoleSystem.SEGA_MD, onClick = { selectedSystem = ConsoleSystem.SEGA_MD }, label = { Text("Sega") })
                FilterChip(selected = selectedSystem == ConsoleSystem.PS1, onClick = { selectedSystem = ConsoleSystem.PS1 }, label = { Text("PS1") })
                FilterChip(selected = selectedSystem == ConsoleSystem.PS2, onClick = { selectedSystem = ConsoleSystem.PS2 }, label = { Text("PS2") })
            }

            if (installed.isNotEmpty()) {
                Text("Установленные ROM (${installed.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                installed.forEach { rom ->
                    InstalledRomCard(
                        rom = rom,
                        onPlay = { RetroEmulationActivity.launch(ctx, rom.id, returnHomeOnExit = false) },
                        onDelete = {
                            repo.deleteRom(rom.id); refresh++
                            Toast.makeText(ctx, "Удалено: ${rom.title}", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }

            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Загрузка каталога...")
                }
            } else {
                filtered.take(150).forEach { game ->
                    val existing = installed.firstOrNull {
                        it.fileName.equals(game.fileName, ignoreCase = true) || it.title.equals(game.title, ignoreCase = true)
                    }
                    CatalogGameCard(
                        game = game,
                        existing = existing,
                        isBusy = downloadingId == game.id,
                        anyBusy = downloadingId != null,
                        progress = progress,
                        onPlayExisting = { existing?.let { RetroEmulationActivity.launch(ctx, it.id, returnHomeOnExit = false) } },
                        onDeleteExisting = {
                            existing?.let {
                                repo.deleteRom(it.id); refresh++
                                Toast.makeText(ctx, "Удалено: ${it.title}", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onInstall = {
                            if (downloadingId == null) {
                                downloadingId = game.id; progress = 0
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) { GameCatalogClient.downloadAndInstall(ctx, game) { progress = it } }
                                    downloadingId = null; refresh++
                                    Toast.makeText(ctx, res.fold({ it.installedMessage }, { "Ошибка: ${it.message}" }), Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

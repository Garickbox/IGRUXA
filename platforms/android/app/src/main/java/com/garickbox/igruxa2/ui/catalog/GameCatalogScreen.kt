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
import androidx.compose.runtime.collectAsState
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
import com.garickbox.igruxa2.catalog.CatalogFilterState
import com.garickbox.igruxa2.catalog.CatalogGame
import com.garickbox.igruxa2.catalog.CatalogSourcesStore
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.DownloadQueueManager
import com.garickbox.igruxa2.catalog.DownloadStatus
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
    LaunchedEffect(Unit) { DownloadQueueManager.ensureLoaded(ctx) }
    val queueTasks by DownloadQueueManager.tasks.collectAsState()
    val completedSeq by DownloadQueueManager.completedSeq.collectAsState()

    var allGames by remember { mutableStateOf<List<CatalogGame>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var selectedSystem by remember { mutableStateOf<ConsoleSystem?>(CatalogFilterState.consumePending()) }
    var query by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var hideDead by remember { mutableStateOf(CatalogSourcesStore.isHideDead(ctx)) }
    var pingBusy by remember { mutableStateOf(false) }
    var pingSummary by remember { mutableStateOf("") }
    var deadUrls by remember { mutableStateOf<Set<String>>(emptySet()) }

    val installed = remember(refresh, completedSeq) { repo.listRoms() }
    val packs = remember(refresh) { packStore.listPacks() }

    LaunchedEffect(refresh) {
        allGames = withContext(Dispatchers.IO) { GameCatalogClient.fetchCatalog(ctx) }
        deadUrls = withContext(Dispatchers.IO) {
            allGames.filter { CatalogSourcesStore.getCachedPing(ctx, it.downloadUrl) == false }
                .map { it.downloadUrl }
                .toSet()
        }
        loading = false
    }

    val counts = remember(allGames) { allGames.groupingBy { it.system }.eachCount() }
    val filtered = remember(allGames, selectedSystem, query, hideDead, deadUrls) {
        allGames.filter { item ->
            (selectedSystem == null || item.system == selectedSystem) &&
                (!hideDead || item.downloadUrl !in deadUrls) &&
                (query.isBlank() || item.title.contains(query, ignoreCase = true) || item.genre.contains(query, ignoreCase = true))
        }
    }

    ArmsBackdrop {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ArmsTopBar(
                title = "Каталог игр (${allGames.size})",
                leading = { RoundAction("←", "Назад", onClick = onBack, controllerId = "catalog.back") },
                horizontalPadding = 0.dp,
            )
            RgPackBar(packs = packs, onSelectSystem = { selectedSystem = it }, onChanged = { refresh++ })
            DownloadQueuePanel(tasks = queueTasks)
            CatalogSourcesPanel(
                hideDead = hideDead,
                pingBusy = pingBusy,
                pingSummary = pingSummary,
                onToggleHideDead = {
                    hideDead = !hideDead
                    CatalogSourcesStore.setHideDead(ctx, hideDead)
                },
                onRunPing = {
                    if (!pingBusy) {
                        pingBusy = true
                        pingSummary = "Проверка ссылок..."
                        scope.launch {
                            val targets = filtered.take(80)
                            var alive = 0
                            val dead = mutableSetOf<String>()
                            withContext(Dispatchers.IO) {
                                targets.forEach { g ->
                                    if (CatalogSourcesStore.pingUrl(ctx, g.downloadUrl)) alive++
                                    else dead += g.downloadUrl
                                }
                            }
                            deadUrls = deadUrls + dead
                            pingSummary = "Живых: $alive / ${targets.size} (битых: ${dead.size})"
                            pingBusy = false
                        }
                    }
                },
                onSourcesChanged = { refresh++ },
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Поиск среди ${allGames.size} игр...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = selectedSystem == null, onClick = { selectedSystem = null }, label = { Text("Все (${allGames.size})") })
                ConsoleSystem.entries.forEach { sys ->
                    val c = counts[sys] ?: 0
                    if (c > 0 || selectedSystem == sys) {
                        FilterChip(
                            selected = selectedSystem == sys,
                            onClick = { selectedSystem = sys },
                            label = { Text("${sys.badge} ($c)") },
                        )
                    }
                }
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
                filtered.take(200).forEach { game ->
                    val existing = installed.firstOrNull {
                        it.fileName.equals(game.fileName, ignoreCase = true) || it.title.equals(game.title, ignoreCase = true)
                    }
                    val task = queueTasks.firstOrNull { it.id == game.id }
                    val busy = task != null && (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.EXTRACTING || task.status == DownloadStatus.QUEUED)
                    CatalogGameCard(
                        game = game,
                        existing = existing,
                        isBusy = busy,
                        anyBusy = false,
                        progress = task?.progressPct ?: 0,
                        onPlayExisting = { existing?.let { RetroEmulationActivity.launch(ctx, it.id, returnHomeOnExit = false) } },
                        onDeleteExisting = {
                            existing?.let {
                                repo.deleteRom(it.id); refresh++
                                Toast.makeText(ctx, "Удалено: ${it.title}", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onInstall = {
                            DownloadQueueManager.enqueue(ctx, game)
                            Toast.makeText(ctx, "В очереди: ${game.title}", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

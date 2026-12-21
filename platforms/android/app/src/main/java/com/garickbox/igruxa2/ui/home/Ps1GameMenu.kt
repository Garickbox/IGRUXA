package com.garickbox.igruxa2.ui.home

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.garickbox.igruxa2.ui.retro.Ps1AutoTune
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.GameInfo
import com.garickbox.igruxa2.navigation.AppRoute
import com.garickbox.igruxa2.navigation.UiNavigator
import com.garickbox.igruxa2.GamePlatform
import com.garickbox.igruxa2.rom.RetroLibraryBridge
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.ui.retro.Ps1CoreChoice
import com.garickbox.igruxa2.ui.retro.RetroDiagnostics
import com.garickbox.igruxa2.ui.retro.RetroDisplayController

@Composable
fun Ps1GameMenuSheet(
    game: GameInfo,
    isHidden: Boolean,
    onPlay: () -> Unit,
    onToggleHidden: () -> Unit,
    onDismiss: () -> Unit,
    actionRow: @Composable (glyph: String, label: String, id: String, trailing: String?, onClick: () -> Unit) -> Unit,
) {
    val ctx = LocalContext.current
    val repo = remember { RetroRomRepository(ctx) }
    var tick by remember { mutableIntStateOf(0) }
    // igruxa_ui_v12: match per-game PS1 core, adaptive sheet height, PS1 BIOS only for PS1.
    val imported = remember(tick, game.uri) {
        RetroLibraryBridge.findMatchingRom(repo, repo.resolveDisplayName(game.uri), game.title, game.platform.consoleSystem())
    }
    val core = remember(tick, imported?.id) {
        if (game.platform == GamePlatform.PS1) Ps1AutoTune.effectiveCore(ctx, imported?.id)
        else RetroDiagnostics.getPs1CoreChoice(ctx)
    }
    val preset = remember(tick) { RetroDisplayController.getPreset(ctx) }
    val aspect = remember(tick) { RetroDisplayController.getAspect(ctx) }
    val shader = remember(tick) { RetroDisplayController.getShader(ctx) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = if (isLandscape) 390.dp else 540.dp).verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 32.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)))
            }
            Text(game.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp))
            Text("${game.platform.displayName} · ${game.extension.ifBlank { game.platform.shelfTitle }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))

            actionRow("▶", "Играть (${game.platform.shelfTitle})", "ps1-menu.play", null) { onDismiss(); onPlay() }
            if (game.platform == GamePlatform.PS1) {
                actionRow("⚙", "Ядро PS1", "ps1-menu.core", core.label) {
                    val next = if (core == Ps1CoreChoice.PCSX_REARMED && Ps1CoreChoice.SWANSTATION.available(ctx)) Ps1CoreChoice.SWANSTATION else Ps1CoreChoice.PCSX_REARMED
                    if (imported != null) Ps1AutoTune.switchCore(ctx, imported.id, next)
                    RetroDiagnostics.setPs1CoreChoice(ctx, next)
                    tick++
                    Toast.makeText(ctx, "Ядро: ${next.label}", Toast.LENGTH_SHORT).show()
                }
            }
            actionRow("⚡", "Режим движка", "ps1-menu.preset", preset.shortLabel) {
                val next = preset.next()
                RetroDisplayController.applyPresetToRetro(ctx, next)
                tick++
                Toast.makeText(ctx, "Пресет: ${next.label}", Toast.LENGTH_SHORT).show()
            }
            actionRow("📐", "Формат экрана", "ps1-menu.aspect", aspect.label) {
                val next = aspect.next()
                RetroDisplayController.setAspect(ctx, next)
                tick++
            }
            actionRow("🎨", "Фильтр изображения", "ps1-menu.shader", shader.label) {
                val next = shader.next()
                RetroDisplayController.setShader(ctx, next)
                tick++
            }
            if (game.platform == GamePlatform.PS1) {
                actionRow("📀", "PS1 BIOS", "ps1-menu.bios", null) {
                    onDismiss()
                    UiNavigator.navigate(AppRoute.BiosManager(game))
                }
            }
            actionRow(if (isHidden) "◍" else "🚫", if (isHidden) "Показать" else "Скрыть", "ps1-menu.hide", null) {
                onToggleHidden()
                onDismiss()
            }
            if (imported != null) {
                actionRow("🗑", "Удалить кэш ROM", "ps1-menu.delete", imported.formattedSize()) {
                    repo.deleteRom(imported.id)
                    tick++
                    Toast.makeText(ctx, "Удалено: ${imported.title}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

package com.garickbox.igruxa2.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.garickbox.igruxa2.input.Port1Priority
import com.garickbox.igruxa2.remoteplay.RemotePlayHost
import com.garickbox.igruxa2.remoteplay.TvStreamQuality
import com.garickbox.igruxa2.ui.remoteplay.PhoneStreamState
import com.garickbox.igruxa2.runtime.MainActivityRuntime
import com.garickbox.igruxa2.ui.engine.EnginePresetBridge

private data class DaisyPetal(
    val icon: String,
    val title: String,
    val subtitle: String,
    val accent: Color,
    val onSelect: () -> Unit,
)

@Composable
fun DaisyQuickMenuOverlay() {
    val shown by DaisyMenuController.visible
    val ctx = LocalContext.current
    val settings = InGameOverlay.settingsState.value
    val aspect = AspectMode.fromPs2Index(settings.output.aspectRatio)
    val tvShaderIdx = settings.graphics.tvShader.coerceIn(0, 7)
    val muted = settings.audio.audioMuted
    val ffOn = MainActivityRuntime.fastForwardToggleActive
    val port1 = Port1Priority.current.value
    val tvStreaming = RemotePlayHost.status.value !is RemotePlayHost.Status.Off
    val preset = EnginePresetBridge.currentPreset(ctx)
    val driverLabel = EnginePresetBridge.currentDriverLabel(ctx)

    val petals = listOf(
        DaisyPetal("💾", "Сохранить", "Слот ${MainActivityRuntime.currentSaveSlot.value}", Color(0xFF10B981)) {
            MainActivityRuntime.instance?.saveState()
            Toast.makeText(ctx, "Сохранено в слот ${MainActivityRuntime.currentSaveSlot.value}", Toast.LENGTH_SHORT).show()
            DaisyMenuController.close()
        },
        DaisyPetal("📂", "Загрузить", "Слот ${MainActivityRuntime.currentSaveSlot.value}", Color(0xFF3B82F6)) {
            MainActivityRuntime.instance?.loadState()
            DaisyMenuController.close()
        },
        DaisyPetal("🎨", "Фильтр HD/CRT", DaisyMenuController.shaderName(tvShaderIdx), Color(0xFFF59E0B)) {
            val next = (tvShaderIdx + 1) % 8
            val cur = InGameOverlay.settingsState.value
            InGameOverlay.saveSettings(cur.copy(graphics = cur.graphics.copy(tvShader = next)))
            Toast.makeText(ctx, "Фильтр: ${DaisyMenuController.shaderName(next)}", Toast.LENGTH_SHORT).show()
        },
        DaisyPetal("📐", "Формат экрана", aspect.label, Color(0xFF8B5CF6)) {
            val next = aspect.next()
            val cur = InGameOverlay.settingsState.value
            InGameOverlay.saveSettings(cur.copy(output = cur.output.copy(aspectRatio = next.ps2Index)))
            Toast.makeText(ctx, "Экран: ${next.label}", Toast.LENGTH_SHORT).show()
        },
        DaisyPetal("⚡", "Режим движка", preset.label, Color(0xFF0EA5E9)) {
            val msg = EnginePresetBridge.applyPs2Preset(ctx, preset.next())
            Toast.makeText(ctx, "Пресет: $msg", Toast.LENGTH_SHORT).show()
        },
        DaisyPetal("🧩", "Драйвер GPU", driverLabel, Color(0xFF22D3EE)) {
            val name = EnginePresetBridge.cyclePs2Driver(ctx)
            Toast.makeText(ctx, "Драйвер: $name", Toast.LENGTH_SHORT).show()
        },
        DaisyPetal(if (muted) "🔇" else "🔊", "Звук", if (muted) "Выключен" else "Включён", Color(0xFF06B6D4)) {
            val cur = InGameOverlay.settingsState.value
            InGameOverlay.saveSettings(cur.copy(audio = cur.audio.copy(audioMuted = !cur.audio.audioMuted)))
        },
        DaisyPetal("⏩", "Турбо (FF)", if (ffOn) "Включено" else "Обычная", Color(0xFFEC4899)) {
            MainActivityRuntime.instance?.toggleFastForward()
        },
        DaisyPetal("📺", if (tvStreaming) "ТВ Стрим (ON)" else "На ТВ (QR)", "Телефон → ТВ (WebRTC)", Color(0xFF14B8A6)) {
            DaisyMenuController.close()
            RemotePlayHost.startTvWifi(ctx)
            DaisyMenuController.tvPairingOpen.value = true
        },
        DaisyPetal("⚙", "Меню / Порты", port1.shortLabel, Color(0xFF64748B)) {
            DaisyMenuController.close()
            InGameOverlay.open()
        },
    )

    AnimatedVisibility(
        visible = shown,
        enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.92f, animationSpec = tween(160)),
        exit = fadeOut(tween(110)) + scaleOut(targetScale = 0.92f, animationSpec = tween(110)),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.68f)).clickable { DaisyMenuController.close() },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth(0.92f).clickable(enabled = false) {},
                shape = RoundedCornerShape(26.dp),
                color = Color(0xFF0F1623),
                border = BorderStroke(1.5.dp, Color(0xFF334155)),
                shadowElevation = 24.dp,
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("✿ Быстрая Ромашка — IGRUXA", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(MainActivityRuntime.currentGame.value?.title ?: "PS2 Игра", color = Color(0xFF94A3B8), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    for (row in 0 until 5) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (col in 0 until 2) {
                                val idx = row * 2 + col
                                val item = petals[idx]
                                val focused = DaisyMenuController.selectedIndex.intValue == idx
                                Surface(
                                    onClick = item.onSelect,
                                    modifier = Modifier.weight(1f).height(58.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (focused) item.accent.copy(alpha = 0.25f) else Color(0xFF1A2233),
                                    border = BorderStroke(if (focused) 2.dp else 1.dp, if (focused) item.accent else Color(0xFF283548)),
                                ) {
                                    Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(item.icon, fontSize = 18.sp)
                                        Column(Modifier.padding(start = 8.dp)) {
                                            Text(item.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(item.subtitle, color = Color(0xFF94A3B8), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    TvStreamQuality.ensureLoaded(ctx)
                    val tvPreset by TvStreamQuality.presetState
                    val tvFps by TvStreamQuality.fpsState
                    val phoneMode by PhoneStreamState.mode
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            onClick = {
                                val next = tvPreset.next()
                                RemotePlayHost.applyLiveQuality(ctx, next, tvFps, TvStreamQuality.bufferState.value)
                                Toast.makeText(ctx, "ТВ: ${next.label} · $tvFps FPS", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f).height(38.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF0F2942),
                            border = BorderStroke(1.dp, Color(0xFF0284C7)),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("📺 ${tvPreset.label} · ${tvFps}fps", color = Color(0xFFBAE6FD), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Surface(
                            onClick = {
                                PhoneStreamState.cycleMode()
                                Toast.makeText(ctx, "Экран: ${PhoneStreamState.mode.value.label}", Toast.LENGTH_SHORT).show()
                                if (tvStreaming) DaisyMenuController.close()
                            },
                            modifier = Modifier.weight(1f).height(38.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF172554),
                            border = BorderStroke(1.dp, Color(0xFF3B82F6)),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("📱 ${phoneMode.shortLabel}", color = Color(0xFFBFDBFE), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(onClick = { DaisyMenuController.close() }, modifier = Modifier.weight(1f).height(40.dp), shape = RoundedCornerShape(12.dp), color = Color(0xFF1E293B)) {
                            Box(contentAlignment = Alignment.Center) { Text("▶ Продолжить (B)", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                        }
                        Surface(onClick = { DaisyMenuController.close(); MainActivityRuntime.closeGame() }, modifier = Modifier.weight(1f).height(40.dp), shape = RoundedCornerShape(12.dp), color = Color(0xFF451A1A)) {
                            Box(contentAlignment = Alignment.Center) { Text("■ На главную", color = Color(0xFFFCA5A5), fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
            }
        }
    }
}

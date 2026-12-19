package com.garickbox.igruxa2.tv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun TvStatsCorner(
    visible: Boolean,
    statsText: String,
    modifier: Modifier = Modifier,
) {
    if (!visible || statsText.isBlank()) return
    Surface(
        modifier = modifier.padding(16.dp),
        shape = RoundedCornerShape(10.dp),
        color = Color.Black.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.65f)),
    ) {
        Text(
            text = statsText,
            color = Color(0xFFE0F2FE),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
fun TvHudPanel(
    visible: Boolean,
    preset: TvQualityPreset,
    fps: Int,
    zoomMode: TvZoomMode,
    bufferMode: TvBufferMode,
    shaderMode: TvShaderMode,
    shaderStrength: TvShaderStrength,
    showStats: Boolean,
    statsText: String,
    onSelectPreset: (TvQualityPreset) -> Unit,
    onToggleFps: () -> Unit,
    onCycleZoom: () -> Unit,
    onToggleBuffer: () -> Unit,
    onSelectShader: (TvShaderMode) -> Unit,
    onCycleStrength: () -> Unit,
    onToggleStats: () -> Unit,
    onClose: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val initialFocus = remember { FocusRequester() }
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { initialFocus.requestFocus() }
        }
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.74f)),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 820.dp).padding(16.dp),
                shape = RoundedCornerShape(22.dp),
                color = Color(0xFF0F1623),
                border = BorderStroke(1.5.dp, Color(0xFF38BDF8)),
            ) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "✿ IGRUXA TV · Поток и апскейл",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "Стрелки — выбор · OK — нажать · Back — скрыть",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp,
                    )
                    if (statsText.isNotBlank()) {
                        Text(statsText, color = Color(0xFF34D399), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    Text("Разрешение (управляет телефоном)", color = Color(0xFF94A3B8), fontSize = 12.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvQualityPreset.entries.forEach { item ->
                            TvHudChip(
                                text = item.label,
                                selected = item == preset,
                                accent = Color(0xFF0EA5E9),
                                onClick = { onSelectPreset(item) },
                            )
                        }
                    }
                    Text("Шейдер / апскейл на ТВ (GLES 2.0)", color = Color(0xFF94A3B8), fontSize = 12.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvShaderMode.entries.forEach { mode ->
                            TvHudChip(
                                text = mode.label,
                                selected = mode == shaderMode,
                                accent = Color(0xFF8B5CF6),
                                onClick = { onSelectShader(mode) },
                            )
                        }
                        TvHudChip(
                            text = "Сила: ${shaderStrength.label}",
                            selected = false,
                            accent = Color(0xFFF59E0B),
                            onClick = onCycleStrength,
                        )
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvHudChip("FPS: $fps", false, Color(0xFF38BDF8), onClick = onToggleFps)
                        TvHudChip("Экран: ${zoomMode.label}", false, Color(0xFF38BDF8), onClick = onCycleZoom)
                        TvHudChip("Буфер: ${bufferMode.label}", false, Color(0xFF14B8A6), onClick = onToggleBuffer)
                        TvHudChip(if (showStats) "Статы: ВКЛ" else "Статы: ВЫКЛ", showStats, Color(0xFF10B981), onClick = onToggleStats)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvHudChip(
                            text = "Скрыть",
                            selected = true,
                            accent = Color(0xFF10B981),
                            modifier = Modifier.focusRequester(initialFocus),
                            onClick = onClose,
                        )
                        TvHudChip(
                            text = "Отключиться",
                            selected = false,
                            accent = Color(0xFFEF4444),
                            onClick = onDisconnect,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvHudChip(
    text: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> accent.copy(alpha = 0.42f)
        selected -> accent.copy(alpha = 0.24f)
        else -> Color(0xFF1E293B)
    }
    val border = when {
        focused -> BorderStroke(3.dp, Color.White)
        selected -> BorderStroke(1.5.dp, accent)
        else -> BorderStroke(1.dp, Color(0xFF475569))
    }
    Surface(
        onClick = onClick,
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = border,
    ) {
        Text(
            text = text,
            color = Color.White,
            fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Medium,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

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
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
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
                    if (statsText.isNotBlank()) {
                        Text(statsText, color = Color(0xFF34D399), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    Text("Разрешение (управляет телефоном)", color = Color(0xFF94A3B8), fontSize = 12.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvQualityPreset.entries.forEach { item ->
                            if (item == preset) {
                                Button(onClick = { onSelectPreset(item) }) { Text(item.label, fontWeight = FontWeight.Bold) }
                            } else {
                                OutlinedButton(onClick = { onSelectPreset(item) }) { Text(item.label) }
                            }
                        }
                    }
                    Text("Шейдер / апскейл на ТВ (GLES 2.0)", color = Color(0xFF94A3B8), fontSize = 12.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvShaderMode.entries.forEach { mode ->
                            if (mode == shaderMode) {
                                Button(onClick = { onSelectShader(mode) }) { Text(mode.label, fontWeight = FontWeight.Bold) }
                            } else {
                                OutlinedButton(onClick = { onSelectShader(mode) }) { Text(mode.label) }
                            }
                        }
                        OutlinedButton(onClick = onCycleStrength) { Text("Сила: ${shaderStrength.label}") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onToggleFps) { Text("FPS: $fps") }
                        OutlinedButton(onClick = onCycleZoom) { Text("Экран: ${zoomMode.label}") }
                        OutlinedButton(onClick = onToggleBuffer) { Text("Буфер: ${bufferMode.label}") }
                        OutlinedButton(onClick = onToggleStats) { Text(if (showStats) "Статы: ВКЛ" else "Статы: ВЫКЛ") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onClose) { Text("Скрыть") }
                        OutlinedButton(onClick = onDisconnect) { Text("Отключиться") }
                    }
                }
            }
        }
    }
}

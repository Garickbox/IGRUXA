package com.garickbox.igruxa2.ui.tv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun TvDaisyOverlay(
    visible: Boolean,
    fillScreen: Boolean,
    onToggleFill: () -> Unit,
    onCloseOverlay: () -> Unit,
    onDisconnect: () -> Unit,
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)), contentAlignment = Alignment.Center) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xFF0F1623),
                border = BorderStroke(1.5.dp, Color(0xFF38BDF8)),
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("📺 IGRUXA 2.0 · ТВ Режим (Только экран + звук)", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("Управление игрой остаётся на телефоне", color = Color(0xFF94A3B8))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = onToggleFill) { Text(if (fillScreen) "Режим 16:9 / Fit" else "На весь экран") }
                        Button(onClick = onCloseOverlay) { Text("Скрыть") }
                        OutlinedButton(onClick = onDisconnect) { Text("Отключиться") }
                    }
                }
            }
        }
    }
}

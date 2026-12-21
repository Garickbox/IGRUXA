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
fun TvDaisyOverlay(
    visible: Boolean,
    fillScreen: Boolean,
    hostLabel: String,
    onToggleFill: () -> Unit,
    onCloseOverlay: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val initialFocus = remember { FocusRequester() }
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { initialFocus.requestFocus() }
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.68f)), contentAlignment = Alignment.Center) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xFF0F1623),
                border = BorderStroke(1.5.dp, Color(0xFF38BDF8)),
            ) {
                Column(
                    Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("📺 IGRUXA · ТВ Режим ($hostLabel)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("Управление игрой остаётся на телефоне · OK — выбрать, Back — скрыть", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvOverlayButton(
                            // igruxa_ui_v12: show the actual active mode clearly.
                            text = if (fillScreen) "Режим: Во весь экран" else "Режим: Fit (4:3 / 16:9)",
                            accent = Color(0xFF38BDF8),
                            onClick = onToggleFill,
                        )
                        TvOverlayButton(
                            text = "Скрыть",
                            accent = Color(0xFF10B981),
                            modifier = Modifier.focusRequester(initialFocus),
                            onClick = onCloseOverlay,
                        )
                        TvOverlayButton(
                            text = "Отключиться",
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
private fun TvOverlayButton(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        shape = RoundedCornerShape(14.dp),
        color = if (focused) accent.copy(alpha = 0.30f) else Color(0xFF1E293B),
        border = BorderStroke(if (focused) 3.dp else 1.dp, if (focused) accent else Color(0xFF475569)),
    ) {
        Text(
            text = text,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}

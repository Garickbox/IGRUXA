package com.garickbox.igruxa2.ui.remoteplay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.garickbox.igruxa2.remoteplay.RemotePlayHost
import com.garickbox.igruxa2.ui.DaisyMenuController

@Composable
fun TvPairingHostOverlay() {
    val open by DaisyMenuController.tvPairingOpen
    val status by RemotePlayHost.status
    val qrUri by RemotePlayHost.tvPairingUri
    val ctx = LocalContext.current

    AnimatedVisibility(visible = open, enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.72f))
                .clickable { DaisyMenuController.tvPairingOpen.value = false },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(0.9f).clickable(enabled = false) {},
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF0F1623),
                border = BorderStroke(1.5.dp, Color(0xFF14B8A6)),
            ) {
                Column(
                    Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("📺 Трансляция на ТВ (WebRTC 60 FPS)", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Геймпад остаётся на телефоне — ТВ работает только как экран и звук.", color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall)

                    qrUri?.let { uri ->
                        val bmp = remember(uri) { QRCodeGenerator.generateBitmap(uri, 420) }
                        if (bmp != null) {
                            Image(bmp.asImageBitmap(), contentDescription = "QR", modifier = Modifier.size(190.dp))
                        }
                        Text(uri, color = Color(0xFF5EEAD4), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                    }

                    val statusText = when (val s = status) {
                        is RemotePlayHost.Status.Waiting -> "Ожидание Android TV по Wi-Fi: ${s.address ?: "..."}"
                        is RemotePlayHost.Status.Connecting -> "Подключение к ТВ: ${s.viewer}..."
                        is RemotePlayHost.Status.Playing -> "✓ Стрим идёт на ТВ: ${s.viewer}"
                        is RemotePlayHost.Status.Failed -> "Ошибка: ${s.message}"
                        else -> "Сервер остановлен"
                    }
                    Text(statusText, color = Color.White, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        qrUri?.let { uri ->
                            OutlinedButton(onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("igruxa-tv", uri))
                                Toast.makeText(ctx, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
                            }) { Text("Копировать") }
                        }
                        Button(onClick = { DaisyMenuController.tvPairingOpen.value = false }) { Text("Свернуть") }
                        OutlinedButton(onClick = {
                            RemotePlayHost.stop()
                            DaisyMenuController.tvPairingOpen.value = false
                        }) { Text("Стоп") }
                    }
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}

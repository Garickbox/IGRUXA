package com.garickbox.igruxa2.ui.tv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.garickbox.igruxa2.remoteplay.HostBrowser
import com.garickbox.igruxa2.remoteplay.RemotePlayHostInfo
import com.garickbox.igruxa2.remoteplay.RemotePlayProtocol
import com.garickbox.igruxa2.remoteplay.TvProtocol
import com.garickbox.igruxa2.ui.common.detachedFromParent

class TvClientActivity : ComponentActivity() {
    private val videoView = mutableStateOf<View?>(null)
    private val videoAspect = mutableFloatStateOf(16f / 9f)
    private val fillScreen = mutableStateOf(false)
    private val hudVisible = mutableStateOf(false)
    private val connectedHost = mutableStateOf<String?>(null)
    private val statusText = mutableStateOf("Поиск телефона с IGRUXA 2.0 в локальной сети...")
    private var session: TvStreamSession? = null
    private var swallowUpKeyCode: Int = KeyEvent.KEYCODE_UNKNOWN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handleIncomingIntent(intent)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val hostName = connectedHost.value
                val view = videoView.value
                if (hostName != null && view != null) {
                    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        val containerRatio = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else (16f / 9f)
                        val targetRatio = videoAspect.floatValue.coerceIn(0.5f, 3.0f)
                        val mod = if (fillScreen.value) Modifier.fillMaxSize()
                        else Modifier.aspectRatio(targetRatio, matchHeightConstraintsFirst = containerRatio > targetRatio)
                        AndroidView(
                            factory = {
                                view.detachedFromParent().also {
                                    it.isFocusable = false
                                    it.isFocusableInTouchMode = false
                                }
                            },
                            modifier = mod,
                        )
                        TvDaisyOverlay(
                            visible = hudVisible.value,
                            fillScreen = fillScreen.value,
                            hostLabel = hostName,
                            onToggleFill = { fillScreen.value = !fillScreen.value },
                            onCloseOverlay = { hudVisible.value = false },
                            onDisconnect = { disconnectStream() },
                        )
                    }
                } else {
                    TvLobbyScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val raw = intent?.dataString ?: return
        val target = TvProtocol.parsePairingUri(raw) ?: return
        connectToHost(target.host, target.port, target.token, target.game.ifBlank { target.host })
    }

    private fun connectToHost(host: String, port: Int, token: String, label: String) {
        disconnectStream()
        session = TvStreamSession(
            context = this,
            onStatus = { statusText.value = it },
            onVideoView = { videoView.value = it },
            onAspect = { videoAspect.floatValue = it },
            onConnectedHost = { connectedHost.value = it },
        ).also { it.connect(host, port, token, label) }
    }

    private fun disconnectStream() {
        session?.close()
        session = null
        hudVisible.value = false
    }

    @Composable
    private fun TvLobbyScreen() {
        var hosts by remember { mutableStateOf<List<RemotePlayHostInfo>>(emptyList()) }
        var manualAddress by remember { mutableStateOf("") }
        DisposableEffect(Unit) {
            val browser = HostBrowser(this@TvClientActivity, serviceType = TvProtocol.SERVICE_TYPE) { hosts = it }
            browser.start()
            onDispose { browser.stop() }
        }
        Box(Modifier.fillMaxSize().background(Color(0xFF0A0F1A)), contentAlignment = Alignment.Center) {
            Surface(
                Modifier.widthIn(max = 640.dp).fillMaxWidth(0.88f),
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF111827),
                border = BorderStroke(1.dp, Color(0xFF1E293B)),
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("📺 IGRUXA 2.0 TV Receiver", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                    Text(statusText.value, color = Color(0xFF38BDF8))
                    if (hosts.isEmpty()) {
                        Text("Откройте на телефоне: Пауза → «Стрим на ТВ (QR-код)» или введите IP вручную.", color = Color(0xFF94A3B8))
                    } else {
                        hosts.forEach { h ->
                            Surface(
                                onClick = { connectToHost(h.address, h.port, "", h.name) },
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0xFF1E293B),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column {
                                        Text("${h.name} · ${h.game}", color = Color.White, fontWeight = FontWeight.Bold)
                                        Text("${h.address}:${h.port}", color = Color(0xFF94A3B8))
                                    }
                                    Text("Подключиться ▶", color = Color(0xFF34D399), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = manualAddress,
                            onValueChange = { manualAddress = it },
                            placeholder = { Text("IP телефона, напр. 192.168.1.45") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(enabled = manualAddress.isNotBlank(), onClick = {
                            val parts = manualAddress.trim().split(":")
                            connectToHost(parts[0], parts.getOrNull(1)?.toIntOrNull() ?: RemotePlayProtocol.PORT, "", parts[0])
                        }) { Text("Подключить") }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (connectedHost.value != null) {
            val kc = event.keyCode
            if (event.action == KeyEvent.ACTION_UP && kc == swallowUpKeyCode) {
                swallowUpKeyCode = KeyEvent.KEYCODE_UNKNOWN
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (TvInputHandler.resolve(kc, hudVisible.value)) {
                    TvInputHandler.Action.OPEN_HUD -> { hudVisible.value = true; swallowUpKeyCode = kc; return true }
                    TvInputHandler.Action.CLOSE_HUD -> { hudVisible.value = false; swallowUpKeyCode = kc; return true }
                    TvInputHandler.Action.CYCLE_ASPECT -> { fillScreen.value = !fillScreen.value; swallowUpKeyCode = kc; return true }
                    TvInputHandler.Action.NONE -> {}
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        disconnectStream()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, TvClientActivity::class.java))
        }
    }
}

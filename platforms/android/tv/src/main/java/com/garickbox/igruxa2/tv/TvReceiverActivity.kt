package com.garickbox.igruxa2.tv

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.SurfaceViewRenderer

class TvReceiverActivity : ComponentActivity() {
    private val videoView = mutableStateOf<SurfaceViewRenderer?>(null)
    private val connectedHost = mutableStateOf<String?>(null)
    private val zoomMode = mutableStateOf(TvZoomMode.FIT)
    private val preset = mutableStateOf(TvQualityPreset.P720)
    private val fps = mutableStateOf(60)
    private val bufferMode = mutableStateOf(TvBufferMode.LOW_LATENCY)
    private val shaderMode = mutableStateOf(TvShaderMode.OFF)
    private val shaderStrength = mutableStateOf(TvShaderStrength.MED)
    private val showStats = mutableStateOf(false)

    private fun currentSettings(): TvSettings = TvSettings(
        preset = preset.value,
        fps = fps.value,
        zoom = zoomMode.value,
        buffer = bufferMode.value,
        shader = shaderMode.value,
        strength = shaderStrength.value,
        showStats = showStats.value,
    )

    private fun persistSettings() { TvPrefs.save(this, currentSettings()) }
    private val statsText = mutableStateOf("")
    private val hudVisible = mutableStateOf(false)
    private val statusText = mutableStateOf("Поиск телефона с IGRUXA 2.0 в Wi-Fi...")
    private var session: TvRtcSession? = null
    private var swallowUpKeyCode: Int = KeyEvent.KEYCODE_UNKNOWN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val saved = TvPrefs.load(this)
        preset.value = saved.preset
        fps.value = saved.fps
        zoomMode.value = saved.zoom
        bufferMode.value = saved.buffer
        shaderMode.value = saved.shader
        shaderStrength.value = saved.strength
        showStats.value = saved.showStats
        handleIntent(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val host by connectedHost
                val view = videoView.value
                if (host != null && view != null) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        AndroidView(
                            factory = {
                                (view.parent as? ViewGroup)?.removeView(view)
                                view.isFocusable = false
                                view.isFocusableInTouchMode = false
                                view
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                        TvStatsCorner(
                            visible = showStats.value && !hudVisible.value,
                            statsText = statsText.value,
                            modifier = Modifier.align(Alignment.TopStart),
                        )
                        TvHudPanel(
                            visible = hudVisible.value,
                            preset = preset.value,
                            fps = fps.value,
                            zoomMode = zoomMode.value,
                            bufferMode = bufferMode.value,
                            shaderMode = shaderMode.value,
                            shaderStrength = shaderStrength.value,
                            showStats = showStats.value,
                            statsText = statsText.value,
                            onSelectPreset = { p ->
                                preset.value = p
                                persistSettings()
                                session?.sendQuality(p, fps.value, bufferMode.value)
                            },
                            onToggleFps = {
                                val next = if (fps.value == 60) 30 else 60
                                fps.value = next
                                persistSettings()
                                session?.sendQuality(preset.value, next, bufferMode.value)
                            },
                            onCycleZoom = {
                                val next = zoomMode.value.next()
                                zoomMode.value = next
                                persistSettings()
                                session?.setZoomMode(next)
                            },
                            onToggleBuffer = {
                                val next = bufferMode.value.next()
                                bufferMode.value = next
                                persistSettings()
                                session?.setBufferMode(next)
                            },
                            onSelectShader = { mode ->
                                shaderMode.value = mode
                                persistSettings()
                                session?.setShader(mode, shaderStrength.value)
                            },
                            onCycleStrength = {
                                val next = shaderStrength.value.next()
                                shaderStrength.value = next
                                persistSettings()
                                session?.setShader(shaderMode.value, next)
                            },
                            onToggleStats = {
                                showStats.value = !showStats.value
                                persistSettings()
                            },
                            onClose = { hudVisible.value = false },
                            onDisconnect = { disconnect() },
                        )
                    }
                } else {
                    TvLobby()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val raw = intent?.dataString ?: return
        val target = TvProtocol.parsePairingUri(raw) ?: return
        connect(target.host, target.port, target.token, target.game.ifBlank { target.host })
    }

    private fun connect(host: String, port: Int, token: String, label: String) {
        disconnect()
        session = TvRtcSession(
            context = this,
            onStatus = { statusText.value = it },
            onVideoView = { videoView.value = it },
            onConnectedHost = { connectedHost.value = it },
            onStats = { statsText.value = it },
            initial = currentSettings(),
        ).also { it.connect(host, port, token, label) }
    }

    private fun disconnect() {
        session?.close()
        session = null
        hudVisible.value = false
    }

    @Composable
    private fun TvLobby() {
        var hosts by remember { mutableStateOf<List<TvHostInfo>>(emptyList()) }
        var manualIp by remember { mutableStateOf("") }
        DisposableEffect(Unit) {
            val browser = TvHostBrowser(this@TvReceiverActivity) { hosts = it }
            browser.start()
            onDispose { browser.stop() }
        }
        Box(Modifier.fillMaxSize().background(Color(0xFF0A0F1A)), contentAlignment = Alignment.Center) {
            Surface(
                Modifier.widthIn(max = 680.dp).fillMaxWidth(0.88f),
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF111827),
                border = BorderStroke(1.dp, Color(0xFF1E293B)),
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("📺 IGRUXA TV · Приёмник (32/64-bit)", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                    Text(statusText.value, color = Color(0xFF38BDF8))
                    if (hosts.isEmpty()) {
                        Text("На телефоне откройте игру → Пауза → «Стрим на ТВ», либо введите IP телефона ниже.", color = Color(0xFF94A3B8))
                    } else {
                        hosts.forEach { h ->
                            Surface(
                                onClick = { connect(h.address, h.port, "", h.name) },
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
                            value = manualIp,
                            onValueChange = { manualIp = it },
                            placeholder = { Text("IP телефона, напр. 192.168.1.45") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(enabled = manualIp.isNotBlank(), onClick = {
                            val parts = manualIp.trim().split(":")
                            connect(parts[0], parts.getOrNull(1)?.toIntOrNull() ?: TvProtocol.PORT, "", parts[0])
                        }) { Text("Подключить") }
                    }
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
                if (hudVisible.value) {
                    when (kc) {
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE,
                        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> {
                            hudVisible.value = false
                            swallowUpKeyCode = kc
                            return true
                        }
                        KeyEvent.KEYCODE_MEDIA_TOP_MENU, KeyEvent.KEYCODE_GUIDE -> {
                            val next = zoomMode.value.next()
                            zoomMode.value = next
                            persistSettings()
                            session?.setZoomMode(next)
                            swallowUpKeyCode = kc
                            return true
                        }
                    }
                    // Let DPAD arrows / OK / ENTER pass straight to Compose TvHudPanel buttons
                    return super.dispatchKeyEvent(event)
                }
                when (kc) {
                    KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO,
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                        hudVisible.value = true
                        swallowUpKeyCode = kc
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_TOP_MENU, KeyEvent.KEYCODE_GUIDE -> {
                        val next = zoomMode.value.next()
                        zoomMode.value = next
                        persistSettings()
                        session?.setZoomMode(next)
                        swallowUpKeyCode = kc
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }
}

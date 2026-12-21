package com.garickbox.igruxa2.ui.remoteplay

import android.app.Activity
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.garickbox.igruxa2.remoteplay.RemotePlayCore
import com.garickbox.igruxa2.remoteplay.RemotePlayHost
import com.garickbox.igruxa2.ui.DaisyMenuController
import kotlinx.coroutines.delay

enum class PhoneScreenMode(val label: String, val shortLabel: String) {
    NORMAL("Игра + кнопки", "Игра"),
    GAMEPAD_ONLY("Только геймпад (OLED)", "Геймпад"),
    BLACK_OFF("Чёрный экран (OLED)", "Чёрный");

    fun next(): PhoneScreenMode = entries[(entries.indexOf(this) + 1) % entries.size]
}

object PhoneStreamState {
    val mode = mutableStateOf(PhoneScreenMode.NORMAL)

    fun cycleMode() {
        mode.value = mode.value.next()
    }

    fun reset() {
        mode.value = PhoneScreenMode.NORMAL
    }
}

@Composable
fun PhoneStreamScreenOverlay() {
    val status by RemotePlayHost.status
    val mode by PhoneStreamState.mode
    val streaming = status !is RemotePlayHost.Status.Off
    val ctx = LocalContext.current
    val activity = ctx as? Activity

    LaunchedEffect(streaming) {
        if (!streaming && mode != PhoneScreenMode.NORMAL) {
            PhoneStreamState.reset()
        }
    }

    DisposableEffect(mode, streaming) {
        val window = activity?.window
        val prev = window?.attributes?.screenBrightness ?: -1f
        if (streaming && mode == PhoneScreenMode.BLACK_OFF && window != null) {
            val attrs = window.attributes
            attrs.screenBrightness = 0.01f
            window.attributes = attrs
        }
        onDispose {
            if (window != null && mode == PhoneScreenMode.BLACK_OFF) {
                val attrs = window.attributes
                attrs.screenBrightness = if (prev >= 0f) prev else -1f
                window.attributes = attrs
            }
        }
    }

    if (!streaming || mode == PhoneScreenMode.NORMAL) return

    when (mode) {
        PhoneScreenMode.BLACK_OFF -> BlackScreenOverlay(
            onWake = { PhoneStreamState.mode.value = PhoneScreenMode.NORMAL },
        )
        PhoneScreenMode.GAMEPAD_ONLY -> OledGamepadOverlay(
            onSetMode = { PhoneStreamState.mode.value = it },
            onMenu = { DaisyMenuController.open() },
        )
        PhoneScreenMode.NORMAL -> Unit
    }
}

@Composable
private fun BlackScreenOverlay(onWake: () -> Unit) {
    var showHint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(2800)
        showHint = false
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onWake() })
            },
        contentAlignment = Alignment.Center,
    ) {
        if (showHint) {
            Text(
                text = "Экран выключен · Двойной тап — вернуть",
                color = Color(0xFF475569),
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun OledGamepadOverlay(
    onSetMode: (PhoneScreenMode) -> Unit,
    onMenu: () -> Unit,
) {
    Box(
        // igruxa_ui_v12: respect display cutouts/gesture bars and prevent top bar collision.
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PadKeyButton("L2", KeyEvent.KEYCODE_BUTTON_L2, width = 62.dp, height = 38.dp)
                PadKeyButton("L1", KeyEvent.KEYCODE_BUTTON_L1, width = 62.dp, height = 38.dp)
            }
            Row(
                modifier = Modifier.weight(1f, fill = false).padding(horizontal = 6.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ModeChip("Игра") { onSetMode(PhoneScreenMode.NORMAL) }
                ModeChip("Чёрный") { onSetMode(PhoneScreenMode.BLACK_OFF) }
                ModeChip("✿") { onMenu() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PadKeyButton("R1", KeyEvent.KEYCODE_BUTTON_R1, width = 62.dp, height = 38.dp)
                PadKeyButton("R2", KeyEvent.KEYCODE_BUTTON_R2, width = 62.dp, height = 38.dp)
            }
        }

        // Left: D-Pad
        Column(
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp, top = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PadKeyButton("▲", KeyEvent.KEYCODE_DPAD_UP, width = 64.dp, height = 58.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                PadKeyButton("◀", KeyEvent.KEYCODE_DPAD_LEFT, width = 64.dp, height = 58.dp)
                Spacer(Modifier.size(46.dp))
                PadKeyButton("▶", KeyEvent.KEYCODE_DPAD_RIGHT, width = 64.dp, height = 58.dp)
            }
            PadKeyButton("▼", KeyEvent.KEYCODE_DPAD_DOWN, width = 64.dp, height = 58.dp)
        }

        // Center: Select / Start
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PadKeyButton("SELECT", KeyEvent.KEYCODE_BUTTON_SELECT, width = 76.dp, height = 34.dp, fontSize = 10)
            PadKeyButton("START", KeyEvent.KEYCODE_BUTTON_START, width = 76.dp, height = 34.dp, fontSize = 10)
        }

        // Right: Face buttons
        Column(
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp, top = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PadKeyButton("△", KeyEvent.KEYCODE_BUTTON_Y, width = 60.dp, height = 56.dp, round = true, accent = Color(0xFF10B981))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                PadKeyButton("□", KeyEvent.KEYCODE_BUTTON_X, width = 60.dp, height = 56.dp, round = true, accent = Color(0xFFEC4899))
                Spacer(Modifier.size(46.dp))
                PadKeyButton("○", KeyEvent.KEYCODE_BUTTON_B, width = 60.dp, height = 56.dp, round = true, accent = Color(0xFFEF4444))
            }
            PadKeyButton("✕", KeyEvent.KEYCODE_BUTTON_A, width = 60.dp, height = 56.dp, round = true, accent = Color(0xFF38BDF8))
        }
    }
}

@Composable
private fun ModeChip(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF111827),
        border = BorderStroke(1.dp, Color(0xFF334155)),
    ) {
        Text(
            text = text,
            color = Color(0xFFCBD5E1),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PadKeyButton(
    label: String,
    keyCode: Int,
    width: androidx.compose.ui.unit.Dp,
    height: androidx.compose.ui.unit.Dp,
    round: Boolean = false,
    accent: Color = Color(0xFF64748B),
    fontSize: Int = 15,
) {
    var pressed by remember { mutableStateOf(false) }
    val shape = if (round) CircleShape else RoundedCornerShape(14.dp)
    Surface(
        modifier = Modifier
            .width(width)
            .height(height)
            .pointerInteropFilter { ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                        if (!pressed) {
                            pressed = true
                            RemotePlayCore.setPadButton(0, keyCode, 0, true)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                        if (pressed) {
                            pressed = false
                            RemotePlayCore.setPadButton(0, keyCode, 0, false)
                        }
                        true
                    }
                    else -> true
                }
            },
        shape = shape,
        color = if (pressed) accent.copy(alpha = 0.40f) else Color(0xFF0A0E17),
        border = BorderStroke(if (pressed) 2.dp else 1.dp, if (pressed) accent else accent.copy(alpha = 0.45f)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                color = if (pressed) Color.White else accent.copy(alpha = 0.9f),
                fontSize = fontSize.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

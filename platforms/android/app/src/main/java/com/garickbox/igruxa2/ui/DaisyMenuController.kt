package com.garickbox.igruxa2.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.garickbox.igruxa2.remoteplay.RemotePlayHost
import com.garickbox.igruxa2.runtime.MainActivityRuntime

enum class AspectMode(val ps2Index: Int, val label: String) {
    AUTO(1, "Авто (4:3 / 3:2)"),
    RATIO_4_3(2, "4:3 Классика"),
    RATIO_16_9(3, "16:9 Широкий"),
    STRETCH(0, "На весь экран");

    fun next(): AspectMode = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromPs2Index(idx: Int): AspectMode = entries.firstOrNull { it.ps2Index == idx } ?: AUTO
    }
}

object DaisyMenuController {
    val visible = mutableStateOf(false)
    val selectedIndex = mutableIntStateOf(0)
    val tvPairingOpen = mutableStateOf(false)

    private val shaderLabels = listOf(
        "Выкл (Оригинал)",
        "Scanline ЭЛТ",
        "Diagonal CRT",
        "Tri CRT",
        "Wave",
        "Lottes CRT",
        "4×RGSS HD",
        "NxAGSS HD",
    )

    fun open() {
        selectedIndex.intValue = 0
        visible.value = true
    }

    fun close() {
        visible.value = false
    }

    fun toggle() {
        if (visible.value) close() else open()
    }

    fun move(dx: Int, dy: Int) {
        val total = 8
        val cur = selectedIndex.intValue
        val next = when {
            dx > 0 -> (cur + 1) % total
            dx < 0 -> (cur - 1 + total) % total
            dy > 0 -> (cur + 2) % total
            dy < 0 -> (cur - 2 + total) % total
            else -> cur
        }
        selectedIndex.intValue = next
    }

    fun shaderName(idx: Int): String = shaderLabels.getOrElse(idx.coerceIn(0, shaderLabels.lastIndex)) { "Шейдер #$idx" }
}

fun confirmDaisySelected() {
    when (DaisyMenuController.selectedIndex.intValue) {
        0 -> { MainActivityRuntime.instance?.saveState(); DaisyMenuController.close() }
        1 -> { MainActivityRuntime.instance?.loadState(); DaisyMenuController.close() }
        2 -> {
            val cur = InGameOverlay.settingsState.value
            val next = (cur.graphics.tvShader + 1) % 8
            InGameOverlay.saveSettings(cur.copy(graphics = cur.graphics.copy(tvShader = next)))
        }
        3 -> {
            val cur = InGameOverlay.settingsState.value
            val next = AspectMode.fromPs2Index(cur.output.aspectRatio).next()
            InGameOverlay.saveSettings(cur.copy(output = cur.output.copy(aspectRatio = next.ps2Index)))
        }
        4 -> {
            val cur = InGameOverlay.settingsState.value
            InGameOverlay.saveSettings(cur.copy(audio = cur.audio.copy(audioMuted = !cur.audio.audioMuted)))
        }
        5 -> MainActivityRuntime.instance?.toggleFastForward()
        6 -> {
            DaisyMenuController.close()
            MainActivityRuntime.instance?.let { RemotePlayHost.startTvWifi(it) }
            DaisyMenuController.tvPairingOpen.value = true
        }
        7 -> {
            DaisyMenuController.close()
            InGameOverlay.open()
        }
    }
}

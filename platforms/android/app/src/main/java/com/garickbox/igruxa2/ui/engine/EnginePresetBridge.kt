package com.garickbox.igruxa2.ui.engine

import android.content.Context
import com.garickbox.igruxa2.CustomDriver
import com.garickbox.igruxa2.ui.InGameOverlay
import com.garickbox.igruxa2.ui.retro.EnginePreset
import com.garickbox.igruxa2.ui.retro.RetroDisplayController

object EnginePresetBridge {
    fun currentPreset(context: Context): EnginePreset = RetroDisplayController.getPreset(context)

    fun currentDriverLabel(context: Context): String {
        val id = InGameOverlay.settingsState.value.output.customDriverId
        if (id.isBlank()) return "Системный"
        return CustomDriver.listInstalled(context).firstOrNull { it.id == id }?.name ?: "Кастомный"
    }

    fun applyPs2Preset(context: Context, preset: EnginePreset): String {
        RetroDisplayController.setPreset(context, preset)
        val cur = InGameOverlay.settingsState.value
        val customDriver = CustomDriver.listInstalled(context).firstOrNull()?.id.orEmpty()
        val next = when (preset) {
            EnginePreset.BALANCED -> cur.copy(
                output = cur.output.copy(upscaleFloat = 1.0f, renderer = "vulkan", customDriverId = ""),
                cpu = cur.cpu.copy(eeCycleRate = 0, eeCycleSkip = 0),
                frameLimit = cur.frameLimit.copy(frameSkip = 0),
                graphics = cur.graphics.copy(fxaa = false, tvShader = 0),
            )
            EnginePreset.GRAPHICS -> cur.copy(
                output = cur.output.copy(
                    upscaleFloat = 2.0f,
                    renderer = "vulkan",
                    customDriverId = customDriver.ifBlank { cur.output.customDriverId },
                ),
                cpu = cur.cpu.copy(eeCycleRate = 0, eeCycleSkip = 0),
                frameLimit = cur.frameLimit.copy(frameSkip = 0),
                graphics = cur.graphics.copy(fxaa = true, tvShader = 6),
            )
            EnginePreset.PERFORMANCE -> cur.copy(
                output = cur.output.copy(
                    upscaleFloat = 0.75f,
                    renderer = "vulkan",
                    customDriverId = customDriver.ifBlank { cur.output.customDriverId },
                ),
                cpu = cur.cpu.copy(eeCycleRate = -1, eeCycleSkip = 1),
                frameLimit = cur.frameLimit.copy(frameSkip = 1),
                graphics = cur.graphics.copy(fxaa = false, tvShader = 0),
            )
        }
        InGameOverlay.saveSettings(next)
        val drvNote = if (next.output.customDriverId.isNotBlank()) " + драйвер" else " (сист. драйвер)"
        return "${preset.label}$drvNote"
    }

    fun cyclePs2Driver(context: Context): String {
        val installed = CustomDriver.listInstalled(context)
        if (installed.isEmpty()) return "Кастомные драйверы не установлены"
        val cur = InGameOverlay.settingsState.value
        val curId = cur.output.customDriverId
        val nextId = if (curId.isBlank()) {
            installed.first().id
        } else {
            val idx = installed.indexOfFirst { it.id == curId }
            if (idx == -1 || idx == installed.lastIndex) "" else installed[idx + 1].id
        }
        InGameOverlay.saveSettings(cur.copy(output = cur.output.copy(customDriverId = nextId)))
        return if (nextId.isBlank()) "Системный" else installed.firstOrNull { it.id == nextId }?.name ?: nextId
    }
}

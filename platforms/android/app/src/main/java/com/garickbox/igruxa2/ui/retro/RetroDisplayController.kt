package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.graphics.RectF
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.ShaderConfig

enum class RetroAspectMode(val id: String, val label: String, val ratio: Float?) {
    FULLSCREEN("full", "Весь экран", null),
    RATIO_16_9("16_9", "16:9 Широкий", 16f / 9f),
    RATIO_4_3("4_3", "4:3 Классика", 4f / 3f),
    AUTO("auto", "Авто (4:3)", 4f / 3f);

    fun next(): RetroAspectMode = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromId(id: String?): RetroAspectMode = entries.firstOrNull { it.id == id } ?: FULLSCREEN
    }
}

enum class RetroShaderMode(val id: String, val label: String) {
    OFF("off", "Выкл"),
    SHARP("sharp", "Sharp чётко"),
    LCD("lcd", "LCD пиксели"),
    CRT("crt", "CRT ЭЛТ"),
    CUT3("cut3", "CUT3 HD");

    fun toConfig(): ShaderConfig = when (this) {
        OFF -> ShaderConfig.Default
        SHARP -> ShaderConfig.Sharp
        LCD -> ShaderConfig.LCD
        CRT -> ShaderConfig.CRT
        CUT3 -> ShaderConfig.CUT3()
    }

    fun next(): RetroShaderMode = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromId(id: String?): RetroShaderMode = entries.firstOrNull { it.id == id } ?: SHARP
    }
}

enum class EnginePreset(val id: String, val label: String, val shortLabel: String) {
    BALANCED("balanced", "Баланс", "Баланс"),
    GRAPHICS("graphics", "Графика (HD + драйвер)", "Графика"),
    PERFORMANCE("perf", "Производительность", "Скорость");

    fun next(): EnginePreset = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromId(id: String?): EnginePreset = entries.firstOrNull { it.id == id } ?: BALANCED
    }
}

object RetroDisplayController {
    private const val PREFS = "igruxa_retro_display"
    private const val KEY_ASPECT = "aspect_mode"
    private const val KEY_SHADER = "shader_mode"
    private const val KEY_PRESET = "engine_preset"

    fun getAspect(context: Context): RetroAspectMode =
        RetroAspectMode.fromId(prefs(context).getString(KEY_ASPECT, null))

    fun setAspect(context: Context, mode: RetroAspectMode) {
        prefs(context).edit().putString(KEY_ASPECT, mode.id).apply()
    }

    fun getShader(context: Context): RetroShaderMode =
        RetroShaderMode.fromId(prefs(context).getString(KEY_SHADER, null))

    fun setShader(context: Context, mode: RetroShaderMode) {
        prefs(context).edit().putString(KEY_SHADER, mode.id).apply()
    }

    fun getPreset(context: Context): EnginePreset =
        EnginePreset.fromId(prefs(context).getString(KEY_PRESET, null))

    fun setPreset(context: Context, preset: EnginePreset) {
        prefs(context).edit().putString(KEY_PRESET, preset.id).apply()
    }

    fun applyPresetToRetro(context: Context, preset: EnginePreset) {
        setPreset(context, preset)
        when (preset) {
            EnginePreset.BALANCED -> {
                setShader(context, RetroShaderMode.SHARP)
                RetroDiagnostics.setPs1CoreChoice(context, Ps1CoreChoice.PCSX_REARMED)
            }
            EnginePreset.GRAPHICS -> {
                setShader(context, RetroShaderMode.CUT3)
                if (Ps1CoreChoice.SWANSTATION.available(context)) {
                    RetroDiagnostics.setPs1CoreChoice(context, Ps1CoreChoice.SWANSTATION)
                }
            }
            EnginePreset.PERFORMANCE -> {
                setShader(context, RetroShaderMode.OFF)
                RetroDiagnostics.setPs1CoreChoice(context, Ps1CoreChoice.PCSX_REARMED)
            }
        }
    }

    fun applyAspectLayout(rv: GLRetroView, containerW: Int, containerH: Int, mode: RetroAspectMode) {
        val ratio = mode.ratio
        val lp = if (ratio == null || containerW <= 0 || containerH <= 0) {
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        } else {
            val containerRatio = containerW.toFloat() / containerH.toFloat()
            if (containerRatio > ratio) {
                val targetW = (containerH * ratio).toInt().coerceIn(1, containerW)
                FrameLayout.LayoutParams(targetW, containerH, Gravity.CENTER)
            } else {
                val targetH = (containerW / ratio).toInt().coerceIn(1, containerH)
                FrameLayout.LayoutParams(containerW, targetH, Gravity.CENTER)
            }
        }
        rv.layoutParams = lp
        rv.viewport = RectF(0f, 0f, 1f, 1f)
        rv.requestLayout()
    }

    fun applyShaderLive(rv: GLRetroView, mode: RetroShaderMode) {
        rv.shader = mode.toConfig()
        rv.requestRender()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

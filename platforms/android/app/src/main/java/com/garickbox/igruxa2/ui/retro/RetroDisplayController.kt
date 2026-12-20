package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.graphics.RectF
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.ShaderConfig

enum class RetroAspectMode(val id: String, val label: String, val ratio: Float?) {
    STRETCH("stretch", "Растянуть (весь экран)", null),
    CROP("crop", "Заполнить (Crop)", null),
    RATIO_16_9("16_9", "16:9 Широкий", 16f / 9f),
    RATIO_4_3("4_3", "4:3 Классика", 4f / 3f),
    AUTO("auto", "Авто (4:3)", 4f / 3f);

    fun next(): RetroAspectMode = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromId(id: String?): RetroAspectMode = when (id) {
            "full", "stretch" -> STRETCH
            "crop" -> CROP
            "16_9" -> RATIO_16_9
            "4_3" -> RATIO_4_3
            "auto" -> AUTO
            else -> STRETCH
        }
    }
}

enum class RetroShaderMode(val id: String, val label: String) {
    OFF("off", "Выкл"),
    SHARP("sharp", "Sharp чётко"),
    LCD("lcd", "LCD пиксели"),
    CRT("crt", "CRT ЭЛТ"),
    CUT("cut", "CUT лёгкий HD"),
    CUT2("cut2", "CUT2 чёткий HD"),
    CUT3("cut3", "CUT3 ультра HD");

    fun toConfig(): ShaderConfig = when (this) {
        OFF -> ShaderConfig.Default
        SHARP -> ShaderConfig.Sharp
        LCD -> ShaderConfig.LCD
        CRT -> ShaderConfig.CRT
        CUT -> ShaderConfig.CUT()
        CUT2 -> ShaderConfig.CUT2()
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
                RetroDiagnostics.setPs1CoreChoice(context, Ps1CoreChoice.PCSX_REARMED)
            }
            EnginePreset.PERFORMANCE -> {
                setShader(context, RetroShaderMode.OFF)
                RetroDiagnostics.setPs1CoreChoice(context, Ps1CoreChoice.PCSX_REARMED)
            }
        }
    }

    private var lastRvId = 0
    private var lastW = -1
    private var lastH = -1
    private var lastMode: RetroAspectMode? = null

    fun applyAspectLayout(rv: GLRetroView, containerW: Int, containerH: Int, mode: RetroAspectMode, force: Boolean = false) {
        val id = System.identityHashCode(rv)
        if (!force && id == lastRvId && containerW == lastW && containerH == lastH && mode == lastMode) return
        lastRvId = id; lastW = containerW; lastH = containerH; lastMode = mode
        val ratio = mode.ratio
        if (containerW <= 0 || containerH <= 0) {
            rv.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
            rv.scaleX = 1f
            rv.scaleY = 1f
            rv.viewport = RectF(0f, 0f, 1f, 1f)
            rv.requestLayout()
            return
        }
        val containerRatio = containerW.toFloat() / containerH.toFloat()
        val baseRatio = 4f / 3f
        val lp = when (mode) {
            RetroAspectMode.STRETCH, RetroAspectMode.CROP ->
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
            else -> {
                val targetR = ratio ?: baseRatio
                if (containerRatio > targetR) {
                    val targetW = (containerH * targetR).toInt().coerceIn(1, containerW)
                    FrameLayout.LayoutParams(targetW, containerH, Gravity.CENTER)
                } else {
                    val targetH = (containerW / targetR).toInt().coerceIn(1, containerH)
                    FrameLayout.LayoutParams(containerW, targetH, Gravity.CENTER)
                }
            }
        }
        rv.layoutParams = lp
        // LibretroDroid:0.13.2 has no aspectRatioOverride: scale GLRetroView inside FrameLayout.
        when (mode) {
            RetroAspectMode.STRETCH -> {
                val sx = (containerRatio / baseRatio).coerceIn(1f, 2.2f)
                rv.scaleX = sx
                rv.scaleY = 1f
            }
            RetroAspectMode.CROP -> {
                val sc = (containerRatio / baseRatio).coerceIn(1f, 1.85f)
                rv.scaleX = sc
                rv.scaleY = sc
            }
            else -> {
                rv.scaleX = 1f
                rv.scaleY = 1f
            }
        }
        rv.pivotX = (if (lp.width > 0) lp.width else containerW) * 0.5f
        rv.pivotY = (if (lp.height > 0) lp.height else containerH) * 0.5f
        rv.viewport = RectF(0f, 0f, 1f, 1f)
        rv.requestLayout()
    }

    fun applyShaderLive(rv: GLRetroView, mode: RetroShaderMode) {
        rv.shader = mode.toConfig()
        rv.requestRender()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

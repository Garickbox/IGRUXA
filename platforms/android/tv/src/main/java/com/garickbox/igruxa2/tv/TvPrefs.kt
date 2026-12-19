package com.garickbox.igruxa2.tv

import android.content.Context

data class TvSettings(
    val preset: TvQualityPreset = TvQualityPreset.P720,
    val fps: Int = 60,
    val zoom: TvZoomMode = TvZoomMode.FIT,
    val buffer: TvBufferMode = TvBufferMode.LOW_LATENCY,
    val shader: TvShaderMode = TvShaderMode.OFF,
    val strength: TvShaderStrength = TvShaderStrength.MED,
    val showStats: Boolean = false,
)

object TvPrefs {
    private const val PREFS = "igruxa_tv_prefs"
    private const val K_PRESET = "preset"
    private const val K_FPS = "fps"
    private const val K_ZOOM = "zoom"
    private const val K_BUFFER = "buffer"
    private const val K_SHADER = "shader"
    private const val K_STRENGTH = "strength"
    private const val K_STATS = "show_stats"

    fun load(context: Context): TvSettings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return TvSettings(
            preset = TvQualityPreset.fromId(p.getString(K_PRESET, TvQualityPreset.P720.id)),
            fps = if (p.getInt(K_FPS, 60) == 30) 30 else 60,
            zoom = TvZoomMode.fromId(p.getString(K_ZOOM, TvZoomMode.FIT.id)),
            buffer = TvBufferMode.fromId(p.getString(K_BUFFER, TvBufferMode.LOW_LATENCY.id)),
            shader = TvShaderMode.fromId(p.getString(K_SHADER, TvShaderMode.OFF.id)),
            strength = TvShaderStrength.fromId(p.getString(K_STRENGTH, TvShaderStrength.MED.id)),
            showStats = p.getBoolean(K_STATS, false),
        )
    }

    fun save(context: Context, s: TvSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(K_PRESET, s.preset.id)
            .putInt(K_FPS, if (s.fps == 30) 30 else 60)
            .putString(K_ZOOM, s.zoom.id)
            .putString(K_BUFFER, s.buffer.id)
            .putString(K_SHADER, s.shader.id)
            .putString(K_STRENGTH, s.strength.id)
            .putBoolean(K_STATS, s.showStats)
            .apply()
    }
}
